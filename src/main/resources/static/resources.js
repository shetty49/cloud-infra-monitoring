(function () {
    "use strict";

    var accountSelect = document.getElementById("resource-account");
    var queryInput = document.getElementById("resource-query");
    var searchButton = document.getElementById("refresh-resources");
    var forceRefresh = document.getElementById("resource-force-refresh");
    var message = document.getElementById("resource-message");
    var searchRegion = document.getElementById("resource-search-region");
    var resultCount = document.getElementById("resource-count");
    var updatedAt = document.getElementById("resource-updated");
    var localSearch = document.getElementById("resource-local-search");
    var serviceFilter = document.getElementById("resource-service-filter");
    var regionFilter = document.getElementById("resource-region-filter");
    var typeFilter = document.getElementById("resource-type-filter");
    var filterCount = document.getElementById("resource-filter-count");
    var resourceBody = document.getElementById("resource-body");
    var inventory = null;
    var loading = false;
    var requestGeneration = 0;

    function setMessage(text, type) {
        message.textContent = text || "";
        message.className = "page-message" + (type ? " " + type : "");
    }

    function requestJson(url) {
        return fetch(url).then(function (response) {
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

    function addOption(select, value, label) {
        var option = document.createElement("option");
        option.value = value;
        option.textContent = label;
        select.appendChild(option);
    }

    function updateSelect(select, values, placeholder) {
        var selectedValue = select.value;
        select.replaceChildren();
        addOption(select, "", placeholder);
        values.forEach(function (value) {
            addOption(select, value, value);
        });
        if (values.indexOf(selectedValue) !== -1) {
            select.value = selectedValue;
        }
    }

    function resetInventory() {
        requestGeneration += 1;
        loading = false;
        inventory = null;
        localSearch.value = "";
        localSearch.disabled = true;
        serviceFilter.disabled = true;
        regionFilter.disabled = true;
        typeFilter.disabled = true;
        updateSelect(serviceFilter, [], "All services");
        updateSelect(regionFilter, [], "All Regions");
        updateSelect(typeFilter, [], "All resource types");
        resultCount.textContent = "No inventory loaded";
        updatedAt.textContent = "";
        searchRegion.textContent = "Resource Explorer";
        renderResources();
        updateSearchButton();
    }

    function updateSearchButton() {
        searchButton.disabled = !accountSelect.value || loading;
        searchButton.textContent = loading ? "Searching…" : "Search resources";
    }

    function matchesFilters(resource) {
        var search = localSearch.value.trim().toLocaleLowerCase();
        return (!serviceFilter.value || resource.service === serviceFilter.value)
            && (!regionFilter.value || resource.region === regionFilter.value)
            && (!typeFilter.value || resource.resourceType === typeFilter.value)
            && (!search || [
                resource.arn,
                resource.service,
                resource.resourceType,
                resource.region,
                resource.owningAccountId
            ].join(" ").toLocaleLowerCase().indexOf(search) >= 0);
    }

    function formatTimestamp(value) {
        if (!value) {
            return "Not reported";
        }
        var timestamp = new Date(value);
        if (isNaN(timestamp.getTime())) {
            return "Unknown";
        }
        return new Intl.DateTimeFormat(undefined, {
            year: "numeric",
            month: "short",
            day: "2-digit",
            hour: "2-digit",
            minute: "2-digit",
            timeZoneName: "short"
        }).format(timestamp);
    }

    function createCell(row, value, title) {
        var cell = document.createElement("td");
        cell.textContent = value || "—";
        if (title) {
            cell.title = title;
        }
        row.appendChild(cell);
        return cell;
    }

    function showEmptyRow(text) {
        resourceBody.replaceChildren();
        var row = document.createElement("tr");
        var cell = document.createElement("td");
        cell.colSpan = 4;
        cell.className = "empty-cell";
        cell.textContent = text;
        row.appendChild(cell);
        resourceBody.appendChild(row);
    }

    function renderResources() {
        if (!inventory) {
            showEmptyRow("Search Resource Explorer to load inventory.");
            filterCount.textContent = "Load resources to enable filters.";
            return;
        }
        var filtered = inventory.resources.filter(matchesFilters);
        filterCount.textContent = "Showing " + filtered.length + " of "
            + inventory.resources.length + " loaded resources";
        if (filtered.length === 0) {
            showEmptyRow(inventory.resources.length
                ? "No resources match these filters."
                : "No resources were returned for this query and view.");
            return;
        }

        resourceBody.replaceChildren();
        filtered.forEach(function (resource) {
            var row = document.createElement("tr");
            createCell(row, (resource.service || "Unknown service") + " / "
                + (resource.resourceType || "Unknown type"));
            createCell(row, resource.region || "Global / not specified");
            createCell(row, resource.arn || "ARN not returned", resource.arn);
            createCell(row, formatTimestamp(resource.lastReportedAt));
            resourceBody.appendChild(row);
        });
    }

    function enableLocalFilters(resources) {
        var services = {};
        var regions = {};
        var types = {};
        resources.forEach(function (resource) {
            if (resource.service) {
                services[resource.service] = true;
            }
            if (resource.region) {
                regions[resource.region] = true;
            }
            if (resource.resourceType) {
                types[resource.resourceType] = true;
            }
        });
        updateSelect(serviceFilter, Object.keys(services).sort(), "All services");
        updateSelect(regionFilter, Object.keys(regions).sort(), "All Regions");
        updateSelect(typeFilter, Object.keys(types).sort(), "All resource types");
        localSearch.disabled = false;
        serviceFilter.disabled = false;
        regionFilter.disabled = false;
        typeFilter.disabled = false;
    }

    function updateInventorySummary(data) {
        var returned = data.resources.length;
        var summary = data.totalResources === null || data.totalResources === undefined
            ? returned + " resources returned"
            : returned + " of " + data.totalResources + " matching resources";
        if (data.truncated) {
            summary += " · showing at most 1,000; narrow the query";
        }
        if (data.countComplete === false) {
            summary += " · AWS count may be incomplete";
        }
        if (data.cached) {
            summary += " · cached result";
        }
        resultCount.textContent = summary;
        searchRegion.textContent = "Search Region: " + data.searchRegion;
        var timestamp = data.retrievedAt ? new Date(data.retrievedAt) : null;
        updatedAt.textContent = timestamp && !isNaN(timestamp.getTime())
            ? "Retrieved " + new Intl.DateTimeFormat(undefined, {
                dateStyle: "medium",
                timeStyle: "short"
            }).format(timestamp)
            : "Retrieval time unavailable";
    }

    function loadAccounts() {
        requestJson("/api/v1/accounts")
            .then(function (accounts) {
                var awsAccounts = accounts.filter(function (account) {
                    return account.provider === "AWS";
                });
                accountSelect.replaceChildren();
                if (awsAccounts.length === 0) {
                    accountSelect.add(new Option("No AWS accounts registered", ""));
                    accountSelect.disabled = true;
                    setMessage("Register an AWS account first, then it will appear here.");
                    updateSearchButton();
                    return;
                }
                accountSelect.disabled = false;
                accountSelect.add(new Option("Select an AWS account", ""));
                awsAccounts.forEach(function (account) {
                    accountSelect.add(new Option(
                        account.name + " · " + account.providerAccountId, account.id));
                });
                setMessage("Select an AWS account and search its Resource Explorer view.");
                updateSearchButton();
            })
            .catch(function (error) {
                accountSelect.replaceChildren(new Option("Could not load accounts", ""));
                accountSelect.disabled = true;
                setMessage(error.message, "error");
            });
    }

    searchButton.addEventListener("click", function () {
        var accountId = accountSelect.value;
        if (!accountId) {
            return;
        }
        var query = queryInput.value.trim() || "*";
        loading = true;
        var generation = ++requestGeneration;
        updateSearchButton();
        setMessage("Searching the selected AWS account's Resource Explorer view…");
        var url = "/api/v1/accounts/" + encodeURIComponent(accountId) + "/resources?query="
            + encodeURIComponent(query) + "&refresh=" + forceRefresh.checked;
        requestJson(url)
            .then(function (data) {
                if (generation !== requestGeneration || accountSelect.value !== accountId) {
                    return;
                }
                inventory = data;
                enableLocalFilters(data.resources);
                updateInventorySummary(data);
                renderResources();
                setMessage("Inventory loaded. Results reflect the Resource Explorer index and view, not live resource health.",
                    "success");
            })
            .catch(function (error) {
                if (generation === requestGeneration && accountSelect.value === accountId) {
                    setMessage(error.message, "error");
                }
            })
            .then(function () {
                if (generation === requestGeneration) {
                    loading = false;
                    updateSearchButton();
                }
            });
    });

    queryInput.addEventListener("keydown", function (event) {
        if (event.key === "Enter" && !searchButton.disabled) {
            event.preventDefault();
            searchButton.click();
        }
    });

    accountSelect.addEventListener("change", function () {
        resetInventory();
        setMessage(accountSelect.value
            ? "Account selected. Search Resource Explorer to load its inventory."
            : "Select an AWS account and search its Resource Explorer view.");
    });

    [localSearch, serviceFilter, regionFilter, typeFilter].forEach(function (element) {
        element.addEventListener(element === localSearch ? "input" : "change", renderResources);
    });

    loadAccounts();
}());
