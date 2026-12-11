(function () {
    "use strict";

    var organizationForm = document.getElementById("organization-form");
    var organizationName = document.getElementById("organization-name");
    var organizationSelect = document.getElementById("organization-select");
    var accountForm = document.getElementById("account-form");
    var providerSelect = document.getElementById("provider-select");
    var providerIdLabel = document.getElementById("provider-id-label");
    var providerAccountIdInput = document.getElementById("provider-account-id");
    var roleArnInput = document.getElementById("account-role-arn");
    var message = document.getElementById("accounts-message");
    var verificationMessage = document.getElementById("verification-message");
    var awsLoginButton = document.getElementById("aws-login-button");
    var awsLoginMessage = document.getElementById("aws-login-message");
    var accountCount = document.getElementById("account-count");
    var accountListCount = document.getElementById("accounts-list-count");
    var accountsBody = document.getElementById("accounts-body");
    var createOrganizationButton = document.getElementById("create-organization-button");
    var verifyAccountButton = document.getElementById("verify-account-button");
    var addAccountButton = document.getElementById("add-account-button");
    var verifiedAccountId = null;
    var verifiedRoleArn = null;
    var isVerifyingAccount = false;
    var isLoggingIn = false;
    var isRegisteringAccount = false;

    function setMessage(text, type) {
        message.textContent = text || "";
        message.className = "page-message" + (type ? " " + type : "");
    }

    function updateAccountButtons() {
        var accountId = providerAccountIdInput.value.trim();
        var roleArn = roleArnInput.value.trim();
        var hasOrganization = Boolean(organizationSelect.value);
        providerSelect.disabled = isLoggingIn || isVerifyingAccount || isRegisteringAccount;
        providerAccountIdInput.disabled = isLoggingIn || isVerifyingAccount || isRegisteringAccount;
        roleArnInput.disabled = isLoggingIn || isVerifyingAccount || isRegisteringAccount;
        awsLoginButton.disabled = isLoggingIn || isVerifyingAccount || isRegisteringAccount
                || providerSelect.value !== "AWS";
        verifyAccountButton.disabled = isLoggingIn || isVerifyingAccount
                || providerSelect.value !== "AWS" || !/^[0-9]{12}$/.test(accountId);
        addAccountButton.disabled = isLoggingIn || isRegisteringAccount || isVerifyingAccount || !hasOrganization
                || providerSelect.value !== "AWS" || verifiedAccountId !== accountId
                || verifiedRoleArn !== roleArn;
    }

    function clearAccountVerification() {
        verifiedAccountId = null;
        verifiedRoleArn = null;
        verificationMessage.textContent = "";
        verificationMessage.className = "verification-message";
        updateAccountButtons();
    }

    function verifyAwsAccount() {
        var accountId = providerAccountIdInput.value.trim();
        var roleArn = roleArnInput.value.trim();
        if (!/^[0-9]{12}$/.test(accountId)) {
            verificationMessage.textContent = "Enter a valid 12-digit AWS account ID.";
            verificationMessage.className = "verification-message error";
            setMessage("AWS account IDs must contain exactly 12 digits.", "error");
            return Promise.resolve();
        }

        isVerifyingAccount = true;
        verificationMessage.textContent = "Checking the signed-in identity and target role…";
        verificationMessage.className = "verification-message";
        setMessage("Verifying this account with AWS STS. No billing data is requested.");
        updateAccountButtons();
        return requestJson("/api/v1/aws/connection-check", {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({
                providerAccountId: accountId,
                roleArn: roleArn || null
            })
        }).then(function (check) {
            verifiedAccountId = check.accountId;
            verifiedRoleArn = roleArn;
            verificationMessage.textContent = check.message + " for " + check.accountId
                    + (check.roleArn ? " via " + check.roleArn : "");
            verificationMessage.className = "verification-message success";
            setMessage(organizationSelect.value
                ? "AWS account verified. You can now register it."
                : "AWS account verified. Create or choose an organization to register it.", "success");
        }).catch(function (error) {
            verifiedAccountId = null;
            verifiedRoleArn = null;
            verificationMessage.textContent = error.message;
            verificationMessage.className = "verification-message error";
            setMessage(error.message, "error");
        }).then(function () {
            isVerifyingAccount = false;
            updateAccountButtons();
        });
    }

    function pollAwsLoginStatus() {
        return requestJson("/api/v1/aws/login/status").then(function (login) {
            if (login.status === "AUTHENTICATING") {
                awsLoginMessage.textContent = login.message;
                awsLoginMessage.className = "verification-message";
                return new Promise(function (resolve) {
                    window.setTimeout(resolve, 1500);
                }).then(pollAwsLoginStatus);
            }
            if (login.status !== "AUTHENTICATED") {
                throw new Error(login.message || "AWS sign-in did not complete.");
            }

            awsLoginMessage.textContent = login.message + " Signed in to account "
                    + login.accountId + " as " + login.callerArn + ".";
            awsLoginMessage.className = "verification-message success";
            isLoggingIn = false;
            awsLoginButton.textContent = "Sign in to AWS and verify";
            updateAccountButtons();
            if (!providerAccountIdInput.value.trim()) {
                providerAccountIdInput.value = login.accountId;
                updateAccountButtons();
            }
            if (!/^[0-9]{12}$/.test(providerAccountIdInput.value.trim())) {
                awsLoginMessage.textContent += " Enter a valid 12-digit account ID and choose Verify AWS access.";
                return Promise.resolve();
            }
            return verifyAwsAccount();
        });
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

    function addCell(row, value) {
        var cell = document.createElement("td");
        cell.textContent = value;
        row.appendChild(cell);
        return cell;
    }

    function renderOrganizations(organizations, selectedId) {
        organizationSelect.replaceChildren();
        if (organizations.length === 0) {
            organizationSelect.add(new Option("Create an organization first", ""));
            organizationSelect.disabled = true;
            updateAccountButtons();
            return;
        }

        organizationSelect.disabled = false;
        organizationSelect.add(new Option("Choose an organization", ""));
        organizations.forEach(function (organization) {
            organizationSelect.add(new Option(organization.name, organization.id));
        });
        if (selectedId) {
            organizationSelect.value = selectedId;
        }
        updateAccountButtons();
    }

    function renderAccounts(accounts, organizations) {
        var organizationNames = {};
        organizations.forEach(function (organization) {
            organizationNames[organization.id] = organization.name;
        });
        accountsBody.replaceChildren();
        accountCount.textContent = accounts.length + (accounts.length === 1 ? " account registered" : " accounts registered");
        accountListCount.textContent = accounts.length + (accounts.length === 1 ? " account" : " accounts");

        if (accounts.length === 0) {
            var emptyRow = document.createElement("tr");
            var emptyCell = document.createElement("td");
            emptyCell.colSpan = 6;
            emptyCell.className = "empty-cell";
            emptyCell.textContent = "No accounts registered yet. Create an organization, then register an account.";
            emptyRow.appendChild(emptyCell);
            accountsBody.appendChild(emptyRow);
            return;
        }

        accounts.forEach(function (account) {
            var row = document.createElement("tr");
            addCell(row, account.name);
            addCell(row, account.provider);
            addCell(row, account.providerAccountId);
            addCell(row, account.roleArn || "Configured default");
            addCell(row, organizationNames[account.organizationId] || "Organization unavailable");

            var connectionCell = document.createElement("td");
            var actions = document.createElement("div");
            actions.className = "account-row-actions";
            if (account.provider === "AWS") {
                var button = document.createElement("button");
                button.className = "table-action";
                button.type = "button";
                button.textContent = "Verify AWS";
                var result = document.createElement("span");
                result.className = "connection-result";
                button.addEventListener("click", function () {
                    button.disabled = true;
                    button.textContent = "Checking…";
                    result.textContent = "";
                    result.className = "connection-result";
                    requestJson("/api/v1/accounts/" + encodeURIComponent(account.id) + "/connection-test", {
                        method: "POST"
                    }).then(function (check) {
                        result.textContent = check.message;
                        result.className = "connection-result success";
                    }).catch(function (error) {
                        result.textContent = error.message;
                        result.className = "connection-result error";
                    }).then(function () {
                        button.disabled = false;
                        button.textContent = "Verify AWS";
                    });
                });
                actions.appendChild(button);
                connectionCell.appendChild(result);
            } else {
                connectionCell.appendChild(document.createTextNode("Verification unavailable"));
            }
            row.appendChild(connectionCell);
            var removeButton = document.createElement("button");
            removeButton.className = "table-action remove-account";
            removeButton.type = "button";
            removeButton.textContent = "Remove";
            removeButton.setAttribute("aria-label", "Remove " + account.name + " (" + account.providerAccountId + ")");
            removeButton.addEventListener("click", function () {
                if (!window.confirm("Remove " + account.name + " (" + account.providerAccountId
                        + ") and its saved monitoring data from this app? This cannot be undone. "
                        + "The cloud account and shared AWS sign-in are not changed.")) {
                    return;
                }
                removeButton.disabled = true;
                removeButton.textContent = "Removing…";
                requestJson("/api/v1/accounts/" + encodeURIComponent(account.id), {method: "DELETE"})
                    .then(function () {
                        return loadData(organizationSelect.value).then(function () {
                            setMessage("Account and its saved monitoring data removed.", "success");
                        }).catch(function (error) {
                            setMessage("Account removed, but the list could not be refreshed: " + error.message, "error");
                        });
                    }).catch(function (error) {
                        setMessage("Could not remove account: " + error.message, "error");
                        removeButton.disabled = false;
                        removeButton.textContent = "Remove";
                    });
            });
            actions.appendChild(removeButton);
            connectionCell.insertBefore(actions, connectionCell.firstChild);
            accountsBody.appendChild(row);
        });
    }

    function loadData(selectedOrganizationId) {
        return Promise.all([
            requestJson("/api/v1/organizations"),
            requestJson("/api/v1/accounts")
        ]).then(function (results) {
            renderOrganizations(results[0], selectedOrganizationId);
            renderAccounts(results[1], results[0]);
            return results;
        });
    }

    organizationSelect.addEventListener("change", function () {
        updateAccountButtons();
    });

    window.addEventListener("pageshow", updateAccountButtons);

    providerSelect.addEventListener("change", function () {
        providerIdLabel.textContent = providerSelect.value === "AWS"
            ? "AWS account ID"
            : "OCI account / tenancy ID";
        clearAccountVerification();
    });

    providerAccountIdInput.addEventListener("input", clearAccountVerification);
    roleArnInput.addEventListener("input", clearAccountVerification);

    verifyAccountButton.addEventListener("click", function () {
        verifyAwsAccount();
    });

    awsLoginButton.addEventListener("click", function () {
        clearAccountVerification();
        isLoggingIn = true;
        awsLoginButton.textContent = "Opening AWS sign-in…";
        awsLoginMessage.textContent = "The app is starting AWS sign-in. Complete authentication in the browser.";
        awsLoginMessage.className = "verification-message";
        updateAccountButtons();
        requestJson("/api/v1/aws/login/start", {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({})
        }).then(function () {
            return pollAwsLoginStatus();
        }).catch(function (error) {
            isLoggingIn = false;
            awsLoginButton.textContent = "Sign in to AWS and verify";
            awsLoginMessage.textContent = error.message;
            awsLoginMessage.className = "verification-message error";
            setMessage(error.message, "error");
            updateAccountButtons();
        });
    });

    organizationForm.addEventListener("submit", function (event) {
        event.preventDefault();
        var name = organizationName.value.trim();
        if (!name) {
            setMessage("Enter an organization name.", "error");
            return;
        }
        createOrganizationButton.disabled = true;
        createOrganizationButton.textContent = "Creating…";
        requestJson("/api/v1/organizations", {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({name: name})
        }).then(function (organization) {
            organizationName.value = "";
            return loadData(organization.id).then(function () {
                setMessage("Organization created. You can now register an account under it.", "success");
            });
        }).catch(function (error) {
            setMessage(error.message, "error");
        }).then(function () {
            createOrganizationButton.disabled = false;
            createOrganizationButton.textContent = "Create organization";
        });
    });

    accountForm.addEventListener("submit", function (event) {
        event.preventDefault();
        var form = new FormData(accountForm);
        var organizationId = organizationSelect.value;
        var providerAccountId = providerAccountIdInput.value.trim();
        var roleArn = roleArnInput.value.trim();
        if (!organizationId) {
            setMessage("Choose an organization before registering an account.", "error");
            return;
        }
        if (providerSelect.value !== "AWS" || verifiedAccountId !== providerAccountId
                || verifiedRoleArn !== roleArn) {
            setMessage("Verify AWS access for this account ID and role before registering it.", "error");
            return;
        }

        isRegisteringAccount = true;
        updateAccountButtons();
        addAccountButton.textContent = "Registering…";
        requestJson("/api/v1/organizations/" + encodeURIComponent(organizationId) + "/accounts", {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({
                provider: form.get("provider"),
                providerAccountId: form.get("providerAccountId").trim(),
                name: form.get("name").trim(),
                roleArn: roleArn || null
            })
        }).then(function () {
            accountForm.reset();
            verifiedAccountId = null;
            verifiedRoleArn = null;
            providerIdLabel.textContent = "AWS account ID";
            verificationMessage.textContent = "";
            verificationMessage.className = "verification-message";
            return loadData(organizationId).then(function () {
                setMessage("Cloud account registered and added to the account list.", "success");
            });
        }).catch(function (error) {
            setMessage(error.message, "error");
        }).then(function () {
            isRegisteringAccount = false;
            addAccountButton.textContent = "Register account";
            updateAccountButtons();
        });
    });

    requestJson("/api/v1/aws/login/available").then(function (result) {
        if (!result.available) {
            awsLoginButton.parentElement.hidden = true;
            document.getElementById("remote-credentials-note").hidden = false;
        }
    }).catch(function () {});

    loadData().then(function (results) {
        setMessage(results[0].length === 0
            ? "Create an organization first, then register accounts under it."
            : "Register accounts under an organization. All registered accounts are listed below.");
    }).catch(function (error) {
        setMessage(error.message, "error");
        accountCount.textContent = "Accounts unavailable";
        accountsBody.replaceChildren();
        var row = document.createElement("tr");
        var cell = document.createElement("td");
        cell.colSpan = 6;
        cell.className = "empty-cell";
        cell.textContent = "Could not load organizations or accounts.";
        row.appendChild(cell);
        accountsBody.appendChild(row);
    });
}());
