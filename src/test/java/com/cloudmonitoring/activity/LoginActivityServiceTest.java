package com.cloudmonitoring.activity;

import com.cloudmonitoring.alerts.AlertService;
import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.organization.Organization;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeRegionsResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class LoginActivityServiceTest {

    @Test
    public void filtersViewsAndAppEventsBeforeApplyingLimit() {
        CloudAccount account = new CloudAccount(
                new Organization("Engineering"), CloudProvider.AWS, "111122223333", "Production", null);
        CloudAccountService accountService = mock(CloudAccountService.class);
        AwsAccountRoleService roleService = mock(AwsAccountRoleService.class);
        AwsAccountRoleService.MonitoringSession session = mock(AwsAccountRoleService.MonitoringSession.class);
        Ec2Client ec2 = mock(Ec2Client.class);
        CloudTrailClient trail = mock(CloudTrailClient.class);
        when(accountService.findAll()).thenReturn(Collections.singletonList(account));
        when(roleService.openMonitoringSession(account)).thenReturn(session);
        when(session.createEc2Client(Region.US_EAST_1)).thenReturn(ec2);
        when(ec2.describeRegions()).thenReturn(DescribeRegionsResponse.builder().regions(
                software.amazon.awssdk.services.ec2.model.Region.builder().regionName("us-east-1").build()).build());
        when(session.createCloudTrailClient(Region.US_EAST_1)).thenReturn(trail);

        List<Event> events = new ArrayList<>();
        Instant now = Instant.now();
        events.add(Event.builder().eventId("admin").eventTime(now.minusSeconds(30)).eventName("CreateRole")
                .cloudTrailEvent("{\"eventName\":\"CreateRole\",\"readOnly\":\"false\","
                        + "\"userIdentity\":{\"type\":\"IAMUser\"}}").build());
        for (int i = 0; i < 501; i++) {
            events.add(Event.builder().eventId("app-" + i).eventTime(now).eventName("AssumeRole")
                    .cloudTrailEvent("{\"eventName\":\"AssumeRole\","
                            + "\"userIdentity\":{\"type\":\"AssumedRole\"},"
                            + "\"requestParameters\":{\"roleSessionName\":\"cloud-monitoring-test\"}}").build());
        }
        when(trail.lookupEvents(any(LookupEventsRequest.class)))
                .thenReturn(LookupEventsResponse.builder().events(events).build());
        LoginActivityService service = new LoginActivityService(accountService, roleService,
                new CloudTrailLoginEventMapper(new ObjectMapper()), mock(AlertService.class), "us-east-1");
        service.refresh();

        assertEquals(500, service.latest(500).getEvents().size());
        assertEquals("admin", service.latest(500, "admin", false).getEvents().get(0).getEventId());
        assertEquals("admin", service.latest(500, "all", false).getEvents().get(0).getEventId());
        assertEquals(500, service.latest(500, "sign-ins", true).getEvents().size());
        assertEquals(0, service.latest(500, "sign-ins", false).getEvents().size());
    }

    @Test
    public void scansRecentEventsInEveryRegionWhileBackfillContinues() {
        CloudAccount account = new CloudAccount(
                new Organization("Engineering"), CloudProvider.AWS, "111122223333", "Production", null);
        CloudAccountService accountService = mock(CloudAccountService.class);
        AwsAccountRoleService roleService = mock(AwsAccountRoleService.class);
        AwsAccountRoleService.MonitoringSession session = mock(AwsAccountRoleService.MonitoringSession.class);
        Ec2Client ec2 = mock(Ec2Client.class);
        CloudTrailClient east = mock(CloudTrailClient.class);
        CloudTrailClient west = mock(CloudTrailClient.class);
        AlertService alerts = mock(AlertService.class);
        when(accountService.findAll()).thenReturn(Collections.singletonList(account));
        when(roleService.openMonitoringSession(account)).thenReturn(session);
        when(session.createEc2Client(Region.US_EAST_1)).thenReturn(ec2);
        when(ec2.describeRegions()).thenReturn(DescribeRegionsResponse.builder().regions(
                software.amazon.awssdk.services.ec2.model.Region.builder().regionName("us-east-1").build(),
                software.amazon.awssdk.services.ec2.model.Region.builder().regionName("us-west-2").build()).build());
        when(session.createCloudTrailClient(Region.US_EAST_1)).thenReturn(east);
        when(session.createCloudTrailClient(Region.US_WEST_2)).thenReturn(west);
        LookupEventsResponse empty = LookupEventsResponse.builder().build();
        when(east.lookupEvents(any(LookupEventsRequest.class))).thenReturn(empty,
                LookupEventsResponse.builder().nextToken("next-page").build(),
                empty, empty, empty);
        when(west.lookupEvents(any(LookupEventsRequest.class))).thenReturn(empty);
        LoginActivityService service = new LoginActivityService(accountService, roleService,
                new CloudTrailLoginEventMapper(new ObjectMapper()), alerts, "us-east-1");

        service.refresh();
        assertTrue(service.latest(10).isHistoryPending());
        verify(west, times(3)).lookupEvents(any(LookupEventsRequest.class));
        service.refresh();
        assertFalse(service.latest(10).isHistoryPending());
        verify(west, times(4)).lookupEvents(any(LookupEventsRequest.class));
        org.mockito.ArgumentCaptor<LookupEventsRequest> requests =
                org.mockito.ArgumentCaptor.forClass(LookupEventsRequest.class);
        verify(east, times(5)).lookupEvents(requests.capture());
        LookupEventsRequest firstHistory = requests.getAllValues().get(1);
        LookupEventsRequest secondHistory = requests.getAllValues().get(4);
        assertEquals("next-page", secondHistory.nextToken());
        assertEquals("ReadOnly", firstHistory.lookupAttributes().get(0).attributeKeyAsString());
        assertEquals("false", firstHistory.lookupAttributes().get(0).attributeValue());
        assertEquals(firstHistory.lookupAttributes(), secondHistory.lookupAttributes());
        assertEquals(firstHistory.startTime(), secondHistory.startTime());
        assertEquals(firstHistory.endTime(), secondHistory.endTime());

        service.removeAccount(account.getId(), account.getProviderAccountId(), account.getName());
        service.refresh();
        verify(west, times(7)).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    public void collectsLoginEventsFromEnabledRegions() {
        CloudAccount account = new CloudAccount(
                new Organization("Engineering"), CloudProvider.AWS, "111122223333", "Production", null);
        CloudAccountService accountService = mock(CloudAccountService.class);
        AwsAccountRoleService roleService = mock(AwsAccountRoleService.class);
        AlertService alertService = mock(AlertService.class);
        AwsAccountRoleService.MonitoringSession session =
                mock(AwsAccountRoleService.MonitoringSession.class);
        Ec2Client ec2Client = mock(Ec2Client.class);
        CloudTrailClient cloudTrailClient = mock(CloudTrailClient.class);
        when(accountService.findAll()).thenReturn(Collections.singletonList(account));
        when(roleService.openMonitoringSession(account)).thenReturn(session);
        when(session.createEc2Client(Region.US_EAST_1)).thenReturn(ec2Client);
        when(ec2Client.describeRegions()).thenReturn(DescribeRegionsResponse.builder()
                .regions(software.amazon.awssdk.services.ec2.model.Region.builder()
                        .regionName("us-east-1").build())
                .build());
        when(session.createCloudTrailClient(Region.US_EAST_1)).thenReturn(cloudTrailClient);
        when(cloudTrailClient.lookupEvents(any(
                software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest.class)))
                .thenReturn(LookupEventsResponse.builder()
                        .events(Arrays.asList(
                                Event.builder()
                                        .eventId("login-1")
                                        .eventTime(Instant.now())
                                        .eventName("ConsoleLogin")
                                        .eventSource("signin.amazonaws.com")
                                        .username("alice")
                                        .cloudTrailEvent("{\"userIdentity\":{\"type\":\"AssumedRole\","
                                                + "\"arn\":\"arn:aws:sts::111122223333:"
                                                + "assumed-role/ReadOnly/alice\","
                                                + "\"sessionContext\":{\"sessionIssuer\":{"
                                                + "\"arn\":\"arn:aws:iam::111122223333:role/ReadOnly\","
                                                + "\"userName\":\"ReadOnly\"}}},"
                                                + "\"responseElements\":{\"ConsoleLogin\":\"Success\"}}")
                                        .build(),
                                Event.builder()
                                        .eventId("assume-1")
                                        .eventTime(Instant.now())
                                        .eventName("AssumeRole")
                                        .eventSource("sts.amazonaws.com")
                                        .cloudTrailEvent("{\"eventName\":\"AssumeRole\","
                                                + "\"eventSource\":\"sts.amazonaws.com\","
                                                + "\"userIdentity\":{\"type\":\"AssumedRole\","
                                                + "\"arn\":\"arn:aws:sts::111122223333:"
                                                + "assumed-role/CloudMonitoringReadOnly/source\"},"
                                                + "\"requestParameters\":{\"roleArn\":"
                                                + "\"arn:aws:iam::123456789012:role/ReadOnly\","
                                                + "\"roleSessionName\":\"cloud-monitoring-a1b2c3d4\"},"
                                                + "\"responseElements\":{\"assumedRoleUser\":{"
                                                + "\"arn\":\"arn:aws:sts::123456789012:"
                                                + "assumed-role/ReadOnly/cloud-monitoring-a1b2c3d4\"}}}")
                                        .build(),
                                Event.builder()
                                        .eventId("identity-check-1")
                                        .eventTime(Instant.now())
                                        .eventName("GetCallerIdentity")
                                        .eventSource("sts.amazonaws.com")
                                        .cloudTrailEvent("{\"eventName\":\"GetCallerIdentity\","
                                                + "\"userIdentity\":{\"type\":\"AssumedRole\"},"
                                                + "\"responseElements\":{\"account\":\"111122223333\"}}")
                                        .build(),
                                Event.builder()
                                        .eventId("service-role-1")
                                        .eventTime(Instant.now())
                                        .eventName("AssumeRole")
                                        .eventSource("sts.amazonaws.com")
                                        .cloudTrailEvent("{\"eventName\":\"AssumeRole\","
                                                + "\"userIdentity\":{\"type\":\"AWSService\","
                                                + "\"invokedBy\":\"resource-explorer-2.amazonaws.com\"},"
                                                + "\"requestParameters\":{\"roleArn\":"
                                                + "\"arn:aws:iam::111122223333:role/"
                                                + "AWSServiceRoleForResourceExplorer\"},"
                                                + "\"responseElements\":{\"assumedRoleUser\":{}}}")
                                        .build(),
                                Event.builder()
                                        .eventId("change-1")
                                        .eventTime(Instant.now())
                                        .eventName("CreateRole")
                                        .eventSource("iam.amazonaws.com")
                                        .username("alice")
                                        .cloudTrailEvent("{\"eventName\":\"CreateRole\","
                                                + "\"eventSource\":\"iam.amazonaws.com\","
                                                + "\"readOnly\":\"false\","
                                                + "\"userIdentity\":{\"type\":\"IAMUser\","
                                                + "\"arn\":\"arn:aws:iam::111122223333:user/alice\","
                                                + "\"userName\":\"alice\"},"
                                                + "\"requestParameters\":{\"roleName\":\"BillingReader\"},"
                                                + "\"resources\":[{\"resourceType\":\"AWS::IAM::Role\","
                                                + "\"resourceName\":\"BillingReader\"}]}")
                                        .build(),
                                Event.builder()
                                        .eventId("read-1")
                                        .eventTime(Instant.now())
                                        .eventName("ListRoles")
                                        .eventSource("iam.amazonaws.com")
                                        .cloudTrailEvent("{\"eventName\":\"ListRoles\","
                                                + "\"eventSource\":\"iam.amazonaws.com\","
                                                + "\"readOnly\":\"true\"}")
                                        .build()))
                        .build());

        LoginActivityService service = new LoginActivityService(accountService, roleService,
                new CloudTrailLoginEventMapper(new ObjectMapper()), alertService, "us-east-1");

        service.refresh();

        LoginActivityService.LoginActivitySnapshot snapshot = service.latest(100);
        assertEquals(3, snapshot.getEvents().size());
        assertEquals(1, snapshot.getEvents().stream()
                .filter(event -> "ConsoleLogin".equals(event.getEventName())).count());
        assertEquals(1, snapshot.getEvents().stream()
                .filter(event -> "AssumeRole".equals(event.getEventName())
                        && "Cloud Monitoring app".equals(event.getOrigin())).count());
        LoginActivityEvent change = snapshot.getEvents().stream()
                .filter(event -> "CreateRole".equals(event.getEventName()))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("Identity & access", change.getCategory());
        assertEquals("BillingReader", change.getResourceName());
        assertEquals("{\"roleName\":\"BillingReader\"}", change.getRequestParameters());
        assertEquals("SUCCESS", change.getResult());
        assertEquals("alice", snapshot.getEvents().stream()
                .filter(event -> "ConsoleLogin".equals(event.getEventName()))
                .findFirst().get().getUsername());
        assertEquals(Collections.emptyList(), snapshot.getWarnings());
        verify(alertService, times(3)).evaluateActivityEvent(any(), org.mockito.ArgumentMatchers.eq(account.getId()));
        assertNotNull(snapshot.getLastUpdated());
        org.mockito.ArgumentCaptor<LookupEventsRequest> requestCaptor =
                org.mockito.ArgumentCaptor.forClass(LookupEventsRequest.class);
        verify(cloudTrailClient, times(3)).lookupEvents(requestCaptor.capture());
        assertEquals(Collections.emptyList(), requestCaptor.getValue().lookupAttributes());

        service.removeAccount(account.getId(), account.getProviderAccountId(), account.getName());
        assertEquals(0, service.latest(100).getEvents().size());
    }
}
