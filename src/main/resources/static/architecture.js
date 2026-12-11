(function () {
    "use strict";

    var networkApi = "/api/v1/architecture/network";
    var accountsApi = "/api/v1/accounts";
    var refreshIntervalMs = 15000;
    var accounts = [];
    var snapshot = null;
    var selectedKey = null;
    var isLoading = false;
    var reloadPending = false;
    var pendingDnsRefresh = false;
    var elements = {
        status: document.getElementById("architecture-status"),
        message: document.getElementById("endpoint-message"),
        accountSelect: document.getElementById("architecture-account"),
        refreshButton: document.getElementById("refresh-network"),
        filter: document.getElementById("endpoint-filter"),
        count: document.getElementById("endpoint-count"),
        diagram: document.getElementById("network-diagram"),
        list: document.getElementById("endpoint-list"),
        matrix: document.getElementById("network-matrix-body"),
        detailsIntro: document.getElementById("endpoint-details-intro"),
        details: document.getElementById("endpoint-details"),
        updated: document.getElementById("network-updated")
    };

    function createElement(tagName, className, text) {
        var element = document.createElement(tagName);
        if (className) {
            element.className = className;
        }
        if (text !== undefined && text !== null) {
            element.textContent = text;
        }
        return element;
    }

    function endpointKey(endpoint) {
        return [endpoint.service, endpoint.scheme, endpoint.host, endpoint.port].join("|");
    }

    function displayTime(value) {
        if (!value) {
            return "Not yet observed";
        }
        var date = new Date(value);
        return isNaN(date.getTime()) ? "Unknown time" : date.toLocaleString();
    }

    function filteredEndpoints() {
        var filter = elements.filter.value.trim().toLowerCase();
        if (!snapshot || !snapshot.endpoints) {
            return [];
        }
        return snapshot.endpoints.filter(function (endpoint) {
            if (!filter) {
                return true;
            }
            return [endpoint.service, endpoint.host, (endpoint.operations || []).join(" ")]
                .join(" ").toLowerCase().indexOf(filter) !== -1;
        });
    }

    function setMessage(message, isError) {
        elements.message.textContent = message;
        elements.message.classList.toggle("message-error", Boolean(isError));
    }

    function setStatus(message, unavailable) {
        elements.status.lastElementChild.textContent = message;
        elements.status.classList.toggle("status-unavailable", Boolean(unavailable));
    }

    function svgElement(name, attributes, text) {
        var node = document.createElementNS("http://www.w3.org/2000/svg", name);
        Object.keys(attributes || {}).forEach(function (key) {
            node.setAttribute(key, attributes[key]);
        });
        if (text !== undefined) {
            node.textContent = text;
        }
        return node;
    }

    function truncate(value, maxLength) {
        value = String(value || "");
        return value.length > maxLength ? value.slice(0, maxLength - 1) + "…" : value;
    }

    function drawDiagram(endpoints) {
        var svg = elements.diagram;
        while (svg.firstChild) {
            svg.removeChild(svg.firstChild);
        }

        var rowHeight = 94;
        var rowCount = Math.max(1, endpoints.length);
        var height = Math.max(390, 105 + rowCount * rowHeight);
        svg.setAttribute("viewBox", "0 0 1000 " + height);
        svg.appendChild(svgElement("title", {}, "Live map of observed application network endpoints"));
        if (!snapshot) {
            svg.setAttribute("viewBox", "0 0 1000 390");
            var prompt = svgElement("g", { "class": "flow-node pending-node" });
            prompt.appendChild(svgElement("rect", { x: "300", y: "145", width: "400", height: "90", rx: "14" }));
            prompt.appendChild(svgElement("text", { x: "500", y: "183", "text-anchor": "middle", "class": "node-title" },
                "Select a registered account"));
            prompt.appendChild(svgElement("text", { x: "500", y: "207", "text-anchor": "middle", "class": "node-subtitle" },
                "Account network observations are kept separate"));
            svg.appendChild(prompt);
            return;
        }

        var defs = svgElement("defs");
        var marker = svgElement("marker", {
            id: "flow-arrow",
            markerWidth: "10",
            markerHeight: "8",
            refX: "9",
            refY: "4",
            orient: "auto",
            markerUnits: "strokeWidth"
        });
        marker.appendChild(svgElement("path", { d: "M0,0 L10,4 L0,8 z", "class": "flow-arrowhead" }));
        defs.appendChild(marker);
        svg.appendChild(defs);

        var middleY = Math.round(height / 2);
        var browserY = middleY - 170;
        svg.appendChild(svgElement("path", {
            d: "M 175 " + (browserY + 45) + " C 205 " + (browserY + 45) + ", 210 " + (middleY - 40) + ", 245 " + (middleY - 40),
            "class": "browser-flow"
        }));
        svg.appendChild(svgElement("text", {
            x: "184",
            y: String(browserY + 35),
            "class": "flow-label"
        }, "Browser over local HTTP"));

        var browserGroup = svgElement("g", { "class": "flow-node browser-node" });
        browserGroup.appendChild(svgElement("rect", { x: "30", y: String(browserY), width: "145", height: "90", rx: "14" }));
        browserGroup.appendChild(svgElement("text", { x: "102", y: String(browserY + 36), "text-anchor": "middle", "class": "node-title" }, "Operator browser"));
        browserGroup.appendChild(svgElement("text", { x: "102", y: String(browserY + 58), "text-anchor": "middle", "class": "node-subtitle" }, "Local UI"));
        svg.appendChild(browserGroup);

        var appGroup = svgElement("g", { "class": "flow-node app-node" });
        appGroup.appendChild(svgElement("rect", { x: "245", y: String(middleY - 66), width: "265", height: "132", rx: "15" }));
        appGroup.appendChild(svgElement("text", { x: "377", y: String(middleY - 20), "text-anchor": "middle", "class": "node-title" }, "Cloud Monitor"));
        appGroup.appendChild(svgElement("text", { x: "377", y: String(middleY + 5), "text-anchor": "middle", "class": "node-subtitle" }, "Spring Boot app"));
        appGroup.appendChild(svgElement("text", { x: "377", y: String(middleY + 31), "text-anchor": "middle", "class": "node-meta" },
            (snapshot.bindAddress || "unknown") + ":" + snapshot.listenPort + " · " + snapshot.listenerScope));
        svg.appendChild(appGroup);

        if (!endpoints.length) {
            var pendingY = middleY - 37;
            svg.appendChild(svgElement("path", {
                d: "M 510 " + middleY + " C 570 " + middleY + ", 570 " + middleY + ", 645 " + middleY,
                "class": "observed-flow pending-flow",
                "marker-end": "url(#flow-arrow)"
            }));
            var pending = svgElement("g", { "class": "flow-node pending-node" });
            pending.appendChild(svgElement("rect", { x: "650", y: String(pendingY), width: "300", height: "74", rx: "14" }));
            pending.appendChild(svgElement("text", { x: "800", y: String(pendingY + 31), "text-anchor": "middle", "class": "node-title" }, "No AWS calls observed yet"));
            pending.appendChild(svgElement("text", { x: "800", y: String(pendingY + 52), "text-anchor": "middle", "class": "node-subtitle" }, "Use a feature that calls AWS"));
            svg.appendChild(pending);
            return;
        }

        endpoints.forEach(function (endpoint, index) {
            var y = 55 + index * rowHeight;
            var centerY = y + 37;
            var key = endpointKey(endpoint);
            var path = svgElement("path", {
                d: "M 510 " + middleY + " C 575 " + middleY + ", 585 " + centerY + ", 650 " + centerY,
                "class": "observed-flow" + (key === selectedKey ? " selected-flow" : ""),
                "data-endpoint-key": key,
                "marker-end": "url(#flow-arrow)"
            });
            svg.appendChild(path);
            svg.appendChild(svgElement("text", {
                x: "575",
                y: String(Math.round((middleY + centerY) / 2) - 6),
                "class": "flow-label"
            }, endpoint.scheme.toUpperCase() + " TCP/" + endpoint.port));

            var group = svgElement("g", {
                "class": "flow-node endpoint-node" + (key === selectedKey ? " selected-node" : ""),
                tabindex: "0",
                role: "button",
                "data-endpoint-key": key,
                "aria-label": endpoint.service + " endpoint " + endpoint.host + " port " + endpoint.port
            });
            group.appendChild(svgElement("rect", { x: "650", y: String(y), width: "300", height: "74", rx: "13" }));
            group.appendChild(svgElement("text", { x: "670", y: String(y + 27), "class": "node-title" },
                truncate(endpoint.service + " · " + endpoint.host, 39)));
            group.appendChild(svgElement("text", { x: "670", y: String(y + 51), "class": "node-subtitle" },
                endpoint.lastOutcome + " · " + endpoint.attemptCount + " transmission attempt"
                    + (endpoint.attemptCount === 1 ? "" : "s")));
            group.addEventListener("click", function () { selectEndpoint(endpoint); });
            group.addEventListener("focus", function () { selectEndpoint(endpoint); });
            group.addEventListener("mouseenter", function () { selectEndpoint(endpoint); });
            group.addEventListener("keydown", function (event) {
                if (event.key === "Enter" || event.key === " ") {
                    event.preventDefault();
                    selectEndpoint(endpoint);
                }
            });
            svg.appendChild(group);
        });
    }

    function selectEndpoint(endpoint) {
        selectedKey = endpointKey(endpoint);
        renderDetails(endpoint);
        Array.prototype.forEach.call(elements.diagram.querySelectorAll(".endpoint-node"), function (node) {
            node.classList.toggle("selected-node", node.getAttribute("data-endpoint-key") === selectedKey);
        });
        Array.prototype.forEach.call(elements.diagram.querySelectorAll(".observed-flow"), function (path) {
            path.classList.toggle("selected-flow", path.getAttribute("data-endpoint-key") === selectedKey);
        });
        Array.prototype.forEach.call(elements.list.querySelectorAll(".endpoint-card"), function (card) {
            card.classList.toggle("selected", card.getAttribute("data-endpoint-key") === selectedKey);
        });
    }

    function detailRow(label, value, className) {
        var wrapper = createElement("div");
        wrapper.appendChild(createElement("dt", null, label));
        wrapper.appendChild(createElement("dd", className || null, value));
        return wrapper;
    }

    function renderDetails(endpoint) {
        if (!endpoint) {
            elements.detailsIntro.textContent = "Select or focus an endpoint in the diagram or list.";
            elements.details.replaceChildren(
                detailRow("Service", "Select an observed endpoint"),
                detailRow("Scheme and port", "Not available"),
                detailRow("Operations seen", "Not available"),
                detailRow("Last outcome", "Not available"),
                detailRow("Observed DNS addresses", "Not available"),
                detailRow("Last observed", "Not available")
            );
            return;
        }

        var addresses = endpoint.resolvedIps && endpoint.resolvedIps.length
            ? endpoint.resolvedIps.join(", ")
            : endpoint.dnsStatus === "NOT_RESOLVED" ? "Not resolved yet" : "No addresses available";
        elements.detailsIntro.textContent = endpoint.host;
        elements.details.replaceChildren(
            detailRow("Service", endpoint.service),
            detailRow("Scheme and port", endpoint.scheme.toUpperCase() + " / TCP " + endpoint.port),
            detailRow("Operations seen", (endpoint.operations || []).join(", ") || "No operation names"),
            detailRow("Last outcome", endpoint.lastOutcome
                + (endpoint.lastHttpStatus ? " (HTTP " + endpoint.lastHttpStatus + ")" : "")
                + (endpoint.transportErrorType ? " (" + endpoint.transportErrorType + ")" : ""),
                "outcome-" + String(endpoint.lastOutcome).toLowerCase().replace(/[^a-z0-9-]/g, "")),
            detailRow("Observed DNS addresses", addresses + " · " + endpoint.dnsStatus
                + (endpoint.dnsError ? " · " + endpoint.dnsError : "")),
            detailRow("Last observed", displayTime(endpoint.lastObservedAt))
        );
    }

    function renderEndpointCard(endpoint) {
        var card = createElement("button", "endpoint-card");
        card.type = "button";
        card.setAttribute("data-endpoint-key", endpointKey(endpoint));
        card.classList.toggle("selected", endpointKey(endpoint) === selectedKey);
        card.setAttribute("aria-label", "Show " + endpoint.service + " endpoint " + endpoint.host);

        var heading = createElement("span", "endpoint-card-heading");
        heading.appendChild(createElement("strong", null, endpoint.service));
        heading.appendChild(createElement("span", "endpoint-outcome outcome-" +
            String(endpoint.lastOutcome).toLowerCase().replace(/[^a-z0-9-]/g, ""), endpoint.lastOutcome));
        card.appendChild(heading);
        card.appendChild(createElement("span", "endpoint-host", endpoint.host));
        card.appendChild(createElement("span", "endpoint-card-meta",
            endpoint.scheme.toUpperCase() + " · TCP " + endpoint.port
                + " · " + endpoint.attemptCount + " transmission attempt"
                + (endpoint.attemptCount === 1 ? "" : "s")));
        var ips = endpoint.resolvedIps && endpoint.resolvedIps.length
            ? endpoint.resolvedIps.join(", ")
            : endpoint.dnsStatus === "NOT_RESOLVED" ? "DNS not resolved" : "No DNS addresses";
        card.appendChild(createElement("span", "endpoint-card-ips", ips));
        card.addEventListener("click", function () { selectEndpoint(endpoint); });
        card.addEventListener("focus", function () { selectEndpoint(endpoint); });
        card.addEventListener("mouseenter", function () { selectEndpoint(endpoint); });
        return card;
    }

    function renderMatrix(endpoints) {
        elements.matrix.replaceChildren();
        if (!endpoints.length) {
            var message = snapshot && snapshot.endpoints && snapshot.endpoints.length
                ? "No observed endpoints match this filter."
                : snapshot ? "No AWS endpoints observed yet." : "Select an account to see its observations.";
            var emptyRow = document.createElement("tr");
            var emptyCell = createElement("td", "empty-cell", message);
            emptyCell.colSpan = 6;
            emptyRow.appendChild(emptyCell);
            elements.matrix.appendChild(emptyRow);
            return;
        }

        endpoints.forEach(function (endpoint) {
            var row = document.createElement("tr");
            var serviceCell = document.createElement("td");
            var serviceButton = createElement("button", "matrix-select", endpoint.service);
            serviceButton.type = "button";
            serviceButton.addEventListener("click", function () { selectEndpoint(endpoint); });
            serviceCell.appendChild(serviceButton);
            row.appendChild(serviceCell);
            row.appendChild(createElement("td", "matrix-host", endpoint.host));
            row.appendChild(createElement("td", null, endpoint.scheme.toUpperCase()));
            row.appendChild(createElement("td", null, String(endpoint.port)));
            row.appendChild(createElement("td", null, endpoint.lastOutcome
                + (endpoint.lastHttpStatus ? " · HTTP " + endpoint.lastHttpStatus : "")));
            row.appendChild(createElement("td", "matrix-host",
                endpoint.resolvedIps && endpoint.resolvedIps.length
                    ? endpoint.resolvedIps.join(", ")
                    : endpoint.dnsStatus === "NOT_RESOLVED" ? "Not resolved" : "No addresses"));
            elements.matrix.appendChild(row);
        });
    }

    function render() {
        var endpoints = filteredEndpoints();
        elements.count.textContent = endpoints.length + " of "
            + ((snapshot && snapshot.endpoints) ? snapshot.endpoints.length : 0) + " observed endpoints";
        elements.list.replaceChildren();

        if (endpoints.length === 0) {
            var emptyMessage = !snapshot
                ? "Select a registered cloud account to view its network observations."
                : snapshot.endpoints && snapshot.endpoints.length
                ? "No observed endpoints match this filter."
                : "No AWS requests have been observed for this account yet. Use a feature such as Billing, Activity, Resources, or Alerts with this account.";
            elements.list.appendChild(createElement("p", "endpoint-empty", emptyMessage));
        } else {
            endpoints.forEach(function (endpoint) {
                elements.list.appendChild(renderEndpointCard(endpoint));
            });
        }
        renderMatrix(endpoints);
        drawDiagram(endpoints);
        var selected = endpoints.find(function (endpoint) { return endpointKey(endpoint) === selectedKey; });
        if (!selected && endpoints.length) {
            selected = endpoints[0];
            selectedKey = endpointKey(selected);
        }
        renderDetails(selected || null);
    }

    async function loadAccounts() {
        elements.accountSelect.disabled = true;
        elements.refreshButton.disabled = true;
        setStatus("Loading registered accounts");
        try {
            var response = await fetch(accountsApi, { headers: { Accept: "application/json" } });
            if (!response.ok) {
                throw new Error("Could not load cloud accounts (HTTP " + response.status + ").");
            }
            accounts = await response.json();
            elements.accountSelect.replaceChildren();
            if (!accounts.length) {
                var emptyOption = document.createElement("option");
                emptyOption.value = "";
                emptyOption.textContent = "No registered accounts";
                elements.accountSelect.appendChild(emptyOption);
                snapshot = null;
                selectedKey = null;
                window.dispatchEvent(new CustomEvent("cloudmonitor:architecture-account", {detail: {accountId: ""}}));
                render();
                setStatus("No registered accounts");
                setMessage("Register a cloud account on the Accounts page to view its network architecture.", false);
                document.getElementById("architecture-message").textContent =
                    "Register an AWS account on the Accounts page to explore its architecture.";
                elements.updated.textContent = "No account selected";
                return;
            }

            accounts.forEach(function (account) {
                var option = document.createElement("option");
                option.value = account.id;
                option.textContent = account.name + " (" + account.provider + " · "
                    + account.providerAccountId + ")";
                elements.accountSelect.appendChild(option);
            });
            elements.accountSelect.disabled = false;
            document.getElementById("architecture-message").textContent =
                "Choose an account, Region, and view to explore its discovered configuration.";
            window.dispatchEvent(new CustomEvent("cloudmonitor:architecture-account", {
                detail: {accountId: elements.accountSelect.value}
            }));
            await loadSnapshot(false);
        } catch (error) {
            elements.accountSelect.replaceChildren();
            var unavailableOption = document.createElement("option");
            unavailableOption.value = "";
            unavailableOption.textContent = "Accounts unavailable";
            elements.accountSelect.appendChild(unavailableOption);
            window.dispatchEvent(new CustomEvent("cloudmonitor:architecture-account", {
                detail: {accountId: "", error: error.message || "Could not load registered accounts."}
            }));
            setStatus("Accounts unavailable", true);
            setMessage(error.message || "Could not load registered accounts.", true);
            document.getElementById("architecture-message").textContent =
                error.message || "Could not load registered accounts.";
        }
    }

    async function loadSnapshot(refreshDns) {
        var accountId = elements.accountSelect.value;
        if (!accountId) {
            return;
        }
        if (isLoading) {
            reloadPending = true;
            pendingDnsRefresh = pendingDnsRefresh || refreshDns;
            return;
        }
        isLoading = true;
        elements.refreshButton.disabled = true;
        if (refreshDns) {
            setMessage("Refreshing DNS observations for " + elements.accountSelect.selectedOptions[0].text
                + "…", false);
        }
        try {
            var params = new URLSearchParams({ accountId: accountId });
            if (refreshDns) {
                params.set("refreshDns", "true");
            }
            var url = networkApi + "?" + params.toString();
            var response = await fetch(url, { headers: { Accept: "application/json" } });
            if (!response.ok) {
                if (response.status === 404) {
                    throw new Error("Account or Architecture API was not found. Refresh the account list and "
                        + "check that the app is up to date.");
                }
                throw new Error("Network snapshot request failed with HTTP " + response.status + ".");
            }
            var result = await response.json();
            if (elements.accountSelect.value !== accountId) {
                reloadPending = true;
                return;
            }
            snapshot = result;
            render();
            var endpointCount = snapshot.endpoints ? snapshot.endpoints.length : 0;
            var listenerWarning = snapshot.listenerScope !== "LOOPBACK_ONLY";
            setStatus(snapshot.accountName + (listenerWarning ? " · listener is not loopback" : ""), listenerWarning);
            var summary = endpointCount
                ? "Showing AWS SDK endpoints observed for " + snapshot.accountName
                    + ". Other registered accounts have separate endpoint histories."
                : "No AWS endpoint calls have been observed for " + snapshot.accountName
                    + " yet. This view will update as the app makes AWS calls for this account.";
            if (listenerWarning) {
                summary += " Warning: this app has no user authentication; do not expose a non-loopback listener.";
            }
            setMessage(summary, listenerWarning);
            elements.updated.textContent = "Snapshot updated " + displayTime(snapshot.capturedAt);
        } catch (error) {
            if (elements.accountSelect.value === accountId) {
                setStatus("Network snapshot unavailable", true);
                setMessage(error.message || "Could not load the network snapshot.", true);
            } else {
                reloadPending = true;
            }
        } finally {
            isLoading = false;
            elements.refreshButton.disabled = !elements.accountSelect.value;
            if (reloadPending) {
                var refreshDnsAgain = pendingDnsRefresh;
                reloadPending = false;
                pendingDnsRefresh = false;
                loadSnapshot(refreshDnsAgain);
            }
        }
    }

    elements.filter.addEventListener("input", render);
    elements.refreshButton.addEventListener("click", function () { loadSnapshot(true); });
    elements.accountSelect.addEventListener("change", function () {
        selectedKey = null;
        elements.filter.value = "";
        snapshot = null;
        render();
        window.dispatchEvent(new CustomEvent("cloudmonitor:architecture-account", {
            detail: {accountId: elements.accountSelect.value}
        }));
        setMessage("Loading network observations for the selected account…", false);
        loadSnapshot(false);
    });
    loadAccounts();
    window.setInterval(function () {
        if (!elements.accountSelect.value) {
            loadAccounts();
        } else {
            loadSnapshot(false);
        }
    }, refreshIntervalMs);
}());
