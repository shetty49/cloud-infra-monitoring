package com.cloudmonitoring.architecture;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.organization.Organization;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.*;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.Action;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeListenersRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeListenersResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupsRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupsResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.Listener;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.LoadBalancer;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetDescription;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetGroup;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.TargetHealthDescription;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.rds.model.DBInstance;
import software.amazon.awssdk.services.rds.model.DBSubnetGroup;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesRequest;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesResponse;
import software.amazon.awssdk.services.rds.model.VpcSecurityGroupMembership;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class AwsTopologyServiceTest {
    private final CloudAccount account = new CloudAccount(
            new Organization("Team"), CloudProvider.AWS, "111122223333", "Test", null);
    private final CloudAccountService accounts = mock(CloudAccountService.class);
    private final AwsAccountRoleService roles = mock(AwsAccountRoleService.class);
    private final AwsAccountRoleService.MonitoringSession session = mock(AwsAccountRoleService.MonitoringSession.class);
    private final Ec2Client ec2 = mock(Ec2Client.class);
    private final ElasticLoadBalancingV2Client elb = mock(ElasticLoadBalancingV2Client.class);
    private final RdsClient rds = mock(RdsClient.class);
    private final ObjectMapper json = new ObjectMapper();
    private AwsTopologyService service;

    @BeforeEach
    public void setup() {
        when(accounts.findById(account.getId())).thenReturn(account);
        when(roles.openMonitoringSession(account)).thenReturn(session);
        when(session.createEc2Client(any(Region.class))).thenReturn(ec2);
        when(ec2.describeRegions()).thenReturn(DescribeRegionsResponse.builder().regions(
                software.amazon.awssdk.services.ec2.model.Region.builder().regionName("us-east-1").build(),
                software.amazon.awssdk.services.ec2.model.Region.builder().regionName("us-west-2").build()).build());
        when(ec2.describeVpcs(any(DescribeVpcsRequest.class))).thenReturn(DescribeVpcsResponse.builder().build());
        when(ec2.describeSubnets(any(DescribeSubnetsRequest.class))).thenReturn(DescribeSubnetsResponse.builder().build());
        when(ec2.describeRouteTables(any(DescribeRouteTablesRequest.class))).thenReturn(DescribeRouteTablesResponse.builder().build());
        when(ec2.describeSecurityGroups(any(DescribeSecurityGroupsRequest.class))).thenReturn(DescribeSecurityGroupsResponse.builder().build());
        when(ec2.describeInternetGateways(any(DescribeInternetGatewaysRequest.class))).thenReturn(DescribeInternetGatewaysResponse.builder().build());
        when(ec2.describeNatGateways(any(DescribeNatGatewaysRequest.class))).thenReturn(DescribeNatGatewaysResponse.builder().build());
        when(ec2.describeVpcEndpoints(any(DescribeVpcEndpointsRequest.class))).thenReturn(DescribeVpcEndpointsResponse.builder().build());
        when(ec2.describeTransitGateways(any(DescribeTransitGatewaysRequest.class))).thenReturn(DescribeTransitGatewaysResponse.builder().build());
        when(ec2.describeTransitGatewayAttachments(any(DescribeTransitGatewayAttachmentsRequest.class))).thenReturn(DescribeTransitGatewayAttachmentsResponse.builder().build());
        when(ec2.describeTransitGatewayRouteTables(any(DescribeTransitGatewayRouteTablesRequest.class))).thenReturn(DescribeTransitGatewayRouteTablesResponse.builder().build());
        when(ec2.describeNetworkInterfaces(any(DescribeNetworkInterfacesRequest.class))).thenReturn(DescribeNetworkInterfacesResponse.builder().build());
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenReturn(DescribeInstancesResponse.builder().build());
        when(ec2.describeNetworkAcls(any(DescribeNetworkAclsRequest.class))).thenReturn(DescribeNetworkAclsResponse.builder().build());
        when(session.createElasticLoadBalancingClient(any(Region.class))).thenReturn(elb);
        when(session.createRdsClient(any(Region.class))).thenReturn(rds);
        when(elb.describeLoadBalancers(any(DescribeLoadBalancersRequest.class))).thenReturn(DescribeLoadBalancersResponse.builder().build());
        when(elb.describeTargetGroups(any(DescribeTargetGroupsRequest.class))).thenReturn(DescribeTargetGroupsResponse.builder().build());
        when(rds.describeDBInstances(any(DescribeDbInstancesRequest.class))).thenReturn(DescribeDbInstancesResponse.builder().build());
        service = new AwsTopologyService(accounts, roles, "us-east-1");
    }

    @Test
    public void discoversPaginatedTopologyAndActualRouteAndSecurityRules() {
        when(ec2.describeVpcs(any(DescribeVpcsRequest.class))).thenReturn(
                DescribeVpcsResponse.builder().vpcs(Vpc.builder().vpcId("vpc-1").cidrBlock("10.0.0.0/16").build())
                        .nextToken("next").build(),
                DescribeVpcsResponse.builder().vpcs(Vpc.builder().vpcId("vpc-2").build()).build());
        when(ec2.describeSubnets(any(DescribeSubnetsRequest.class))).thenReturn(
                DescribeSubnetsResponse.builder().subnets(Subnet.builder().subnetId("subnet-1").vpcId("vpc-1")
                        .availabilityZone("us-east-1a").cidrBlock("10.0.1.0/24").build()).build());
        when(ec2.describeRouteTables(any(DescribeRouteTablesRequest.class))).thenReturn(
                DescribeRouteTablesResponse.builder().routeTables(RouteTable.builder().routeTableId("rtb-1")
                        .vpcId("vpc-1").associations(RouteTableAssociation.builder().main(true).build())
                        .routes(Route.builder().destinationCidrBlock("0.0.0.0/0").gatewayId("igw-1")
                                .state(RouteState.ACTIVE).build()).build()).build());
        when(ec2.describeSecurityGroups(any(DescribeSecurityGroupsRequest.class))).thenReturn(
                DescribeSecurityGroupsResponse.builder().securityGroups(SecurityGroup.builder().groupId("sg-1")
                        .vpcId("vpc-1").ipPermissions(IpPermission.builder().ipProtocol("tcp").fromPort(443)
                                .toPort(443).ipRanges(IpRange.builder().cidrIp("10.0.0.0/8").build())
                                .ipv6Ranges(Ipv6Range.builder().cidrIpv6("2001:db8::/32").build()).build())
                        .build()).build());

        JsonNode data = json.valueToTree(service.snapshot(account.getId(), "us-east-1", false));
        assertEquals(2, data.path("vpcs").size());
        assertEquals("us-east-1a", data.at("/subnets/0/availabilityZone").asText());
        assertTrue(data.at("/routeTables/0/associations/0/main").asBoolean());
        assertEquals("igw-1", data.at("/routeTables/0/routes/0/target").asText());
        assertEquals("10.0.0.0/8", data.at("/securityGroups/0/inbound/0/ipv4/0").asText());
        assertEquals("2001:db8::/32", data.at("/securityGroups/0/inbound/0/ipv6/0").asText());
        assertEquals(0, data.path("warnings").size());
        verify(ec2, times(2)).describeVpcs(any(DescribeVpcsRequest.class));
        service.snapshot(account.getId(), "us-east-1", false);
        verify(ec2, times(2)).describeVpcs(any(DescribeVpcsRequest.class));
        service.removeAccount(account.getId());
        service.snapshot(account.getId(), "us-east-1", false);
        verify(ec2, times(3)).describeVpcs(any(DescribeVpcsRequest.class));
    }

    @Test
    public void partialPermissionsAndRegionsAreExplicitAndIsolated() {
        when(ec2.describeSecurityGroups(any(DescribeSecurityGroupsRequest.class)))
                .thenThrow(Ec2Exception.builder().awsErrorDetails(
                        AwsErrorDetails.builder().errorCode("UnauthorizedOperation").errorMessage(
                                "You are not authorized. User: x is not authorized to perform: "
                                        + "ec2:DescribeSecurityGroups with an explicit deny in a service control "
                                        + "policy: arn:aws:organizations::1:policy/o-a/service_control_policy/p-b. "
                                        + "Go to https://example.com").build()).build());
        JsonNode east = json.valueToTree(service.snapshot(account.getId(), "us-east-1", false));
        assertFalse(east.has("securityGroups"));
        assertTrue(east.path("warnings").toString().contains("ec2:DescribeSecurityGroups"));
        assertTrue(east.path("warnings").toString().contains("UnauthorizedOperation"));
        assertTrue(east.path("warnings").toString()
                .contains("explicit deny in a service control policy: arn:aws:organizations::1:policy/o-a/"
                        + "service_control_policy/p-b)"));
        JsonNode west = json.valueToTree(service.snapshot(account.getId(), "us-west-2", false));
        assertEquals("us-west-2", west.path("region").asText());
        verify(ec2, times(2)).describeVpcs(any(DescribeVpcsRequest.class));
        assertThrows(ResponseStatusException.class,
                () -> service.snapshot(account.getId(), "not-a-region", false));
    }

    @Test
    public void discoversTransitGatewayAttachmentsAndRoutes() {
        when(ec2.describeTransitGateways(any(DescribeTransitGatewaysRequest.class))).thenReturn(
                DescribeTransitGatewaysResponse.builder().transitGateways(
                        TransitGateway.builder().transitGatewayId("tgw-1").build()).build());
        when(ec2.describeTransitGatewayAttachments(any(DescribeTransitGatewayAttachmentsRequest.class))).thenReturn(
                DescribeTransitGatewayAttachmentsResponse.builder().transitGatewayAttachments(
                        TransitGatewayAttachment.builder().transitGatewayAttachmentId("tgw-attach-1")
                                .transitGatewayId("tgw-1").resourceId("vpc-1")
                                .resourceType(TransitGatewayAttachmentResourceType.VPC).build()).build());
        when(ec2.describeTransitGatewayRouteTables(any(DescribeTransitGatewayRouteTablesRequest.class))).thenReturn(
                DescribeTransitGatewayRouteTablesResponse.builder().transitGatewayRouteTables(
                        TransitGatewayRouteTable.builder().transitGatewayId("tgw-1")
                                .transitGatewayRouteTableId("tgw-rtb-1").build()).build());
        when(ec2.searchTransitGatewayRoutes(any(SearchTransitGatewayRoutesRequest.class))).thenReturn(
                SearchTransitGatewayRoutesResponse.builder().routes(TransitGatewayRoute.builder()
                        .destinationCidrBlock("10.0.0.0/16")
                        .transitGatewayAttachments(TransitGatewayRouteAttachment.builder()
                                .transitGatewayAttachmentId("tgw-attach-1").resourceId("vpc-1").build())
                        .build()).build());

        JsonNode data = json.valueToTree(service.snapshot(account.getId(), "us-east-1", false));
        assertEquals("vpc-1", data.at("/transitAttachments/0/resourceId").asText());
        assertEquals("10.0.0.0/16", data.at("/transitRouteTables/0/routes/0/destination").asText());
        assertEquals("tgw-attach-1", data.at("/transitRouteTables/0/routes/0/attachments/0/id").asText());
    }

    @Test
    public void buildsRequestFlowFromInternetToLoadBalancerInstanceAndDatabase() {
        when(ec2.describeVpcs(any(DescribeVpcsRequest.class))).thenReturn(DescribeVpcsResponse.builder()
                .vpcs(Vpc.builder().vpcId("vpc-1").cidrBlock("10.0.0.0/16").build()).build());
        when(ec2.describeInternetGateways(any(DescribeInternetGatewaysRequest.class))).thenReturn(
                DescribeInternetGatewaysResponse.builder().internetGateways(InternetGateway.builder()
                        .internetGatewayId("igw-1").attachments(InternetGatewayAttachment.builder()
                                .vpcId("vpc-1").build()).build()).build());
        when(ec2.describeSecurityGroups(any(DescribeSecurityGroupsRequest.class))).thenReturn(
                DescribeSecurityGroupsResponse.builder().securityGroups(
                        SecurityGroup.builder().groupId("sg-db").vpcId("vpc-1").ipPermissions(IpPermission.builder()
                                .ipProtocol("tcp").fromPort(5432).toPort(5432).userIdGroupPairs(
                                        UserIdGroupPair.builder().groupId("sg-app").build()).build()).build(),
                        SecurityGroup.builder().groupId("sg-app").vpcId("vpc-1").build()).build());
        when(ec2.describeInstances(any(DescribeInstancesRequest.class))).thenReturn(
                DescribeInstancesResponse.builder().reservations(Reservation.builder().instances(Instance.builder()
                        .instanceId("i-app").vpcId("vpc-1").subnetId("subnet-1")
                        .securityGroups(GroupIdentifier.builder().groupId("sg-app").build()).build()).build()).build());
        when(elb.describeLoadBalancers(any(DescribeLoadBalancersRequest.class))).thenReturn(
                DescribeLoadBalancersResponse.builder().loadBalancers(LoadBalancer.builder()
                        .loadBalancerArn("arn:lb").loadBalancerName("web").vpcId("vpc-1")
                        .scheme("internet-facing").build()).build());
        when(elb.describeListeners(any(DescribeListenersRequest.class))).thenReturn(
                DescribeListenersResponse.builder().listeners(Listener.builder().port(443).protocol("HTTPS")
                        .defaultActions(Action.builder().targetGroupArn("arn:tg").build()).build()).build());
        when(elb.describeTargetGroups(any(DescribeTargetGroupsRequest.class))).thenReturn(
                DescribeTargetGroupsResponse.builder().targetGroups(TargetGroup.builder()
                        .targetGroupArn("arn:tg").targetGroupName("app-tg").vpcId("vpc-1").build()).build());
        when(elb.describeTargetHealth(any(DescribeTargetHealthRequest.class))).thenReturn(
                DescribeTargetHealthResponse.builder().targetHealthDescriptions(TargetHealthDescription.builder()
                        .target(TargetDescription.builder().id("i-app").port(8080).build()).build()).build());
        when(rds.describeDBInstances(any(DescribeDbInstancesRequest.class))).thenReturn(
                DescribeDbInstancesResponse.builder().dbInstances(DBInstance.builder().dbInstanceIdentifier("orders")
                        .dbSubnetGroup(DBSubnetGroup.builder().vpcId("vpc-1").build())
                        .vpcSecurityGroups(VpcSecurityGroupMembership.builder().vpcSecurityGroupId("sg-db").build())
                        .build()).build());

        JsonNode flow = json.valueToTree(service.snapshot(account.getId(), "us-east-1", false)).path("flow");
        String edges = flow.path("edges").toString();
        assertTrue(edges.contains("\"from\":\"internet\",\"to\":\"igw-1\""));
        assertTrue(edges.contains("\"from\":\"igw-1\",\"to\":\"arn:lb\""));
        assertTrue(edges.contains("\"from\":\"arn:lb\",\"to\":\"i-app\""));
        assertTrue(edges.contains("\"from\":\"i-app\",\"to\":\"db:orders\",\"label\":\"port 5432\""));
    }
}
