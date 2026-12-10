(function () {
    "use strict";

    var accountSelect = document.getElementById("rules-account");
    var form = document.getElementById("alert-rules-form");
    var message = document.getElementById("alerts-message");
    var status = document.getElementById("alerts-status");
    var warningList = document.getElementById("alerts-warnings");
    var alertList = document.getElementById("alert-list");
    var statusFilter = document.getElementById("alert-status-filter");
    var accounts = [];
    var rulesByAccount = {};
    var currentSnapshot = {alerts: [], openCount: 0, monitoringWarnings: []};
    var alertsApiAvailable = true;
    var refreshTimer;

    function requestJson(url, options) {
        return fetch(url, options).then(function (response) {
            return response.json().catch(function () {
                return {};
            }).then(function (body) {
                if (!response.ok) {
                    var error = new Error(body.message || body.error || "Request failed (" + response.status + ")");
                    error.status = response.status;
                    throw error;
                }
                return body;
            });
        });
    }

    function setMessage(text, type) {
        message.textContent = text;
        message.className = "page-message" + (type ? " " + type : "");
    }

    function setStatus(text, unavailable) {
        status.textContent = text;
        status.parentElement.classList.toggle("status-unavailable", Boolean(unavailable));
    }

    function setFormEnabled(enabled) {
        form.querySelectorAll("input").forEach(function (input) {
            input.disabled = !enabled;
        });
        form.querySelector("button[type='submit']").disabled = !enabled;
    }

    function setAlertsApiUnavailable() {
        alertsApiAvailable = false;
        setFormEnabled(false);
        setStatus("Restart required", true);
        setMessage("The running server doesn’t have the Alerts API yet. Restart Cloud Monitor to enable "
            + "alert rules and history; restarting clears temporary H2 data.", "warning");
        alertList.textContent = "";
        var unavailable = document.createElement("p");
        unavailable.className = "alert-empty";
        unavailable.textContent = "Alert history is unavailable until the app is restarted.";
        alertList.appendChild(unavailable);
        renderWarnings([]);
    }

    function selectedAccountId() {
        return accountSelect.value;
    }

    function populateAccounts(accountResults) {
        accounts = accountResults.filter(function (account) {
            return account.provider === "AWS";
        });
        accountSelect.textContent = "";
        accounts.forEach(function (account) {
            var option = document.createElement("option");
            option.value = account.id;
            option.textContent = account.name + " (" + account.providerAccountId + ")";
            accountSelect.appendChild(option);
        });
        if (!accounts.length) {
            var emptyOption = document.createElement("option");
            emptyOption.value = "";
            emptyOption.textContent = "No AWS accounts linked";
            accountSelect.appendChild(emptyOption);
            accountSelect.disabled = true;
            setFormEnabled(false);
            setMessage("Link an AWS account on the Accounts page to configure alerts.", "");
            return false;
        }
        accountSelect.disabled = false;
        accountSelect.value = accounts[0].id;
        return true;
    }

    function loadSelectedRules() {
        var rules = rulesByAccount[selectedAccountId()];
        if (!rules) {
            form.querySelectorAll("input").forEach(function (input) {
                if (input.type === "checkbox") {
                    input.checked = false;
                } else {
                    input.value = "";
                }
            });
            setFormEnabled(false);
            return;
        }
        setFormEnabled(alertsApiAvailable);
        document.getElementById("network-enabled").checked = rules.networkChangesEnabled;
        document.getElementById("deletions-enabled").checked = rules.resourceDeletionsEnabled;
        document.getElementById("identity-enabled").checked = rules.identityChangesEnabled;
        document.getElementById("cpu-enabled").checked = rules.cpuEnabled;
        document.getElementById("cpu-threshold").value = rules.cpuThresholdPercent;
        document.getElementById("monthly-budget").value = rules.monthlyBudgetAmount || "";
        updateCpuThresholdVisibility();
    }

    function updateCpuThresholdVisibility() {
        var cpuEnabled = document.getElementById("cpu-enabled").checked;
        var thresholdInput = document.getElementById("cpu-threshold");
        document.getElementById("cpu-threshold-setting").hidden = !cpuEnabled;
        thresholdInput.disabled = !cpuEnabled || !alertsApiAvailable;
    }

    function loadAccountsAndRules() {
        return requestJson("/api/v1/accounts").then(function (accountResults) {
            var hasAccounts = populateAccounts(accountResults);
            if (!hasAccounts) {
                return false;
            }
            return requestJson("/api/v1/alerts/rules").then(function (rules) {
                rulesByAccount = {};
                rules.forEach(function (accountRules) {
                    rulesByAccount[accountRules.accountId] = accountRules;
                });
                loadSelectedRules();
                return true;
            }).catch(function (error) {
                if (error.status === 404) {
                    setAlertsApiUnavailable();
                    return false;
                }
                throw error;
            });
        });
    }

    function formatDate(value) {
        if (!value) {
            return "Time unavailable";
        }
        return new Date(value).toLocaleString();
    }

    function appendMeta(container, value) {
        if (value) {
            var item = document.createElement("span");
            item.textContent = value;
            container.appendChild(item);
        }
    }

    function createAlertCard(alert) {
        var card = document.createElement("article");
        card.className = "alert-card severity-" + String(alert.severity || "high").toLowerCase();

        var heading = document.createElement("div");
        heading.className = "alert-card-heading";
        var title = document.createElement("h3");
        title.textContent = alert.title;
        var severity = document.createElement("span");
        severity.className = "alert-severity";
        severity.textContent = alert.severity;
        heading.appendChild(title);
        heading.appendChild(severity);
        card.appendChild(heading);

        var summary = document.createElement("p");
        summary.className = "alert-card-summary";
        summary.textContent = alert.summary;
        card.appendChild(summary);

        var meta = document.createElement("div");
        meta.className = "alert-card-meta";
        appendMeta(meta, alert.accountName);
        appendMeta(meta, alert.region);
        appendMeta(meta, alert.resourceName);
        appendMeta(meta, alert.sourceEventName);
        appendMeta(meta, formatDate(alert.occurredAt));
        var alertStatus = document.createElement("span");
        alertStatus.className = "alert-status";
        alertStatus.textContent = alert.status;
        meta.appendChild(alertStatus);
        card.appendChild(meta);

        if (alert.status === "OPEN" || alert.status === "ACKNOWLEDGED") {
            var actions = document.createElement("div");
            actions.className = "alert-card-actions";
            if (alert.status === "OPEN") {
                actions.appendChild(createActionButton("Acknowledge", "acknowledge", alert.id));
            }
            actions.appendChild(createActionButton("Dismiss", "dismiss", alert.id));
            card.appendChild(actions);
        }
        return card;
    }

    function createActionButton(label, action, alertId) {
        var button = document.createElement("button");
        button.type = "button";
        button.textContent = label;
        button.dataset.action = action;
        button.dataset.alertId = alertId;
        return button;
    }

    function renderWarnings(warnings) {
        warningList.textContent = "";
        warningList.hidden = !warnings || warnings.length === 0;
        (warnings || []).forEach(function (warning) {
            var item = document.createElement("li");
            item.textContent = warning;
            warningList.appendChild(item);
        });
    }

    function renderAlerts() {
        var alerts = currentSnapshot.alerts || [];
        if (statusFilter.value === "active") {
            alerts = alerts.filter(function (alert) {
                return alert.status === "OPEN" || alert.status === "ACKNOWLEDGED";
            });
        }
        alertList.textContent = "";
        document.getElementById("alert-count").textContent =
            currentSnapshot.openCount + " open · " + (currentSnapshot.alerts || []).length + " shown";
        if (!alerts.length) {
            var empty = document.createElement("p");
            empty.className = "alert-empty";
            empty.textContent = statusFilter.value === "active"
                ? "No active alerts. Important changes will appear here."
                : "No alerts have been recorded yet.";
            alertList.appendChild(empty);
            return;
        }
        alerts.forEach(function (alert) {
            alertList.appendChild(createAlertCard(alert));
        });
    }

    function refreshAlerts() {
        if (!alertsApiAvailable) {
            return Promise.resolve();
        }
        return requestJson("/api/v1/alerts?includeClosed=true")
            .then(function (snapshot) {
                currentSnapshot = snapshot;
                renderWarnings(snapshot.monitoringWarnings);
                renderAlerts();
                setStatus(snapshot.openCount + " open", false);
            })
            .catch(function (error) {
                if (error.status === 404) {
                    setAlertsApiUnavailable();
                    return;
                }
                setMessage("Could not load alerts: " + error.message, "error");
                alertList.textContent = "";
                var failed = document.createElement("p");
                failed.className = "alert-empty";
                failed.textContent = "Could not load alerts. The page will retry automatically.";
                alertList.appendChild(failed);
            });
    }

    form.addEventListener("submit", function (event) {
        event.preventDefault();
        var accountId = selectedAccountId();
        if (!alertsApiAvailable) {
            setAlertsApiUnavailable();
            return;
        }
        if (!accountId) {
            setMessage("Select an AWS account first.", "error");
            return;
        }
        var budgetValue = document.getElementById("monthly-budget").value.trim();
        var payload = {
            networkChangesEnabled: document.getElementById("network-enabled").checked,
            resourceDeletionsEnabled: document.getElementById("deletions-enabled").checked,
            identityChangesEnabled: document.getElementById("identity-enabled").checked,
            cpuEnabled: document.getElementById("cpu-enabled").checked,
            cpuThresholdPercent: Number(document.getElementById("cpu-threshold").value),
            monthlyBudgetAmount: budgetValue ? Number(budgetValue) : null
        };
        requestJson("/api/v1/alerts/rules/" + encodeURIComponent(accountId), {
            method: "PUT",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify(payload)
        }).then(function (rules) {
            rulesByAccount[accountId] = rules;
            loadSelectedRules();
            setMessage("Alert rules saved for " + rules.accountName + ".", "success");
            return refreshAlerts();
        }).catch(function (error) {
            setMessage("Could not save alert rules: " + error.message, "error");
        });
    });

    accountSelect.addEventListener("change", loadSelectedRules);
    document.getElementById("cpu-enabled").addEventListener("change", updateCpuThresholdVisibility);
    statusFilter.addEventListener("change", renderAlerts);
    alertList.addEventListener("click", function (event) {
        var button = event.target.closest("button[data-action]");
        if (!button) {
            return;
        }
        requestJson("/api/v1/alerts/" + encodeURIComponent(button.dataset.alertId)
                + "/" + button.dataset.action, {method: "POST"})
            .then(refreshAlerts)
            .catch(function (error) {
                setMessage("Could not update alert: " + error.message, "error");
            });
    });

    loadAccountsAndRules().then(function () {
        return refreshAlerts();
    }).then(function () {
        refreshTimer = window.setInterval(refreshAlerts, 30000);
        if (!alertsApiAvailable) {
            return;
        }
        if (!accounts.length) {
            setStatus("No AWS accounts", false);
        } else {
            setMessage("Alert rules are ready. Sign-ins remain in Activity and are not raised as alerts.", "");
        }
    }).catch(function (error) {
        setMessage("Could not load alert settings: " + error.message, "error");
        setStatus("Unavailable", true);
        accountSelect.textContent = "";
        var failedOption = document.createElement("option");
        failedOption.value = "";
        failedOption.textContent = "Could not load accounts";
        accountSelect.appendChild(failedOption);
        accountSelect.disabled = true;
        setFormEnabled(false);
    });

    window.addEventListener("beforeunload", function () {
        window.clearInterval(refreshTimer);
    });
}());
