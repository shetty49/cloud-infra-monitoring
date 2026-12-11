package com.cloudmonitoring.architecture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Derives a request-flow graph (internet, gateways, load balancers, compute, databases) from a discovered
 * topology snapshot. Edges are only produced from configuration that AWS reported, never guessed.
 */
final class TopologyFlowBuilder {
    private TopologyFlowBuilder() {
    }

    static Map<String, Object> build(Map<String, Object> snapshot) {
        Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
        Map<String, Map<String, Object>> edges = new LinkedHashMap<>();
        List<Map<String, Object>> subnets = list(snapshot, "subnets");
        List<Map<String, Object>> instances = list(snapshot, "instances");
        List<Map<String, Object>> balancers = list(snapshot, "loadBalancers");
        List<Map<String, Object>> groups = list(snapshot, "targetGroups");
        List<Map<String, Object>> databases = list(snapshot, "databases");
        List<Map<String, Object>> gateways = list(snapshot, "internetGateways");
        List<Map<String, Object>> nats = list(snapshot, "natGateways");
        List<Map<String, Object>> securityGroups = list(snapshot, "securityGroups");

        Map<String, Object> subnetById = byId(subnets);
        Map<String, Object> groupById = byId(securityGroups);
        Map<String, Object> groupByArn = byId(groups);

        for (Map<String, Object> gateway : gateways) {
            for (Map<String, Object> attachment : maps(gateway.get("attachments"))) {
                String vpc = text(attachment.get("vpcId"));
                String id = text(gateway.get("id"));
                node(nodes, id, "internet-gateway", gateway, vpc, null);
                node(nodes, "internet", "internet", Collections.singletonMap("name", "Internet"), null, null);
                edge(edges, "internet", id, "public traffic", "traffic");
            }
        }
        for (Map<String, Object> nat : nats) {
            String id = text(nat.get("id"));
            node(nodes, id, "nat-gateway", nat, text(nat.get("vpcId")), text(nat.get("subnetId")));
            String igw = gatewayFor(gateways, text(nat.get("vpcId")));
            if (igw != null) {
                edge(edges, id, igw, "outbound", "egress");
            }
        }
        for (Map<String, Object> balancer : balancers) {
            String id = text(balancer.get("id"));
            node(nodes, id, "load-balancer", balancer, text(balancer.get("vpcId")), null);
            if ("internet-facing".equals(text(balancer.get("scheme")))) {
                String igw = gatewayFor(gateways, text(balancer.get("vpcId")));
                if (igw != null) {
                    edge(edges, igw, id, ports(balancer), "traffic");
                }
            }
            for (Map<String, Object> listener : maps(balancer.get("listeners"))) {
                for (Object arn : objects(listener.get("targetGroups"))) {
                    Map<String, Object> group = cast(groupByArn.get(arn));
                    if (group == null) {
                        continue;
                    }
                    for (Map<String, Object> target : maps(group.get("targets"))) {
                        Map<String, Object> instance = findInstance(instances, text(target.get("id")));
                        if (instance != null) {
                            String health = text(target.get("health"));
                            String label = listener.get("protocol") + " " + listener.get("port") + " → "
                                    + target.get("port") + (health == null || "healthy".equals(health) ? ""
                                    : " ⚠ " + health);
                            edge(edges, id, text(instance.get("id")), label, "traffic");
                        }
                    }
                }
            }
        }
        for (Map<String, Object> instance : instances) {
            String state = text(instance.get("state"));
            if ("terminated".equals(state) || "shutting-down".equals(state)) {
                continue;
            }
            String id = text(instance.get("id"));
            Map<String, Object> subnet = cast(subnetById.get(instance.get("subnetId")));
            node(nodes, id, "instance", instance, text(instance.get("vpcId")), text(instance.get("subnetId")));
            nodes.get(id).put("availabilityZone", subnet == null ? null : subnet.get("availabilityZone"));
            String defaultTarget = defaultRouteTarget(snapshot, text(instance.get("vpcId")),
                    text(instance.get("subnetId")));
            if (defaultTarget != null && defaultTarget.startsWith("igw-") && instance.get("publicIp") != null) {
                edge(edges, defaultTarget, id, "public IP " + instance.get("publicIp"), "traffic");
            } else if (defaultTarget != null && defaultTarget.startsWith("nat-") && nodes.containsKey(defaultTarget)) {
                edge(edges, id, defaultTarget, "outbound", "egress");
            }
        }
        for (Map<String, Object> database : databases) {
            String id = "db:" + database.get("id");
            node(nodes, id, "database", database, text(database.get("vpcId")), firstSubnet(database));
            for (Map<String, Object> instance : instances) {
                String port = allowedPort(database, instance, groupById);
                if (port != null) {
                    edge(edges, text(instance.get("id")), id, port, "traffic");
                }
            }
        }
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("nodes", new ArrayList<>(nodes.values()));
        flow.put("edges", new ArrayList<>(edges.values()));
        return flow;
    }

