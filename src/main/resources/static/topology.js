(function () {
    "use strict";

    var accountId = "";
    var snapshot = null;
    var inventory = null;
    var sequence = 0;
    var inventorySequence = 0;
    var activeView = "topology";
    var region = document.getElementById("topology-region");
    var refresh = document.getElementById("refresh-topology");
    var message = document.getElementById("topology-message");
    var diagram = document.getElementById("topology-diagram");
    var details = document.getElementById("topology-details");
    var detailsIntro = document.getElementById("topology-details-intro");
    var serviceMessage = document.getElementById("services-message");
    var serviceList = document.getElementById("services-list");

    function element(tag, className, text) {
        var node = document.createElement(tag);
        if (className) {
            node.className = className;
        }
        if (text !== undefined && text !== null) {
            node.textContent = text;
        }
        return node;
    }

    function title(item) {
        return item.name ? item.name + " · " + item.id : item.id;
    }

    function selectResource(label, item) {
        detailsIntro.textContent = label;
        details.replaceChildren();
        Object.keys(item).forEach(function (key) {
            var value = item[key];
            var row = element("div", "topology-detail-row");
            row.appendChild(element("strong", null, key.replace(/([A-Z])/g, " $1")));
            var display = value === null || value === undefined ? "Not reported"
                : typeof value === "object" ? JSON.stringify(value, null, 2) : String(value);
            row.appendChild(element(typeof value === "object" && value !== null ? "pre" : "span", null, display));
            details.appendChild(row);
        });
    }

    function resourceButton(label, item, subtext) {
        var button = element("button", "topology-node");
        button.type = "button";
        button.appendChild(element("strong", null, label));
        button.appendChild(element("span", null, title(item)));
        if (subtext) {
            button.appendChild(element("small", null, subtext));
        }
        button.title = label + ": " + title(item) + (subtext ? " · " + subtext : "");
        button.addEventListener("click", function () { selectResource(label, item); });
        button.addEventListener("focus", function () { selectResource(label, item); });
        button.addEventListener("mouseenter", function () { selectResource(label, item); });
        return button;
    }

    function effectiveRouteTable(subnet) {
        if (!snapshot.routeTables) {
            return null;
        }
        var tables = snapshot.routeTables.filter(function (table) { return table.vpcId === subnet.vpcId; });
        var usable = function (association) {
            return !association.state || association.state === "associated";
        };
        return tables.find(function (table) {
            return table.associations.some(function (a) { return usable(a) && a.subnetId === subnet.id; });
        }) || tables.find(function (table) {
            return table.associations.some(function (a) { return usable(a) && a.main; });
        }) || null;
    }

    function renderSubnet(subnet) {
        var box = element("div", "topology-subnet");
        box.appendChild(resourceButton("Subnet", subnet, subnet.cidr || "CIDR not reported"));
        var route = effectiveRouteTable(subnet);
        if (route) {
            var line = element("div", "topology-association");
            line.appendChild(element("span", "topology-arrow", "↓ associated route table"));
            line.appendChild(resourceButton("Route table", route, route.routes.length + " configured routes"));
            route.routes.slice(0, 3).forEach(function (entry) {
                line.appendChild(element("span", "topology-route",
                    "↳ " + (entry.destination || "Unknown destination") + " → "
                        + (entry.target || "Unknown target") + (entry.state ? " · " + entry.state : "")));
            });
            if (route.routes.length > 3) {
                line.appendChild(element("span", "topology-muted",
                    "+" + (route.routes.length - 3) + " more routes; select the route table for all"));
            }
            box.appendChild(line);
        } else {
            box.appendChild(element("p", "topology-muted", snapshot.routeTables
                ? "Route table association not reported." : "Route tables unavailable."));
        }
        if (snapshot.interfaces) {
            var interfaces = snapshot.interfaces.filter(function (item) { return item.subnetId === subnet.id; });
            interfaces.forEach(function (item) {
                var associatedGroups = (snapshot.securityGroups || []).filter(function (group) {
                    return item.securityGroups.indexOf(group.id) !== -1;
                });
                var detail = Object.assign({}, item, {
                    securityGroupRules: snapshot.securityGroups ? associatedGroups : "Unavailable"
                });
                box.appendChild(resourceButton("Network interface", detail,
                    [item.instanceId, item.description, item.privateIp].filter(Boolean).join(" · ")));
            });
        } else {
            box.appendChild(element("p", "topology-muted", "Network interfaces unavailable."));
        }
        (snapshot.natGateways || []).filter(function (g) { return g.subnetId === subnet.id; })
            .forEach(function (g) { box.appendChild(resourceButton("NAT gateway", g, g.state)); });
        return box;
    }

    function renderVpc(vpc) {
        var box = element("section", "topology-vpc");
        var heading = element("div", "topology-vpc-heading");
        heading.appendChild(resourceButton("VPC", vpc, vpc.cidr || "CIDR not reported"));
        var connections = element("div", "topology-connections");
        (snapshot.internetGateways || []).forEach(function (gateway) {
            if (gateway.attachments.some(function (a) { return a.vpcId === vpc.id; })) {
                connections.appendChild(resourceButton("Internet gateway attachment", gateway));
            }
        });
        (snapshot.transitAttachments || []).filter(function (a) { return a.resourceId === vpc.id; })
            .forEach(function (a) { connections.appendChild(resourceButton("Transit gateway attachment", a, a.transitGatewayId)); });
        (snapshot.vpcEndpoints || []).filter(function (e) { return e.vpcId === vpc.id; })
            .forEach(function (e) { connections.appendChild(resourceButton("VPC endpoint", e, e.serviceName)); });
        heading.appendChild(connections);
        box.appendChild(heading);
        var configuration = element("details", "topology-configuration");
        configuration.appendChild(element("summary", null, "All route tables and security groups in this VPC"));
        var configurationNodes = element("div", "topology-connections");
        (snapshot.routeTables || []).filter(function (t) { return t.vpcId === vpc.id; })
            .forEach(function (t) { configurationNodes.appendChild(resourceButton("Route table", t, t.routes.length + " configured routes")); });
        (snapshot.securityGroups || []).filter(function (g) { return g.vpcId === vpc.id; })
            .forEach(function (g) { configurationNodes.appendChild(resourceButton("Security group", g, g.description)); });
        if (!snapshot.routeTables || !snapshot.securityGroups) {
            configurationNodes.appendChild(element("p", "topology-muted", "Some configuration is unavailable; see discovery warnings."));
        } else if (!configurationNodes.children.length) {
            configurationNodes.appendChild(element("p", "topology-muted", "No route tables or security groups reported."));
        }
        configuration.appendChild(configurationNodes);
        box.appendChild(configuration);
        if (!snapshot.subnets) {
            box.appendChild(element("p", "topology-muted", "Subnets unavailable."));
            return box;
        }
        var subnets = snapshot.subnets.filter(function (item) { return item.vpcId === vpc.id; });
        if (!subnets.length) {
            box.appendChild(element("p", "topology-muted", "No subnets reported for this VPC."));
            return box;
        }
        var zones = {};
        subnets.forEach(function (subnet) {
            var zone = subnet.availabilityZone || "Unknown Availability Zone";
            if (!zones[zone]) { zones[zone] = []; }
            zones[zone].push(subnet);
        });
        var columns = element("div", "topology-zones");
        Object.keys(zones).sort().forEach(function (zone) {
            var column = element("section", "topology-zone");
            column.appendChild(element("h4", null, zone));
            zones[zone].forEach(function (subnet) { column.appendChild(renderSubnet(subnet)); });
            columns.appendChild(column);
        });
        box.appendChild(columns);
        return box;
    }

    var flowDiagram = document.getElementById("flow-diagram");
    var SVG = "http://www.w3.org/2000/svg";
    var FLOW_COLUMNS = {"internet": 0, "internet-gateway": 1, "nat-gateway": 1, "load-balancer": 2, "instance": 3, "database": 4};
    var FLOW_TITLES = ["Internet", "Gateways", "Load balancers", "Compute", "Databases"];
    var FLOW_LABELS = {"internet": "Internet", "internet-gateway": "Internet gateway", "nat-gateway": "NAT gateway",
        "load-balancer": "Load balancer", "instance": "EC2 instance", "database": "Database"};

    function svg(tag, attributes, text) {
        var node = document.createElementNS(SVG, tag);
        Object.keys(attributes || {}).forEach(function (key) { node.setAttribute(key, attributes[key]); });
        if (text !== undefined) { node.textContent = text; }
        return node;
    }

    function shorten(value, length) {
        value = String(value === null || value === undefined ? "" : value);
        return value.length > length ? value.slice(0, length - 1) + "…" : value;
    }

    function flowSubtext(node) {
        var d = node.detail || {};
        if (node.type === "instance") { return [d.privateIp, node.availabilityZone].filter(Boolean).join(" · "); }
        if (node.type === "load-balancer") {
            var kinds = {application: "ALB", network: "NLB", gateway: "GWLB"};
            return [kinds[d.type] || d.type, d.scheme].filter(Boolean).join(" · ");
        }
        if (node.type === "database") { return [d.engine, d.instanceClass].filter(Boolean).join(" · "); }
        if (node.type === "nat-gateway") { return d.state || ""; }
        return node.id === "internet" ? "" : (d.state || "");
    }

    function flowDetail(node) {
        var detail = Object.assign({}, node.detail || {});
        if (snapshot.securityGroups && detail.securityGroups) {
            detail.securityGroupRules = snapshot.securityGroups.filter(function (group) {
                return detail.securityGroups.indexOf(group.id) !== -1;
            });
        }
        var subnet = (snapshot.subnets || []).find(function (item) { return item.id === node.subnetId; });
        if (subnet) {
            detail.subnet = subnet.name ? subnet.name + " · " + subnet.id : subnet.id;
            detail.subnetCidr = subnet.cidr;
        }
        return detail;
    }

    function renderFlowVpc(vpc, flow) {
        var nodes = flow.nodes.filter(function (node) { return node.vpcId === vpc.id; });
        var ids = {};
        nodes.forEach(function (node) { ids[node.id] = true; });
        var edges = flow.edges.filter(function (edge) {
            return (ids[edge.from] || edge.from === "internet") && ids[edge.to];
        });
        if (edges.some(function (edge) { return edge.from === "internet"; })) {
            nodes = flow.nodes.filter(function (node) { return node.id === "internet"; }).concat(nodes);
            ids.internet = true;
        }
        var section = element("section", "topology-vpc flow-vpc");
        var heading = element("div", "topology-vpc-heading");
        heading.appendChild(resourceButton("VPC", vpc, vpc.cidr || "CIDR not reported"));
        section.appendChild(heading);
        if (!nodes.length) {
            section.appendChild(element("p", "topology-muted",
                "No gateways, load balancers, instances or databases reported in this VPC."));
            return section;
        }
        var columns = [[], [], [], [], []];
        nodes.forEach(function (node) { columns[FLOW_COLUMNS[node.type]].push(node); });
        var width = 190, height = 72, gapY = 28, left = 24, top = 44, gapX = 130;
        var rows = Math.max.apply(null, columns.map(function (c) { return c.length; }));
        var canvasWidth = left * 2 + 5 * width + 4 * gapX;
        var canvasHeight = top + rows * (height + gapY) + 40;
        var canvas = svg("svg", {"class": "flow-canvas", "viewBox": "0 0 " + canvasWidth + " " + canvasHeight,
            "width": canvasWidth, "height": canvasHeight, "role": "group",
            "aria-label": "Request flow for VPC " + (vpc.name || vpc.id)});
        var defs = svg("defs");
        ["traffic", "egress"].forEach(function (kind) {
            var marker = svg("marker", {"id": "flow-arrow-" + kind + "-" + vpc.id, "viewBox": "0 0 10 10",
                "refX": "9", "refY": "5", "markerWidth": "7", "markerHeight": "7", "orient": "auto-start-reverse"});
            marker.appendChild(svg("path", {"d": "M0,0 L10,5 L0,10 z", "class": "flow-arrow-head " + kind}));
            defs.appendChild(marker);
        });
        canvas.appendChild(defs);
        var positions = {};
        columns.forEach(function (column, index) {
            var x = left + index * (width + gapX);
            if (column.length) {
                canvas.appendChild(svg("text", {"x": x, "y": 24, "class": "flow-column-title"}, FLOW_TITLES[index]));
            }
            column.forEach(function (node, row) {
                positions[node.id] = {x: x, y: top + row * (height + gapY), column: index};
            });
        });
        edges.forEach(function (edge) {
            var a = positions[edge.from], b = positions[edge.to];
            if (!a || !b) { return; }
            var forward = b.column > a.column;
            var startX = forward ? a.x + width : a.x + width / 2;
            var startY = forward ? a.y + height / 2 : a.y + height;
            var endX = forward ? b.x : b.x + width / 2;
            var endY = forward ? b.y + height / 2 : b.y + height;
            var path = forward
                ? "M" + startX + "," + startY + " C" + (startX + 50) + "," + startY + " " + (endX - 50) + "," + endY + " " + endX + "," + endY
                : "M" + startX + "," + startY + " C" + startX + "," + (startY + 50) + " " + endX + "," + (endY + 50) + " " + endX + "," + endY;
            var line = svg("path", {"d": path, "class": "flow-edge " + edge.kind, "fill": "none",
                "marker-end": "url(#flow-arrow-" + (edge.kind === "egress" ? "egress" : "traffic") + "-" + vpc.id + ")"});
            line.appendChild(svg("title", {}, edge.from + " → " + edge.to + " · " + edge.label));
            canvas.appendChild(line);
            if (edge.label) {
                canvas.appendChild(svg("text", {"x": forward ? (startX + endX) / 2 : (startX + endX) / 2,
                    "y": forward ? (startY + endY) / 2 - 6 : Math.max(startY, endY) + 38,
                    "class": "flow-edge-label", "text-anchor": "middle"}, shorten(edge.label, 24)));
            }
        });
        nodes.forEach(function (node) {
            var p = positions[node.id];
            var group = svg("g", {"class": "flow-node " + node.type, "tabindex": "0", "role": "button",
                "transform": "translate(" + p.x + "," + p.y + ")"});
            group.appendChild(svg("title", {}, FLOW_LABELS[node.type] + ": " + node.name));
            group.appendChild(svg("rect", {"width": width, "height": height, "rx": 10}));
            group.appendChild(svg("text", {"x": 12, "y": 22, "class": "flow-node-type"}, FLOW_LABELS[node.type]));
            group.appendChild(svg("text", {"x": 12, "y": 42, "class": "flow-node-name"}, shorten(node.name, 24)));
            group.appendChild(svg("text", {"x": 12, "y": 60, "class": "flow-node-sub"}, shorten(flowSubtext(node), 28)));
            var show = function () { selectResource(FLOW_LABELS[node.type], flowDetail(node)); };
            group.addEventListener("click", show);
            group.addEventListener("focus", show);
            group.addEventListener("mouseenter", show);
            canvas.appendChild(group);
        });
        var scroller = element("div", "flow-scroll");
        scroller.appendChild(canvas);
        section.appendChild(scroller);
        return section;
    }

    function renderFlow() {
        flowDiagram.replaceChildren();
        if (!snapshot) { return; }
        var flow = snapshot.flow;
        if (!snapshot.vpcs || !flow) {
            flowDiagram.appendChild(element("p", "topology-muted",
                "Flow diagram unavailable; see the discovery warnings above."));
            return;
        }
        if (!snapshot.vpcs.length) {
            flowDiagram.appendChild(element("p", "topology-muted", "No VPCs were reported in this Region."));
            return;
        }
        var legend = element("p", "topology-note flow-legend",
            "Solid arrows follow configured request paths (internet gateway → load balancer listener → target group → instance, "
            + "and instance → database where the database security group allows the instance's security group). "
            + "Dashed arrows are outbound routes via NAT. Select a box for details.");
        flowDiagram.appendChild(legend);
        snapshot.vpcs.forEach(function (vpc) { flowDiagram.appendChild(renderFlowVpc(vpc, flow)); });
    }

    function renderTopology() {
        renderFlow();
        diagram.replaceChildren();
        details.replaceChildren();
        detailsIntro.textContent = "Select or focus a resource to inspect its configuration.";
        if (!snapshot) { return; }
        var heading = element("div", "topology-region-heading", "AWS Region · " + snapshot.region);
        diagram.appendChild(heading);
        if (snapshot.transitGateways && snapshot.transitGateways.length) {
            var transit = element("section", "topology-transit");
            transit.appendChild(element("h3", null, "Transit gateways"));
            snapshot.transitGateways.forEach(function (gateway) {
                var tables = (snapshot.transitRouteTables || []).filter(function (t) {
                    return t.transitGatewayId === gateway.id;
                });
                var group = element("div", "topology-transit-group");
                group.appendChild(resourceButton("Transit gateway", gateway, gateway.state));
                (snapshot.transitAttachments || []).filter(function (a) {
                    return a.transitGatewayId === gateway.id;
                }).forEach(function (a) {
                    group.appendChild(resourceButton("Attached " + (a.resourceType || "resource"),
                        a, a.resourceId + " · " + a.state));
                });
                tables.forEach(function (table) {
                    group.appendChild(resourceButton("Transit gateway route table", table,
                        table.routes ? table.routes.length + " routes" : "Routes unavailable"));
                });
                transit.appendChild(group);
            });
            diagram.appendChild(transit);
        }
        if (!snapshot.vpcs) {
            diagram.appendChild(element("p", "topology-muted", "VPC discovery is unavailable; see the warnings above."));
        } else if (!snapshot.vpcs.length) {
            diagram.appendChild(element("p", "topology-muted", "No VPCs were reported in this Region."));
        } else {
            snapshot.vpcs.forEach(function (vpc) { diagram.appendChild(renderVpc(vpc)); });
        }
    }

    async function loadTopology(force) {
        if (!accountId) { return; }
        var current = ++sequence;
        var selectedAccount = accountId;
        var params = new URLSearchParams({accountId: accountId});
        if (region.value) { params.set("region", region.value); }
        if (force) { params.set("refresh", "true"); }
        refresh.disabled = true;
        message.textContent = "Discovering AWS network configuration…";
        try {
            var response = await fetch("/api/v1/architecture/topology?" + params.toString());
            if (!response.ok) { throw new Error("Topology discovery failed (HTTP " + response.status + ")."); }
            var result = await response.json();
            if (current !== sequence || selectedAccount !== accountId) { return; }
            snapshot = result;
            region.replaceChildren();
            (result.regions || []).forEach(function (name) {
                var option = element("option", null, name);
                option.value = name;
                region.appendChild(option);
            });
            region.value = result.region || "";
            region.disabled = !result.region;
            refresh.disabled = false;
            var warnings = result.warnings || [];
            message.textContent = warnings.length
                ? "Partial discovery: " + warnings.join(" ")
                : "Configuration discovered. Select a resource to inspect its details.";
            message.classList.toggle("error", warnings.length > 0);
            document.getElementById("topology-updated").textContent =
                result.capturedAt ? "Checked " + new Date(result.capturedAt).toLocaleString() : "";
            renderTopology();
            if (activeView === "services") { renderServices(); }
        } catch (error) {
            if (current !== sequence) { return; }
            snapshot = null;
            diagram.replaceChildren();
            flowDiagram.replaceChildren();
            details.replaceChildren();
            message.textContent = error.message;
            message.classList.add("error");
            refresh.disabled = false;
        }
    }

    function renderServices() {
        serviceList.replaceChildren();
        if (!inventory) { return; }
        var resources = (inventory.resources || []).filter(function (item) {
            return item.owningAccountId === inventory.providerAccountId
                && (!region.value || item.region === region.value || item.region === "global");
        });
        serviceMessage.textContent = resources.length + (region.value
            ? " resources in this Region or global scope, from " : " account-owned resources, from ")
            + (inventory.resources || []).length + " returned by Resource Explorer."
            + (inventory.truncated ? " Results are truncated." : "")
            + (inventory.countComplete === false ? " AWS reported an incomplete count." : "");
        if (!resources.length) {
            serviceList.appendChild(element("p", "topology-muted", "No indexed resources reported for this Region."));
            return;
        }
        var groups = {};
        resources.forEach(function (resource) {
            var name = resource.service || "Unknown service";
            if (!groups[name]) { groups[name] = []; }
            groups[name].push(resource);
        });
        Object.keys(groups).sort().forEach(function (name) {
            var group = element("section", "service-group");
            group.appendChild(element("h3", null, name + " · " + groups[name].length));
            groups[name].forEach(function (item) {
                var card = element("div", "service-item");
                card.appendChild(element("strong", null, item.resourceType || "Resource"));
                card.appendChild(element("span", null, item.arn || "ARN not reported"));
                group.appendChild(card);
            });
            serviceList.appendChild(group);
        });
    }

    async function loadServices(force) {
        if (!accountId) { return; }
        var current = ++inventorySequence;
        serviceMessage.textContent = "Loading Resource Explorer inventory…";
        try {
            var url = "/api/v1/accounts/" + encodeURIComponent(accountId) + "/resources?query=*"
                + (force ? "&refresh=true" : "");
            var response = await fetch(url);
            var body = await response.json();
            if (!response.ok) { throw new Error(body.message || "Inventory request failed (HTTP " + response.status + ")."); }
            if (current !== inventorySequence) { return; }
            inventory = body;
            renderServices();
        } catch (error) {
            if (current !== inventorySequence) { return; }
            inventory = null;
            serviceList.replaceChildren();
            serviceMessage.textContent = error.message;
        }
    }

    document.querySelectorAll("[data-architecture-view]").forEach(function (button) {
        button.addEventListener("click", function () {
            activeView = button.dataset.architectureView;
            document.querySelectorAll("[data-architecture-view]").forEach(function (tab) {
                var active = tab === button;
                tab.classList.toggle("active", active);
                tab.setAttribute("aria-pressed", String(active));
            });
            document.getElementById("topology-view").hidden = activeView !== "topology";
            document.getElementById("services-view").hidden = activeView !== "services";
            document.getElementById("endpoints-view").hidden = activeView !== "endpoints";
            document.getElementById("endpoint-details-panel").hidden = activeView !== "endpoints";
            document.getElementById("endpoint-warning").hidden = activeView !== "endpoints";
            document.getElementById("endpoint-footer").hidden = activeView !== "endpoints";
            document.getElementById("network-updated").hidden = activeView !== "endpoints";
            if (activeView === "services" && !inventory) { loadServices(false); }
        });
    });
    document.querySelectorAll("[data-topology-mode]").forEach(function (button) {
        button.addEventListener("click", function () {
            var flowMode = button.dataset.topologyMode === "flow";
            document.querySelectorAll("[data-topology-mode]").forEach(function (tab) {
                var active = tab === button;
                tab.classList.toggle("active", active);
                tab.setAttribute("aria-pressed", String(active));
            });
            flowDiagram.hidden = !flowMode;
            diagram.hidden = flowMode;
        });
    });
    region.addEventListener("change", function () {
        snapshot = null;
        diagram.replaceChildren();
        flowDiagram.replaceChildren();
        details.replaceChildren();
        detailsIntro.textContent = "Select or focus a resource to inspect its configuration.";
        document.getElementById("topology-updated").textContent = "";
        loadTopology(false);
        renderServices();
    });
    refresh.addEventListener("click", function () {
        loadTopology(true);
        if (activeView === "services") { loadServices(true); }
    });
    function selectAccount(id, error) {
        accountId = id;
        sequence++;
        inventorySequence++;
        snapshot = null;
        inventory = null;
        region.replaceChildren();
        region.disabled = true;
        refresh.disabled = true;
        document.getElementById("topology-updated").textContent = "";
        diagram.replaceChildren();
        flowDiagram.replaceChildren();
        details.replaceChildren();
        detailsIntro.textContent = "Select or focus a resource to inspect its configuration.";
        serviceList.replaceChildren();
        if (accountId) {
            loadTopology(false);
            if (activeView === "services") { loadServices(false); }
        } else {
            message.textContent = error || "Register an AWS account to discover its network topology.";
            message.classList.toggle("error", Boolean(error));
            serviceMessage.textContent = error || "Register an AWS account to load its service inventory.";
        }
    }
    window.addEventListener("cloudmonitor:architecture-account", function (event) {
        selectAccount(event.detail.accountId, event.detail.error);
    });
    if (document.getElementById("architecture-account").value) {
        selectAccount(document.getElementById("architecture-account").value);
    }
    window.setInterval(function () {
        if (accountId) {
            loadTopology(false);
            if (activeView === "services") { loadServices(false); }
        }
    }, 60000);
}());
