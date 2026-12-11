(function () {
    "use strict";

    var activityBody = document.getElementById("activity-body");
    var activityMessage = document.getElementById("activity-message");
    var activityStatus = document.getElementById("activity-status");
    var activityUpdated = document.getElementById("activity-updated");
    var activityCount = document.getElementById("activity-count");
    var advancedFilters = document.getElementById("activity-advanced-filters");
    var filterCount = document.getElementById("activity-filter-count");
    var refreshButton = document.getElementById("refresh-activity");
    var detailsPanel = document.getElementById("activity-details");
    var selectedView = "all";
    var currentEvents = [];

    window.cloudMonitorActivityQuery = function () {
        return "&view=" + encodeURIComponent(selectedView)
            + "&includeAppEvents=" + document.getElementById("activity-include-app").checked;
    };

    function formatDate(value) {
        return value
            ? new Intl.DateTimeFormat(undefined, {
                year: "numeric",
                month: "short",
                day: "2-digit",
                hour: "2-digit",
                minute: "2-digit",
                second: "2-digit"
            }).format(new Date(value))
            : "—";
    }

    function addCell(row, value, title) {
        var cell = document.createElement("td");
        cell.textContent = value || "—";
        if (title) {
            cell.title = title;
        }
        row.appendChild(cell);
        return cell;
    }

    function addOption(select, value, label) {
        var option = document.createElement("option");
        option.value = value;
        option.textContent = label;
        select.appendChild(option);
    }

    function updateOptions(select, values, placeholder, formatValue) {
        var currentValue = select.value;
        select.replaceChildren();
        addOption(select, "", placeholder);
        values.forEach(function (value) {
            addOption(select, value, formatValue ? formatValue(value) : value);
        });
        if (values.indexOf(currentValue) !== -1) {
            select.value = currentValue;
        }
    }

    function populateFilters(events) {
        var accounts = {};
        var regions = {};
        var results = {};
        var viewEvents = events.filter(function (item) {
            return selectedView === "all"
                || selectedView === "sign-ins" && item.category === "Sign-ins"
                || selectedView === "admin" && item.category !== "Sign-ins";
        });
        var categories = {};

        viewEvents.forEach(function (item) {
            accounts[item.accountId] = item.accountName + " · " + item.accountId;
            regions[item.region] = true;
            results[item.result || "UNKNOWN"] = true;
            if (item.category !== "Sign-ins") {
                categories[item.category] = true;
            }
        });

        var accountFilter = document.getElementById("activity-account-filter");
        var regionFilter = document.getElementById("activity-region-filter");
        var categoryFilter = document.getElementById("activity-category-filter");
        var resultFilter = document.getElementById("activity-result-filter");
        updateOptions(categoryFilter, Object.keys(categories).sort(), "All categories");
        updateOptions(accountFilter, Object.keys(accounts).sort(), "All accounts", function (id) {
            return accounts[id];
        });
        updateOptions(regionFilter, Object.keys(regions).sort(), "All Regions");

        setFilterVisibility("activity-category-field", categoryFilter, selectedView !== "sign-ins"
            && Object.keys(categories).length > 1);
        setFilterVisibility("activity-account-field", accountFilter, Object.keys(accounts).length > 1);
        setFilterVisibility("activity-region-field", regionFilter, Object.keys(regions).length > 1);
        setFilterVisibility("activity-result-field", resultFilter, Object.keys(results).length > 1);

        advancedFilters.hidden = document.querySelectorAll(
            ".activity-secondary-filters .activity-filter-field:not([hidden])").length === 0;
        if (advancedFilters.hidden) {
            advancedFilters.open = false;
        }
        updateFilterCount();
    }

    function setFilterVisibility(fieldId, select, visible) {
        var field = document.getElementById(fieldId);
        field.hidden = !visible;
        if (!visible) {
            select.value = "";
        }
    }

    function updateFilterCount() {
        var activeCount = [
            "activity-category-filter",
            "activity-account-filter",
            "activity-region-filter",
            "activity-result-filter"
        ].filter(function (id) {
            return document.getElementById(id).value !== "";
        }).length;

        filterCount.textContent = String(activeCount);
        filterCount.hidden = activeCount === 0;
    }

    function matchesFilters(item) {
        var search = document.getElementById("activity-search").value.trim().toLowerCase();
        var days = Number(document.getElementById("activity-time-filter").value);
        var cutoff = Date.now() - days * 24 * 60 * 60 * 1000;
        var category = document.getElementById("activity-category-filter").value;
        var account = document.getElementById("activity-account-filter").value;
        var region = document.getElementById("activity-region-filter").value;
        var result = document.getElementById("activity-result-filter").value;
        var isSignIn = item.category === "Sign-ins";

        if (selectedView === "sign-ins" && !isSignIn
                || selectedView === "admin" && isSignIn
                || category && item.category !== category
                || account && item.accountId !== account
                || region && item.region !== region
                || result && item.result !== result
                || new Date(item.eventTime).getTime() < cutoff) {
            return false;
        }
        if (!search) {
            return true;
        }

        var searchable = [
            item.username, item.identityArn, item.identityType, item.sourceIdentity,
            item.roleName, item.roleArn, item.eventName, item.activityType, item.eventSource,
            item.category, item.accountName, item.accountId, item.region, item.sourceIpAddress,
            item.origin, item.resourceName, item.resourceType, item.resourceArn
        ].join(" ").toLowerCase();
        return searchable.indexOf(search) !== -1;
    }

    function humanizeEventName(value) {
        return (value || "Activity")
            .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
            .replace(/([A-Z])([A-Z][a-z])/g, "$1 $2");
    }

    function renderEvents() {
        activityBody.replaceChildren();
        var events = currentEvents.filter(matchesFilters);
        updateFilterCount();
        activityCount.textContent = "Showing " + events.length + " of "
            + currentEvents.length + " loaded events";

        if (events.length === 0) {
            var emptyRow = document.createElement("tr");
            var emptyCell = document.createElement("td");
            emptyCell.colSpan = 8;
            emptyCell.className = "empty-cell";
            emptyCell.textContent = currentEvents.length
                ? "No events match these filters."
                : "No CloudTrail events found in the linked accounts and Regions.";
            emptyRow.appendChild(emptyCell);
            activityBody.appendChild(emptyRow);
            return;
        }

        events.forEach(function (item) {
            var row = document.createElement("tr");
            row.tabIndex = 0;
            row.setAttribute("aria-label", "View details for "
                + humanizeEventName(item.eventName) + " by " + (item.username || "unknown actor"));
            addCell(row, formatDate(item.eventTime));
            addCell(row, item.accountName + " · " + item.accountId);

            var actionCell = document.createElement("td");
            var category = document.createElement("span");
            category.className = "activity-category";
            category.textContent = item.category || "Activity";
            var action = document.createElement("span");
            action.className = "activity-action";
            action.textContent = humanizeEventName(item.eventName);
            actionCell.appendChild(category);
            actionCell.appendChild(action);
            row.appendChild(actionCell);

            addCell(row, item.username, item.identityArn);
            addCell(row, item.resourceName || item.resourceType || "—",
                item.resourceArn || item.resourceType);
            var resultCell = addCell(row, (item.result || "UNKNOWN").toLowerCase());
            resultCell.className = "event-result " + (item.result || "UNKNOWN").toLowerCase();
            addCell(row, item.region);
            addCell(row, item.sourceIpAddress);

            row.addEventListener("click", function () {
                showDetails(item);
            });
            row.addEventListener("keydown", function (event) {
                if (event.key === "Enter" || event.key === " ") {
                    event.preventDefault();
                    showDetails(item);
                }
            });
            activityBody.appendChild(row);
        });
    }

    function setDetail(id, value) {
        document.getElementById(id).textContent = value || "Not recorded by CloudTrail";
    }

    function formatJson(value) {
        if (!value) {
            return "Not recorded by CloudTrail";
        }
        try {
            return JSON.stringify(JSON.parse(value), null, 2);
        } catch (error) {
            return value;
        }
    }

    function showDetails(item) {
        document.getElementById("activity-details-title").textContent = humanizeEventName(item.eventName);
        setDetail("detail-actor", (item.username || "Unknown actor")
            + (item.identityType ? " · " + item.identityType : ""));
        setDetail("detail-identity", item.identityArn);
        setDetail("detail-role", item.roleName
            ? item.roleName + (item.roleArn ? " · " + item.roleArn : "")
            : null);
        setDetail("detail-source-identity", item.sourceIdentity);
        setDetail("detail-account-region", item.accountName + " · " + item.accountId
            + " · " + item.region);
        setDetail("detail-source-ip", item.sourceIpAddress);
        setDetail("detail-origin", (item.origin || "Unknown")
            + (item.userAgent ? " · " + item.userAgent : ""));
        setDetail("detail-event", (item.eventSource || "Unknown service")
            + " · " + (item.eventName || "Unknown event"));
        setDetail("detail-resource", [item.resourceName, item.resourceType, item.resourceArn]
            .filter(Boolean).join(" · "));
        setDetail("detail-event-id", item.eventId);

        var requestDetails = document.getElementById("detail-request");
        requestDetails.textContent = formatJson(item.requestParameters);
        var responseDetails = document.getElementById("detail-response");
        var response = formatJson(item.responseElements);
        if (item.errorCode || item.errorMessage) {
            response += "\n\nError: " + [item.errorCode, item.errorMessage].filter(Boolean).join(" · ");
        }
        responseDetails.textContent = response;
        detailsPanel.hidden = false;
        detailsPanel.scrollIntoView({behavior: "smooth", block: "nearest"});
    }

    function renderSnapshot(snapshot) {
        currentEvents = snapshot.events || [];
        populateFilters(currentEvents);
        renderEvents();

        var warningText = (snapshot.warnings || []).join(" ");
        if (warningText) {
            activityMessage.textContent = warningText;
            activityMessage.className = "page-message error";
        } else if (snapshot.refreshing) {
            activityMessage.textContent = "Checking linked AWS accounts for sign-ins and changes…";
            activityMessage.className = "page-message";
        } else if (snapshot.historyPending) {
            activityMessage.textContent = "Recent activity is available; older CloudTrail history is still loading.";
            activityMessage.className = "page-message";
        } else if (currentEvents.length === 0) {
            activityMessage.textContent = "No CloudTrail activity found yet. The feed updates automatically.";
            activityMessage.className = "page-message";
        } else {
            activityMessage.textContent = "Showing recent AWS sign-ins and administrative changes.";
            activityMessage.className = "page-message success";
        }

        activityStatus.textContent = snapshot.refreshing ? "Checking CloudTrail…" : "Activity timeline";
        activityUpdated.textContent = snapshot.lastUpdated
            ? "Last checked " + formatDate(snapshot.lastUpdated)
            : "Waiting for the first CloudTrail check";
    }

    document.querySelectorAll("[data-activity-view]").forEach(function (button) {
        button.addEventListener("click", function () {
            selectedView = button.dataset.activityView;
            document.querySelectorAll("[data-activity-view]").forEach(function (tab) {
                var active = tab === button;
                tab.classList.toggle("active", active);
                tab.setAttribute("aria-pressed", String(active));
            });
            currentEvents = [];
            renderEvents();
            activityMessage.textContent = "Loading selected activity view…";
            if (window.refreshCloudMonitorLoginActivity) {
                window.refreshCloudMonitorLoginActivity();
            }
        });
    });

    document.getElementById("activity-include-app").addEventListener("change", function () {
        if (window.refreshCloudMonitorLoginActivity) {
            window.refreshCloudMonitorLoginActivity();
        }
    });

    document.querySelectorAll(".activity-toolbar input:not(#activity-include-app), .activity-toolbar select").forEach(function (filter) {
        filter.addEventListener("input", renderEvents);
        filter.addEventListener("change", renderEvents);
    });

    document.getElementById("close-activity-details").addEventListener("click", function () {
        detailsPanel.hidden = true;
    });

    refreshButton.addEventListener("click", function () {
        refreshButton.disabled = true;
        if (window.refreshCloudMonitorLoginActivity) {
            window.refreshCloudMonitorLoginActivity().then(function () {
                refreshButton.disabled = false;
            });
        } else {
            refreshButton.disabled = false;
        }
    });

    window.addEventListener("cloudmonitor:login-activity", function (event) {
        renderSnapshot(event.detail);
    });
    window.addEventListener("cloudmonitor:login-activity-error", function (event) {
        activityMessage.textContent = event.detail.message;
        activityMessage.className = "page-message error";
        activityStatus.textContent = "Activity unavailable";
    });
}());
