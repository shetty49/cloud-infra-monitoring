package com.cloudmonitoring.activity;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.cloudtrail.model.Event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class CloudTrailLoginEventMapperTest {

    private final CloudTrailLoginEventMapper mapper = new CloudTrailLoginEventMapper(new ObjectMapper());

    @Test
    public void mapsSuccessfulAssumedRoleLogin() throws Exception {
        Event event = Event.builder()
                .eventId("event-1")
                .eventTime(Instant.parse("2026-11-23T12:00:00Z"))
                .eventName("ConsoleLogin")
                .eventSource("signin.amazonaws.com")
                .username("alice")
                .cloudTrailEvent("{\"userIdentity\":{\"type\":\"AssumedRole\","
                        + "\"arn\":\"arn:aws:sts::111122223333:assumed-role/ReadOnly/alice\","
                        + "\"principalId\":\"AROAX:alice\","
                        + "\"sessionContext\":{\"sessionIssuer\":{"
                        + "\"arn\":\"arn:aws:iam::111122223333:role/ReadOnly\","
                        + "\"userName\":\"ReadOnly\"}}},"
                        + "\"responseElements\":{\"ConsoleLogin\":\"Success\"},"
                        + "\"sourceIPAddress\":\"203.0.113.1\"}")
                .build();

        LoginActivityEvent mapped = mapper.map("111122223333", "Production", "us-east-1", event);

        assertEquals("alice", mapped.getUsername());
        assertEquals("AssumedRole", mapped.getIdentityType());
        assertEquals("ReadOnly", mapped.getRoleName());
        assertEquals("arn:aws:iam::111122223333:role/ReadOnly", mapped.getRoleArn());
        assertEquals("Console sign-in", mapped.getActivityType());
        assertEquals("SUCCESS", mapped.getResult());
        assertEquals("203.0.113.1", mapped.getSourceIpAddress());
        assertEquals("AWS Console", mapped.getOrigin());
        assertEquals("ConsoleLogin", mapped.getEventName());
    }

    @Test
    public void mapsFailedDirectUserLoginWithoutRole() throws Exception {
        Event event = Event.builder()
                .eventId("event-2")
                .eventTime(Instant.parse("2026-11-23T12:01:00Z"))
                .eventName("ConsoleLogin")
                .username("bob")
                .cloudTrailEvent("{\"userIdentity\":{\"type\":\"IAMUser\","
                        + "\"arn\":\"arn:aws:iam::111122223333:user/bob\","
                        + "\"userName\":\"bob\"},"
                        + "\"errorMessage\":\"Failed authentication\"}")
                .build();

        LoginActivityEvent mapped = mapper.map("111122223333", "Production", "us-east-1", event);

        assertEquals("bob", mapped.getUsername());
        assertEquals("FAILURE", mapped.getResult());
        assertNull(mapped.getRoleArn());
        assertNull(mapped.getRoleName());
    }

    @Test
    public void mapsAppRoleAssumptionWithTargetRoleAndOrigin() throws Exception {
        Event event = Event.builder()
                .eventId("event-3")
                .eventTime(Instant.parse("2026-11-23T12:02:00Z"))
                .eventName("AssumeRole")
                .eventSource("sts.amazonaws.com")
                .username("CloudMonitoringReadOnly")
                .cloudTrailEvent("{\"eventName\":\"AssumeRole\","
                        + "\"eventSource\":\"sts.amazonaws.com\","
                        + "\"userIdentity\":{\"type\":\"AssumedRole\","
                        + "\"arn\":\"arn:aws:sts::111122223333:assumed-role/CloudMonitoringReadOnly/source\","
                        + "\"principalId\":\"AROAX:source\"},"
                        + "\"requestParameters\":{\"roleArn\":\"arn:aws:iam::123456789012:role/ReadOnly\","
                        + "\"roleSessionName\":\"cloud-monitoring-a1b2c3d4\"},"
                        + "\"responseElements\":{\"assumedRoleUser\":{\"arn\":"
                        + "\"arn:aws:sts::123456789012:assumed-role/ReadOnly/cloud-monitoring-a1b2c3d4\"}},"
                        + "\"userAgent\":\"aws-sdk-java cloud-monitoring\"}")
                .build();

        LoginActivityEvent mapped = mapper.map("111122223333", "Production", "ap-southeast-2", event);

        assertEquals("Role assumption", mapped.getActivityType());
        assertEquals("ReadOnly", mapped.getRoleName());
        assertEquals("arn:aws:iam::123456789012:role/ReadOnly", mapped.getRoleArn());
        assertEquals("Cloud Monitoring app", mapped.getOrigin());
        assertEquals("SUCCESS", mapped.getResult());
        org.junit.jupiter.api.Assertions.assertTrue(mapped.isNotificationEligible());
    }

    @Test
    public void excludesRoutineIdentityChecksFromLoginHistory() {
        org.junit.jupiter.api.Assertions.assertFalse(mapper.supportsEvent("GetCallerIdentity"));
    }

    @Test
    public void mapsAdministrativeChangeWithActorAndRequestDetails() throws Exception {
        Event event = Event.builder()
                .eventId("event-5")
                .eventTime(Instant.parse("2026-11-23T12:04:00Z"))
                .eventName("CreateRole")
                .eventSource("iam.amazonaws.com")
                .username("alice")
                .cloudTrailEvent("{\"eventName\":\"CreateRole\","
                        + "\"eventSource\":\"iam.amazonaws.com\",\"readOnly\":\"false\","
                        + "\"userIdentity\":{\"type\":\"AssumedRole\","
                        + "\"arn\":\"arn:aws:sts::111122223333:assumed-role/Admin/alice-session\","
                        + "\"principalId\":\"AROAX:alice-session\","
                        + "\"sessionContext\":{\"sessionIssuer\":{\"userName\":\"Admin\","
                        + "\"arn\":\"arn:aws:iam::111122223333:role/Admin\"},"
                        + "\"sourceIdentity\":\"alice@example.com\"}},"
                        + "\"requestParameters\":{\"roleName\":\"BillingReader\"},"
                        + "\"responseElements\":{\"role\":{\"roleName\":\"BillingReader\"}},"
                        + "\"resources\":[{\"resourceType\":\"AWS::IAM::Role\","
                        + "\"resourceName\":\"BillingReader\","
                        + "\"ARN\":\"arn:aws:iam::111122223333:role/BillingReader\"}],"
                        + "\"sourceIPAddress\":\"203.0.113.8\",\"userAgent\":\"aws-cli\"}")
                .build();

        org.junit.jupiter.api.Assertions.assertTrue(mapper.supportsEvent(event));
        LoginActivityEvent mapped = mapper.map("111122223333", "Production", "us-east-1", event);

        assertEquals("Identity & access", mapped.getCategory());
        assertEquals("CreateRole", mapped.getActivityType());
        assertEquals("alice", mapped.getUsername());
        assertEquals("arn:aws:sts::111122223333:assumed-role/Admin/alice-session", mapped.getIdentityArn());
        assertEquals("Admin", mapped.getRoleName());
        assertEquals("alice@example.com", mapped.getSourceIdentity());
        assertEquals("BillingReader", mapped.getResourceName());
        assertEquals("AWS::IAM::Role", mapped.getResourceType());
        assertEquals("arn:aws:iam::111122223333:role/BillingReader", mapped.getResourceArn());
        assertEquals("{\"roleName\":\"BillingReader\"}", mapped.getRequestParameters());
        assertEquals("203.0.113.8", mapped.getSourceIpAddress());
        assertEquals("SUCCESS", mapped.getResult());
        org.junit.jupiter.api.Assertions.assertFalse(mapped.isNotificationEligible());
    }

    @Test
    public void excludesReadOnlyManagementEventsFromActivityFeed() throws Exception {
        Event event = Event.builder()
                .eventId("event-6")
                .eventTime(Instant.parse("2026-11-23T12:05:00Z"))
                .eventName("ListRoles")
                .cloudTrailEvent("{\"eventName\":\"ListRoles\",\"eventSource\":\"iam.amazonaws.com\","
                        + "\"readOnly\":\"true\"}")
                .build();

        org.junit.jupiter.api.Assertions.assertFalse(mapper.supportsEvent(event));
    }

    @Test
    public void groupsNetworkSecurityChangesSeparately() throws Exception {
        Event event = Event.builder()
                .eventId("event-7")
                .eventTime(Instant.parse("2026-11-23T12:06:00Z"))
                .eventName("AuthorizeSecurityGroupIngress")
                .eventSource("ec2.amazonaws.com")
                .cloudTrailEvent("{\"eventName\":\"AuthorizeSecurityGroupIngress\","
                        + "\"eventSource\":\"ec2.amazonaws.com\",\"readOnly\":false,"
                        + "\"userIdentity\":{\"type\":\"IAMUser\",\"userName\":\"alice\"},"
                        + "\"requestParameters\":{\"groupId\":\"sg-123\"}}")
                .build();

        assertEquals("Security & network",
                mapper.map("111122223333", "Production", "us-east-1", event).getCategory());
    }
}