    private static String gatewayFor(List<Map<String, Object>> gateways, String vpcId) {
        for (Map<String, Object> gateway : gateways) {
            for (Map<String, Object> attachment : maps(gateway.get("attachments"))) {
                if (vpcId != null && vpcId.equals(attachment.get("vpcId"))) {
                    return text(gateway.get("id"));
                }
            }
        }
        return null;
    }

    private static String defaultRouteTarget(Map<String, Object> snapshot, String vpcId, String subnetId) {
        Map<String, Object> table = null;
        for (Map<String, Object> candidate : list(snapshot, "routeTables")) {
            if (!vpcId.equals(candidate.get("vpcId"))) {
                continue;
            }
            for (Map<String, Object> association : maps(candidate.get("associations"))) {
                if (subnetId != null && subnetId.equals(association.get("subnetId"))) {
                    table = candidate;
                } else if (table == null && Boolean.TRUE.equals(association.get("main"))) {
                    table = candidate;
                }
            }
            if (table != null && hasSubnet(table, subnetId)) {
                break;
            }
        }
        if (table == null) {
            return null;
        }
        for (Map<String, Object> route : maps(table.get("routes"))) {
            if ("0.0.0.0/0".equals(route.get("destination")) || "::/0".equals(route.get("destination"))) {
                return text(route.get("target"));
            }
        }
        return null;
    }

    private static boolean hasSubnet(Map<String, Object> table, String subnetId) {
        for (Map<String, Object> association : maps(table.get("associations"))) {
            if (subnetId != null && subnetId.equals(association.get("subnetId"))) {
                return true;
            }
        }
        return false;
    }

    private static String allowedPort(Map<String, Object> database, Map<String, Object> instance,
                                      Map<String, Object> groupById) {
        if (database.get("vpcId") == null || !database.get("vpcId").equals(instance.get("vpcId"))) {
            return null;
        }
        Set<String> sources = new LinkedHashSet<>();
        for (Object id : objects(instance.get("securityGroups"))) {
            sources.add(String.valueOf(id));
        }
        for (Object groupId : objects(database.get("securityGroups"))) {
            Map<String, Object> group = cast(groupById.get(groupId));
            if (group == null) {
                continue;
            }
            for (Map<String, Object> rule : maps(group.get("inbound"))) {
                for (Object source : objects(rule.get("sourceGroups"))) {
                    if (sources.contains(String.valueOf(source))) {
                        Object from = rule.get("fromPort");
                        return from == null ? "all ports" : "port " + from;
                    }
                }
            }
        }
        return null;
    }

    private static Map<String, Object> findInstance(List<Map<String, Object>> instances, String target) {
        for (Map<String, Object> instance : instances) {
            if (target != null && (target.equals(instance.get("id")) || target.equals(instance.get("privateIp")))) {
                return instance;
            }
        }
        return null;
    }

    private static String ports(Map<String, Object> balancer) {
        List<String> ports = new ArrayList<>();
        for (Map<String, Object> listener : maps(balancer.get("listeners"))) {
            ports.add(listener.get("protocol") + " " + listener.get("port"));
        }
        return ports.isEmpty() ? "traffic" : String.join(", ", ports);
    }

    private static String firstSubnet(Map<String, Object> database) {
        List<Object> subnets = objects(database.get("subnetIds"));
        return subnets.isEmpty() ? null : String.valueOf(subnets.get(0));
    }

    private static void node(Map<String, Map<String, Object>> nodes, String id, String type,
                             Map<String, ?> source, String vpcId, String subnetId) {
        if (id == null || nodes.containsKey(id)) {
            return;
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("name", source.get("name") == null ? source.get("id") : source.get("name"));
        node.put("vpcId", vpcId);
        node.put("subnetId", subnetId);
        node.put("detail", new LinkedHashMap<String, Object>(source));
        nodes.put(id, node);
    }

    private static void edge(Map<String, Map<String, Object>> edges, String from, String to, String label,
                             String kind) {
        if (from == null || to == null) {
            return;
        }
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("from", from);
        edge.put("to", to);
        edge.put("label", label);
        edge.put("kind", kind);
        edges.putIfAbsent(from + ">" + to, edge);
    }

    private static Map<String, Object> byId(List<Map<String, Object>> items) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            result.put(text(item.get("id")), item);
        }
        return result;
    }

    private static List<Map<String, Object>> list(Map<String, Object> snapshot, String key) {
        return maps(snapshot.get(key));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value instanceof List ? (List<Map<String, Object>>) value : Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> objects(Object value) {
        return value instanceof List ? (List<Object>) value : Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
