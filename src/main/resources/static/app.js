(function () {
    "use strict";

    var accountSelect = document.getElementById("account-select");
    var generateButton = document.getElementById("generate-button");
    var pageMessage = document.getElementById("page-message");
    var historyBody = document.getElementById("history-body");
    var historyCount = document.getElementById("history-count");
    var currentCost = document.getElementById("current-cost");
    var forecastCost = document.getElementById("forecast-cost");
    var forecastNote = document.getElementById("forecast-note");
    var lastMonthCost = document.getElementById("last-month-cost");
    var lastMonthToDateCost = document.getElementById("last-month-to-date-cost");
    var reportUpdated = document.getElementById("report-updated");
    var detailStartDate = document.getElementById("detail-start-date");
    var detailEndDate = document.getElementById("detail-end-date");
    var loadCostDetailsButton = document.getElementById("load-cost-details");
    var loadFreeTierButton = document.getElementById("load-free-tier");
    var billingDetailRefresh = document.getElementById("billing-detail-refresh");
    var billingDetailMessage = document.getElementById("billing-detail-message");
    var costDetailMeta = document.getElementById("cost-detail-meta");
    var freeTierMeta = document.getElementById("free-tier-meta");
    var costDetailFilter = document.getElementById("cost-detail-filter");
    var freeTierFilter = document.getElementById("free-tier-filter");
    var costDetailBody = document.getElementById("cost-detail-body");
    var freeTierBody = document.getElementById("free-tier-body");
    var reports = [];
    var costDetails = null;
    var freeTierUsages = null;
    var costDetailsLoading = false;
    var freeTierLoading = false;
    var costDetailsRequestGeneration = 0;
    var freeTierRequestGeneration = 0;

    function utcDateInputValue(date) {
        return date.toISOString().slice(0, 10);
    }

    function setBillingDetailMessage(message, type) {
        billingDetailMessage.textContent = message || "";
        billingDetailMessage.className = "detail-message" + (type ? " " + type : "");
    }

    function updateDetailButtons() {
        loadCostDetailsButton.disabled = !accountSelect.value || costDetailsLoading;
        loadFreeTierButton.disabled = !accountSelect.value || freeTierLoading;
        loadCostDetailsButton.textContent = costDetailsLoading ? "Loading costs…" : "Load service costs";
        loadFreeTierButton.textContent = freeTierLoading ? "Loading usage…" : "Load Free Tier usage";
    }

    function formatUsage(value, unit) {
        if (value === null || value === undefined) {
            return "—";
        }
        var formatted = Number(value).toLocaleString(undefined, { maximumFractionDigits: 4 });
        return unit ? formatted + " " + unit : formatted;
    }

    function showEmptyRow(body, columnCount, message) {
        body.replaceChildren();
        var row = document.createElement("tr");
        var cell = document.createElement("td");
        cell.colSpan = columnCount;
        cell.className = "empty-cell";
        cell.textContent = message;
        row.appendChild(cell);
        body.appendChild(row);
    }

    function renderCostDetails() {
        if (!costDetails) {
            showEmptyRow(costDetailBody, 4, "Load service costs to see billing data.");
            return;
        }
        var filter = costDetailFilter.value.trim().toLocaleLowerCase();
        var items = costDetails.items.filter(function (item) {
            return (item.service + " " + item.usageType).toLocaleLowerCase().indexOf(filter) >= 0;
        });
        if (items.length === 0) {
            showEmptyRow(costDetailBody, 4, "No cost rows match this filter.");
            return;
        }
        costDetailBody.replaceChildren();
        items.forEach(function (item) {
            var row = document.createElement("tr");
            createCell(row, item.service || "Unspecified service");
            createCell(row, item.usageType || "Unspecified usage type");
            createCell(row, formatCurrency(item.amount, item.currency));
            createCell(row, item.chargeStatus.replace(/_/g, " ").toLowerCase());
            costDetailBody.appendChild(row);
        });
    }

    function renderFreeTierUsages() {
        if (!freeTierUsages) {
            showEmptyRow(freeTierBody, 5, "Load Free Tier usage to see reported offers.");
            return;
        }
        var filter = freeTierFilter.value.trim().toLocaleLowerCase();
        var usages = freeTierUsages.usages.filter(function (usage) {
            return [usage.service, usage.description, usage.usageType, usage.operation, usage.region]
                .join(" ").toLocaleLowerCase().indexOf(filter) >= 0;
        });
        if (usages.length === 0) {
            showEmptyRow(freeTierBody, 5, "No Free Tier offers match this filter.");
            return;
        }
        freeTierBody.replaceChildren();
        usages.forEach(function (usage) {
            var row = document.createElement("tr");
            var offer = (usage.description || usage.usageType || usage.operation || "Reported offer")
                + (usage.freeTierType ? " · " + usage.freeTierType : "");
            createCell(row, (usage.service || "Unknown service") + " — " + offer);
            createCell(row, usage.region || "Global / not specified");
            createCell(row, formatUsage(usage.actualUsageAmount, usage.unit));
            createCell(row, formatUsage(usage.forecastedUsageAmount, usage.unit));
            createCell(row, formatUsage(usage.limit, usage.unit));
            freeTierBody.appendChild(row);
        });
    }

    function clearBillingDetails() {
        costDetailsRequestGeneration += 1;
        freeTierRequestGeneration += 1;
        costDetailsLoading = false;
        freeTierLoading = false;
        costDetails = null;
        freeTierUsages = null;
        costDetailFilter.value = "";
        freeTierFilter.value = "";
        costDetailFilter.disabled = true;
        freeTierFilter.disabled = true;
        costDetailMeta.textContent = "No cost detail loaded.";
        freeTierMeta.textContent = "No Free Tier usage loaded.";
        renderCostDetails();
        renderFreeTierUsages();
        setBillingDetailMessage("Choose an account, date range, and which details to load.");
    }

    function detailRetrievedLabel(data) {
        var timestamp = data.retrievedAt ? new Date(data.retrievedAt) : null;
        var label = timestamp && !isNaN(timestamp.getTime())
            ? "Retrieved " + new Intl.DateTimeFormat(undefined, {
                dateStyle: "medium",
                timeStyle: "short"
            }).format(timestamp)
            : "Retrieved time unavailable";
        if (data.cached) {
            label += " · cached result";
        }
        return label;
    }

    function loadCostDetails() {
        var accountId = accountSelect.value;
        var start = detailStartDate.value;
        var end = detailEndDate.value;
        if (!accountId || !start || !end) {
            setBillingDetailMessage("Select an account and valid start/end dates first.", "error");
            return;
        }
        costDetailsLoading = true;
        var requestGeneration = ++costDetailsRequestGeneration;
        updateDetailButtons();
        setBillingDetailMessage("Requesting grouped costs from AWS Cost Explorer…");
        var url = "/api/v1/accounts/" + encodeURIComponent(accountId)
            + "/billing/cost-breakdown?start=" + encodeURIComponent(start)
            + "&end=" + encodeURIComponent(end)
            + "&refresh=" + billingDetailRefresh.checked;
        requestJson(url)
            .then(function (data) {
                if (requestGeneration !== costDetailsRequestGeneration || accountSelect.value !== accountId) {
                    return;
                }
                costDetails = data;
                costDetailFilter.disabled = false;
                costDetailMeta.textContent = (data.items.length
                    ? "Total " + formatCurrency(data.totalCost, data.currency)
                    : "No cost rows returned")
                    + " · " + data.items.length + " service/usage rows · "
                    + (data.estimated ? "includes estimated data" : "not marked estimated by AWS")
                    + " · " + detailRetrievedLabel(data);
                renderCostDetails();
                setBillingDetailMessage("Service cost detail loaded. Filters apply locally and make no AWS requests.",
                    "success");
            })
            .catch(function (error) {
                if (requestGeneration === costDetailsRequestGeneration && accountSelect.value === accountId) {
                    setBillingDetailMessage(error.message, "error");
                }
            })
            .then(function () {
                if (requestGeneration === costDetailsRequestGeneration) {
                    costDetailsLoading = false;
                    updateDetailButtons();
                }
            });
    }

    function loadFreeTierUsages() {
        var accountId = accountSelect.value;
        if (!accountId) {
            setBillingDetailMessage("Select an account first.", "error");
            return;
        }
        freeTierLoading = true;
        var requestGeneration = ++freeTierRequestGeneration;
        updateDetailButtons();
        setBillingDetailMessage("Requesting Free Tier usage from AWS…");
        var url = "/api/v1/accounts/" + encodeURIComponent(accountId)
            + "/billing/free-tier-usage?refresh=" + billingDetailRefresh.checked;
        requestJson(url)
            .then(function (data) {
                if (requestGeneration !== freeTierRequestGeneration || accountSelect.value !== accountId) {
                    return;
                }
                freeTierUsages = data;
                freeTierFilter.disabled = false;
                freeTierMeta.textContent = data.usages.length
                    ? data.usages.length + " reported offer usage entries · " + detailRetrievedLabel(data)
                    : "AWS returned no Free Tier usage entries · " + detailRetrievedLabel(data);
                renderFreeTierUsages();
                setBillingDetailMessage("Free Tier usage loaded separately from billed costs. Filters apply locally.",
                    "success");
            })
            .catch(function (error) {
                if (requestGeneration === freeTierRequestGeneration && accountSelect.value === accountId) {
                    setBillingDetailMessage(error.message, "error");
                }
            })
            .then(function () {
                if (requestGeneration === freeTierRequestGeneration) {
                    freeTierLoading = false;
                    updateDetailButtons();
                }
            });
    }

    function setMessage(message, type) {
        pageMessage.textContent = message || "";
        pageMessage.className = "page-message" + (type ? " " + type : "");
    }

    function setLoading(isLoading) {
        generateButton.disabled = isLoading || !accountSelect.value;
        generateButton.textContent = isLoading ? "Generating…" : "＋  Generate bill";
    }

    function formatCurrency(amount, currency) {
        if (amount === null || amount === undefined) {
            return "—";
        }
        try {
            return new Intl.NumberFormat(undefined, {
                style: "currency",
                currency: currency,
                maximumFractionDigits: 2
            }).format(Number(amount));
        } catch (error) {
            return currency + " " + amount;
        }
    }

    function formatDate(date) {
        if (!date) {
            return "—";
        }
        return new Intl.DateTimeFormat(undefined, {
            year: "numeric",
            month: "short",
            day: "2-digit",
            timeZone: "UTC"
        }).format(new Date(date + "T00:00:00Z"));
    }

    function displayReport(report) {
        if (!report) {
            currentCost.textContent = "—";
            forecastCost.textContent = "—";
            forecastNote.textContent = "Generate a report to see the estimate";
            lastMonthCost.textContent = "—";
            lastMonthToDateCost.textContent = "—";
            reportUpdated.textContent = "No report generated yet";
            return;
        }
        currentCost.textContent = formatCurrency(report.currentMonthCost, report.currency);
        lastMonthCost.textContent = formatCurrency(report.lastMonthCost, report.currency);
        lastMonthToDateCost.textContent = formatCurrency(report.lastMonthToDateCost, report.currency);
        if (report.forecastStatus === "AVAILABLE") {
            forecastCost.textContent = formatCurrency(report.forecastedMonthEndCost, report.currency);
            forecastNote.textContent = "AWS Cost Explorer forecast";
        } else {
            forecastCost.textContent = "Unavailable";
            forecastNote.textContent = report.forecastMessage || "Not enough data to forecast yet";
        }
        reportUpdated.textContent = "Snapshot generated " + formatDate(report.reportDate) + " (UTC)";
    }

    function createCell(row, value) {
        var cell = document.createElement("td");
        cell.textContent = value;
        row.appendChild(cell);
        return cell;
    }

    function renderHistory() {
        historyBody.replaceChildren();
        historyCount.textContent = reports.length + (reports.length === 1 ? " report" : " reports");
        if (reports.length === 0) {
            var emptyRow = document.createElement("tr");
            var emptyCell = document.createElement("td");
            emptyCell.colSpan = 5;
            emptyCell.className = "empty-cell";
            emptyCell.textContent = "No reports yet. Generate one to see it here.";
            emptyRow.appendChild(emptyCell);
            historyBody.appendChild(emptyRow);
            displayReport(null);
            return;
        }

        reports.forEach(function (report, index) {
            var row = document.createElement("tr");
            if (index === 0) {
                row.className = "selected";
            }
            row.tabIndex = 0;
            row.setAttribute("aria-label", "View report from " + report.reportDate);
            createCell(row, formatDate(report.reportDate));
            createCell(row, formatCurrency(report.currentMonthCost, report.currency));
            createCell(row, report.forecastStatus === "AVAILABLE"
                ? formatCurrency(report.forecastedMonthEndCost, report.currency)
                : "Unavailable");
            createCell(row, formatCurrency(report.lastMonthCost, report.currency));
            createCell(row, formatCurrency(report.lastMonthToDateCost, report.currency));

            function selectReport() {
                Array.prototype.forEach.call(historyBody.querySelectorAll("tr"), function (item) {
                    item.classList.remove("selected");
                });
                row.classList.add("selected");
                displayReport(report);
            }

            row.addEventListener("click", selectReport);
            row.addEventListener("keydown", function (event) {
                if (event.key === "Enter" || event.key === " ") {
                    event.preventDefault();
                    selectReport();
                }
            });
            historyBody.appendChild(row);
        });
        displayReport(reports[0]);
    }

    function requestJson(url, options) {
        return fetch(url, options).then(function (response) {
            return response.json().catch(function () {
                return {};
            }).then(function (body) {
                if (!response.ok) {
                    throw new Error(body.message || "Request failed (" + response.status + ")");
                }
                return body;
            });
        });
    }

    function loadHistory() {
        var accountId = accountSelect.value;
        if (!accountId) {
            reports = [];
            renderHistory();
            return Promise.resolve();
        }
        return requestJson("/api/v1/accounts/" + encodeURIComponent(accountId) + "/billing/reports?limit=30")
            .then(function (items) {
                reports = items;
                renderHistory();
            });
    }

    function loadAccounts() {
        return requestJson("/api/v1/accounts")
            .then(function (accounts) {
                accountSelect.replaceChildren();
                if (accounts.length === 0) {
                    accountSelect.add(new Option("No accounts registered", ""));
                    accountSelect.disabled = true;
                    setMessage("Register an AWS account first, then it will appear here.");
                    setLoading(false);
                    return;
                }
                accountSelect.disabled = false;
                accountSelect.add(new Option("Select a cloud account", ""));
                accounts.forEach(function (account) {
                    var label = account.name + " · " + account.provider + " · " + account.providerAccountId;
                    accountSelect.add(new Option(label, account.id));
                });
                setMessage("Select an account to view its saved reports.");
                setLoading(false);
            })
            .catch(function (error) {
                accountSelect.replaceChildren(new Option("Could not load accounts", ""));
                accountSelect.disabled = true;
                setMessage(error.message, "error");
            });
    }

    accountSelect.addEventListener("change", function () {
        setLoading(false);
        clearBillingDetails();
        updateDetailButtons();
        if (!accountSelect.value) {
            reports = [];
            renderHistory();
            setMessage("Select an account to view its saved reports.");
            return;
        }
        reports = [];
        renderHistory();
        setMessage("Loading report history…");
        loadHistory()
            .then(function () {
                setMessage(reports.length ? "Showing saved reports for this account." : "No report exists for this account yet.");
            })
            .catch(function (error) {
                setMessage(error.message, "error");
            });
    });

    generateButton.addEventListener("click", function () {
        var accountId = accountSelect.value;
        if (!accountId) {
            return;
        }
        setLoading(true);
        setMessage("Requesting cost data from AWS Cost Explorer…");
        requestJson("/api/v1/accounts/" + encodeURIComponent(accountId) + "/billing/reports", {
            method: "POST"
        })
            .then(function (report) {
                return loadHistory().then(function () {
                    displayReport(report);
                    setMessage(report.reusedExisting
                        ? "Today's first report was already saved; returned it without another AWS billing request."
                        : "Cost report generated and saved. This is a cost summary, not an invoice.",
                    "success");
                });
            })
            .catch(function (error) {
                setMessage(error.message, "error");
            })
            .then(function () {
                setLoading(false);
            });
    });

    loadCostDetailsButton.addEventListener("click", loadCostDetails);
    loadFreeTierButton.addEventListener("click", loadFreeTierUsages);
    costDetailFilter.addEventListener("input", renderCostDetails);
    freeTierFilter.addEventListener("input", renderFreeTierUsages);

    var today = new Date();
    detailEndDate.value = utcDateInputValue(today);
    detailStartDate.value = utcDateInputValue(new Date(Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), 1)));
    loadAccounts();
}());
