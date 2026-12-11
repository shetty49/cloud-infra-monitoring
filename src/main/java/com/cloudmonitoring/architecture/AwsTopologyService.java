package com.cloudmonitoring.architecture;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.*;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeListenersRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeListenersResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeLoadBalancersResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupsRequest;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetGroupsResponse;
import software.amazon.awssdk.services.elasticloadbalancingv2.model.DescribeTargetHealthRequest;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesRequest;
import software.amazon.awssdk.services.rds.model.DescribeDbInstancesResponse;

@Service
public class AwsTopologyService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AwsTopologyService.class);
    private static final Duration CACHE_TTL = Duration.ofMinutes(1);
    private final CloudAccountService accounts;
    private final AwsAccountRoleService roles;
    private final String defaultRegion;
    private final Map<String, CachedSnapshot> cache = new ConcurrentHashMap<>();

    public AwsTopologyService(CloudAccountService accounts, AwsAccountRoleService roles,
                              @Value("${cloud-monitoring.aws.region:us-east-1}") String defaultRegion) {
        this.accounts = accounts;
        this.roles = roles;
        this.defaultRegion = defaultRegion;
    }

    public synchronized Map<String, Object> snapshot(String accountId, String region, boolean refresh) {
        CloudAccount account = accounts.findById(accountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }
        String key = accountId + ":" + (region == null ? "" : region);
        cache.entrySet().removeIf(entry -> !Instant.now().isBefore(entry.getValue().expiresAt));
        CachedSnapshot cached = cache.get(key);
        if (!refresh && cached != null && Instant.now().isBefore(cached.expiresAt)) {
            return cached.snapshot;
        }

        List<String> warnings = new ArrayList<>();
        Map<String, Object> result = object("accountId", accountId, "accountName", account.getName(),
                "capturedAt", Instant.now().toString());
        try (AwsAccountRoleService.MonitoringSession session = roles.openMonitoringSession(account)) {
            List<String> regions;
            try (Ec2Client discovery = session.createEc2Client(Region.of(defaultRegion))) {
                try {
                    regions = discovery.describeRegions().regions().stream()
                            .map(software.amazon.awssdk.services.ec2.model.Region::regionName)
                            .filter(name -> name != null && !name.isEmpty())
                            .sorted().collect(Collectors.toList());
                } catch (AwsServiceException | SdkClientException exception) {
                    warn(warnings, "ec2:DescribeRegions", exception);
                    regions = Collections.singletonList(defaultRegion);
                }
            }
            result.put("regions", regions);
            if (regions.isEmpty()) {
                warnings.add("AWS returned no enabled Regions.");
                result.put("warnings", warnings);
                return result;
            }
            String selected = region == null || region.isEmpty()
                    ? (regions.contains(defaultRegion) ? defaultRegion : regions.get(0)) : region;
            if (!regions.contains(selected)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Region is not enabled or could not be discovered for this account.");
            }
            result.put("region", selected);
            try (Ec2Client ec2 = session.createEc2Client(Region.of(selected))) {
                collect(result, warnings, "vpcs", "ec2:DescribeVpcs", () -> pages(token -> {
                    DescribeVpcsResponse r = ec2.describeVpcs(DescribeVpcsRequest.builder().nextToken(token).build());
                    return new Page<>(r.vpcs(), r.nextToken());
                }).stream().map(v -> object("id", v.vpcId(), "name", name(v.tags()), "cidr", v.cidrBlock(),
                        "ipv6Cidrs", v.ipv6CidrBlockAssociationSet().stream()
                                .map(VpcIpv6CidrBlockAssociation::ipv6CidrBlock).collect(Collectors.toList()),
                        "state", v.stateAsString(), "isDefault", v.isDefault())).collect(Collectors.toList()));
                collect(result, warnings, "subnets", "ec2:DescribeSubnets", () -> pages(token -> {
                    DescribeSubnetsResponse r = ec2.describeSubnets(
                            DescribeSubnetsRequest.builder().nextToken(token).build());
                    return new Page<>(r.subnets(), r.nextToken());
                }).stream().map(s -> object("id", s.subnetId(), "name", name(s.tags()), "vpcId", s.vpcId(),
                        "cidr", s.cidrBlock(), "ipv6Cidrs", s.ipv6CidrBlockAssociationSet().stream()
                                .map(SubnetIpv6CidrBlockAssociation::ipv6CidrBlock).collect(Collectors.toList()),
                        "availabilityZone", s.availabilityZone(),
                        "availableAddresses", s.availableIpAddressCount())).collect(Collectors.toList()));
                collect(result, warnings, "routeTables", "ec2:DescribeRouteTables", () -> pages(token -> {
                    DescribeRouteTablesResponse r = ec2.describeRouteTables(
                            DescribeRouteTablesRequest.builder().nextToken(token).build());
                    return new Page<>(r.routeTables(), r.nextToken());
                }).stream().map(t -> object("id", t.routeTableId(), "name", name(t.tags()), "vpcId", t.vpcId(),
                        "associations", t.associations().stream().map(a -> object("subnetId", a.subnetId(),
                                "main", a.main(), "state", a.associationState() == null ? null
                                        : a.associationState().stateAsString())).collect(Collectors.toList()),
                        "routes", t.routes().stream().map(r -> object(
                                "destination", first(r.destinationCidrBlock(), r.destinationIpv6CidrBlock(),
                                        r.destinationPrefixListId()),
                                "target", first(r.gatewayId(), r.natGatewayId(), r.transitGatewayId(),
                                        r.vpcPeeringConnectionId(), r.networkInterfaceId(), r.instanceId(),
                                        r.egressOnlyInternetGatewayId(), r.localGatewayId(),
                                        r.carrierGatewayId(), r.coreNetworkArn()),
                                "state", r.stateAsString(), "origin", r.originAsString()))
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
                collect(result, warnings, "securityGroups", "ec2:DescribeSecurityGroups", () -> pages(token -> {
                    DescribeSecurityGroupsResponse r = ec2.describeSecurityGroups(
                            DescribeSecurityGroupsRequest.builder().nextToken(token).build());
                    return new Page<>(r.securityGroups(), r.nextToken());
                }).stream().map(g -> object("id", g.groupId(), "name", g.groupName(), "vpcId", g.vpcId(),
                        "description", g.description(), "inbound", permissions(g.ipPermissions()),
                        "outbound", permissions(g.ipPermissionsEgress()))).collect(Collectors.toList()));
                collect(result, warnings, "internetGateways", "ec2:DescribeInternetGateways", () -> pages(token -> {
                    DescribeInternetGatewaysResponse r = ec2.describeInternetGateways(
                            DescribeInternetGatewaysRequest.builder().nextToken(token).build());
                    return new Page<>(r.internetGateways(), r.nextToken());
                }).stream().map(g -> object("id", g.internetGatewayId(), "name", name(g.tags()),
                        "attachments", g.attachments().stream().map(a -> object("vpcId", a.vpcId(),
                                "state", a.stateAsString())).collect(Collectors.toList())))
                        .collect(Collectors.toList()));
                collect(result, warnings, "natGateways", "ec2:DescribeNatGateways", () -> pages(token -> {
                    DescribeNatGatewaysResponse r = ec2.describeNatGateways(
                            DescribeNatGatewaysRequest.builder().nextToken(token).build());
                    return new Page<>(r.natGateways(), r.nextToken());
                }).stream().map(g -> object("id", g.natGatewayId(), "name", name(g.tags()),
                        "vpcId", g.vpcId(), "subnetId", g.subnetId(), "state", g.stateAsString(),
                        "connectivityType", g.connectivityTypeAsString())).collect(Collectors.toList()));
                collect(result, warnings, "vpcEndpoints", "ec2:DescribeVpcEndpoints", () -> pages(token -> {
                    DescribeVpcEndpointsResponse r = ec2.describeVpcEndpoints(
                            DescribeVpcEndpointsRequest.builder().nextToken(token).build());
                    return new Page<>(r.vpcEndpoints(), r.nextToken());
                }).stream().map(e -> object("id", e.vpcEndpointId(), "name", name(e.tags()),
                        "vpcId", e.vpcId(), "serviceName", e.serviceName(), "type", e.vpcEndpointTypeAsString(),
                        "state", e.stateAsString(), "subnetIds", e.subnetIds(), "routeTableIds", e.routeTableIds(),
                        "securityGroups", e.groups().stream().map(SecurityGroupIdentifier::groupId)
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
                collect(result, warnings, "transitGateways", "ec2:DescribeTransitGateways", () -> pages(token -> {
                    DescribeTransitGatewaysResponse r = ec2.describeTransitGateways(
                            DescribeTransitGatewaysRequest.builder().nextToken(token).build());
                    return new Page<>(r.transitGateways(), r.nextToken());
                }).stream().map(g -> object("id", g.transitGatewayId(), "name", name(g.tags()),
                        "state", g.stateAsString(), "ownerId", g.ownerId())).collect(Collectors.toList()));
                collect(result, warnings, "transitAttachments", "ec2:DescribeTransitGatewayAttachments", () -> pages(token -> {
                    DescribeTransitGatewayAttachmentsResponse r = ec2.describeTransitGatewayAttachments(
                            DescribeTransitGatewayAttachmentsRequest.builder().nextToken(token).build());
                    return new Page<>(r.transitGatewayAttachments(), r.nextToken());
                }).stream().map(a -> object("id", a.transitGatewayAttachmentId(), "transitGatewayId",
                        a.transitGatewayId(), "resourceId", a.resourceId(), "resourceType",
                        a.resourceTypeAsString(), "state", a.stateAsString())).collect(Collectors.toList()));
                collect(result, warnings, "transitRouteTables", "ec2:DescribeTransitGatewayRouteTables", () -> pages(token -> {
                    DescribeTransitGatewayRouteTablesResponse r = ec2.describeTransitGatewayRouteTables(
                            DescribeTransitGatewayRouteTablesRequest.builder().nextToken(token).build());
                    return new Page<>(r.transitGatewayRouteTables(), r.nextToken());
                }).stream().map(t -> {
                    Map<String, Object> table = object("id", t.transitGatewayRouteTableId(),
                            "transitGatewayId", t.transitGatewayId(), "name", name(t.tags()),
                            "state", t.stateAsString());
                    try {
                        table.put("routes", pages(token -> {
                            SearchTransitGatewayRoutesResponse r = ec2.searchTransitGatewayRoutes(
                                    SearchTransitGatewayRoutesRequest.builder()
                                            .transitGatewayRouteTableId(t.transitGatewayRouteTableId())
                                            .filters(Filter.builder().name("state")
                                                    .values("active", "blackhole").build())
                                            .nextToken(token).build());
                            if (Boolean.TRUE.equals(r.additionalRoutesAvailable()) && r.nextToken() == null) {
                                warnings.add("Transit gateway route table " + t.transitGatewayRouteTableId()
                                        + " has additional routes that AWS did not return.");
                            }
                            return new Page<>(r.routes(), r.nextToken());
                        }).stream().map(r -> object("destination", r.destinationCidrBlock(),
                                "prefixListId", r.prefixListId(), "state", r.stateAsString(),
                                "type", r.typeAsString(), "attachments", r.transitGatewayAttachments().stream()
                                        .map(a -> object("id", a.transitGatewayAttachmentId(),
                                                "resourceId", a.resourceId(),
                                                "resourceType", a.resourceTypeAsString()))
                                        .collect(Collectors.toList()))).collect(Collectors.toList()));
                    } catch (AwsServiceException | SdkClientException exception) {
                        warn(warnings, "ec2:SearchTransitGatewayRoutes (" + t.transitGatewayRouteTableId() + ")",
                                exception);
                    }
                    return table;
                }).collect(Collectors.toList()));
                collect(result, warnings, "interfaces", "ec2:DescribeNetworkInterfaces", () -> pages(token -> {
                    DescribeNetworkInterfacesResponse r = ec2.describeNetworkInterfaces(
                            DescribeNetworkInterfacesRequest.builder().nextToken(token).build());
                    return new Page<>(r.networkInterfaces(), r.nextToken());
                }).stream().map(i -> object("id", i.networkInterfaceId(), "name", name(i.tagSet()),
                        "vpcId", i.vpcId(), "subnetId", i.subnetId(), "description", i.description(),
                        "type", i.interfaceTypeAsString(), "privateIp", i.privateIpAddress(),
                        "publicIp", i.association() == null ? null : i.association().publicIp(),
                        "instanceId", i.attachment() == null ? null : i.attachment().instanceId(),
                        "securityGroups", i.groups().stream().map(GroupIdentifier::groupId)
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
                collect(result, warnings, "instances", "ec2:DescribeInstances", () -> pages(token -> {
                    DescribeInstancesResponse r = ec2.describeInstances(
                            DescribeInstancesRequest.builder().nextToken(token).build());
                    return new Page<>(r.reservations().stream().flatMap(x -> x.instances().stream())
                            .collect(Collectors.toList()), r.nextToken());
                }).stream().map(i -> object("id", i.instanceId(), "name", name(i.tags()),
                        "vpcId", i.vpcId(), "subnetId", i.subnetId(), "state", i.state() == null ? null
                                : i.state().nameAsString(), "instanceType", i.instanceTypeAsString(),
                        "privateIp", i.privateIpAddress(), "publicIp", i.publicIpAddress(),
                        "securityGroups", i.securityGroups().stream().map(GroupIdentifier::groupId)
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
                collect(result, warnings, "networkAcls", "ec2:DescribeNetworkAcls", () -> pages(token -> {
                    DescribeNetworkAclsResponse r = ec2.describeNetworkAcls(
                            DescribeNetworkAclsRequest.builder().nextToken(token).build());
                    return new Page<>(r.networkAcls(), r.nextToken());
                }).stream().map(a -> object("id", a.networkAclId(), "name", name(a.tags()), "vpcId", a.vpcId(),
                        "isDefault", a.isDefault(), "subnetIds", a.associations().stream()
                                .map(NetworkAclAssociation::subnetId).collect(Collectors.toList()),
                        "entries", a.entries().stream().map(e -> object("rule", e.ruleNumber(),
                                "action", e.ruleActionAsString(), "egress", e.egress(), "protocol", e.protocol(),
                                "cidr", first(e.cidrBlock(), e.ipv6CidrBlock()), "fromPort",
                                e.portRange() == null ? null : e.portRange().from(), "toPort",
                                e.portRange() == null ? null : e.portRange().to()))
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
            }
            try (ElasticLoadBalancingV2Client elb = session.createElasticLoadBalancingClient(Region.of(selected))) {
                collect(result, warnings, "loadBalancers", "elasticloadbalancing:DescribeLoadBalancers", () -> pages(token -> {
                    DescribeLoadBalancersResponse r = elb.describeLoadBalancers(
                            DescribeLoadBalancersRequest.builder().marker(token).build());
                    return new Page<>(r.loadBalancers(), r.nextMarker());
                }).stream().map(l -> {
                    Map<String, Object> balancer = object("id", l.loadBalancerArn(), "name", l.loadBalancerName(),
                            "type", l.typeAsString(), "scheme", l.schemeAsString(), "vpcId", l.vpcId(),
                            "dnsName", l.dnsName(), "securityGroups", l.securityGroups(),
                            "subnetIds", l.availabilityZones().stream().map(z -> z.subnetId())
                                    .collect(Collectors.toList()));
                    try {
                        balancer.put("listeners", pages(token -> {
                            DescribeListenersResponse r = elb.describeListeners(DescribeListenersRequest.builder()
                                    .loadBalancerArn(l.loadBalancerArn()).marker(token).build());
                            return new Page<>(r.listeners(), r.nextMarker());
                        }).stream().map(x -> object("port", x.port(), "protocol", x.protocolAsString(),
                                "targetGroups", x.defaultActions().stream().flatMap(a -> {
                                    List<String> arns = new ArrayList<>();
                                    if (a.targetGroupArn() != null) {
                                        arns.add(a.targetGroupArn());
                                    }
                                    if (a.forwardConfig() != null) {
                                        a.forwardConfig().targetGroups().forEach(t -> arns.add(t.targetGroupArn()));
                                    }
                                    return arns.stream();
                                }).distinct().collect(Collectors.toList()))).collect(Collectors.toList()));
                    } catch (AwsServiceException | SdkClientException exception) {
                        warn(warnings, "elasticloadbalancing:DescribeListeners (" + l.loadBalancerName() + ")",
                                exception);
                    }
                    return balancer;
                }).collect(Collectors.toList()));
                collect(result, warnings, "targetGroups", "elasticloadbalancing:DescribeTargetGroups", () -> pages(token -> {
                    DescribeTargetGroupsResponse r = elb.describeTargetGroups(
                            DescribeTargetGroupsRequest.builder().marker(token).build());
                    return new Page<>(r.targetGroups(), r.nextMarker());
                }).stream().map(g -> {
                    Map<String, Object> group = object("id", g.targetGroupArn(), "name", g.targetGroupName(),
                            "vpcId", g.vpcId(), "protocol", g.protocolAsString(), "port", g.port(),
                            "targetType", g.targetTypeAsString(), "loadBalancers", g.loadBalancerArns());
                    try {
                        group.put("targets", elb.describeTargetHealth(DescribeTargetHealthRequest.builder()
                                .targetGroupArn(g.targetGroupArn()).build()).targetHealthDescriptions().stream()
                                .map(t -> object("id", t.target().id(), "port", t.target().port(), "health",
                                        t.targetHealth() == null ? null : t.targetHealth().stateAsString()))
                                .collect(Collectors.toList()));
                    } catch (AwsServiceException | SdkClientException exception) {
                        warn(warnings, "elasticloadbalancing:DescribeTargetHealth (" + g.targetGroupName() + ")",
                                exception);
                    }
                    return group;
                }).collect(Collectors.toList()));
            }
            try (RdsClient rds = session.createRdsClient(Region.of(selected))) {
                collect(result, warnings, "databases", "rds:DescribeDBInstances", () -> pages(token -> {
                    DescribeDbInstancesResponse r = rds.describeDBInstances(
                            DescribeDbInstancesRequest.builder().marker(token).build());
                    return new Page<>(r.dbInstances(), r.marker());
                }).stream().map(d -> object("id", d.dbInstanceIdentifier(), "name", d.dbInstanceIdentifier(),
                        "engine", d.engine(), "instanceClass", d.dbInstanceClass(), "status", d.dbInstanceStatus(),
                        "vpcId", d.dbSubnetGroup() == null ? null : d.dbSubnetGroup().vpcId(),
                        "subnetIds", d.dbSubnetGroup() == null ? Collections.emptyList()
                                : d.dbSubnetGroup().subnets().stream().map(x -> x.subnetIdentifier())
                                        .collect(Collectors.toList()),
                        "endpoint", d.endpoint() == null ? null : d.endpoint().address(),
                        "port", d.endpoint() == null ? null : d.endpoint().port(),
                        "multiAz", d.multiAZ(), "publiclyAccessible", d.publiclyAccessible(),
                        "securityGroups", d.vpcSecurityGroups().stream().map(x -> x.vpcSecurityGroupId())
                                .collect(Collectors.toList()))).collect(Collectors.toList()));
            }
            result.put("flow", TopologyFlowBuilder.build(result));
        }
        result.put("warnings", warnings);
        cache.put(key, new CachedSnapshot(result, Instant.now().plus(CACHE_TTL)));
        return result;
    }

    public synchronized void removeAccount(String accountId) {
        cache.keySet().removeIf(key -> key.startsWith(accountId + ":"));
    }

    private void collect(Map<String, Object> result, List<String> warnings, String key,
                         String operation, java.util.function.Supplier<List<Map<String, Object>>> supplier) {
        try {
            result.put(key, supplier.get());
        } catch (AwsServiceException | SdkClientException exception) {
            warn(warnings, operation, exception);
        }
    }

    private void warn(List<String> warnings, String operation, RuntimeException exception) {
        String code = exception instanceof AwsServiceException && ((AwsServiceException) exception).awsErrorDetails() != null
                ? ((AwsServiceException) exception).awsErrorDetails().errorCode() : exception.getClass().getSimpleName();
        String reason = denialReason(exception);
        warnings.add(operation + " failed (" + code + (reason == null ? "" : ": " + reason)
                + "); this part of the diagram is unavailable.");
        LOGGER.warn("{} failed during topology discovery.", operation, exception);
    }

    private static String denialReason(RuntimeException exception) {
        if (!(exception instanceof AwsServiceException) || ((AwsServiceException) exception).awsErrorDetails() == null) {
            return null;
        }
        String message = ((AwsServiceException) exception).awsErrorDetails().errorMessage();
        if (message == null) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(because no identity-based policy allows[^.]*|with an explicit deny in [^:.]*"
                        + "(?:: arn:[^\\s.]+)?|because no [a-z -]+ policy allows[^.]*)").matcher(message);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private static List<Map<String, Object>> permissions(List<IpPermission> rules) {
        return rules.stream().map(p -> object("protocol", p.ipProtocol(), "fromPort", p.fromPort(),
                "toPort", p.toPort(), "ipv4", p.ipRanges().stream().map(IpRange::cidrIp).collect(Collectors.toList()),
                "ipv6", p.ipv6Ranges().stream().map(Ipv6Range::cidrIpv6).collect(Collectors.toList()),
                "prefixLists", p.prefixListIds().stream().map(PrefixListId::prefixListId).collect(Collectors.toList()),
                "sourceGroups", p.userIdGroupPairs().stream().map(UserIdGroupPair::groupId)
                        .collect(Collectors.toList()))).collect(Collectors.toList());
    }

    private static String name(List<Tag> tags) {
        return tags.stream().filter(t -> "Name".equals(t.key())).map(Tag::value).findFirst().orElse(null);
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private static Map<String, Object> object(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i += 2) {
            result.put((String) values[i], values[i + 1]);
        }
        return result;
    }

    private static <T> List<T> pages(Function<String, Page<T>> fetch) {
        List<T> result = new ArrayList<>();
        String token = null;
        do {
            Page<T> page = fetch.apply(token);
            result.addAll(page.items);
            token = page.nextToken;
        } while (token != null && !token.isEmpty());
        return result;
    }

    private static class Page<T> {
        private final List<T> items;
        private final String nextToken;
        private Page(List<T> items, String nextToken) {
            this.items = items;
            this.nextToken = nextToken;
        }
    }

    private static class CachedSnapshot {
        private final Map<String, Object> snapshot;
        private final Instant expiresAt;
        private CachedSnapshot(Map<String, Object> snapshot, Instant expiresAt) {
            this.snapshot = snapshot;
            this.expiresAt = expiresAt;
        }
    }
}
