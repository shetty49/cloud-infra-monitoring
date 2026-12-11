(function () {
    "use strict";

    var badge = document.getElementById("alert-badge");
    var seenAlerts = Object.create(null);
    var initialized = false;
    var alertEndpointUnavailable = false;
    var toast;
    var toastTimer;
    var activityRequestSequence = 0;

    function pollActivity() {
        var sequence = ++activityRequestSequence;
        var query = window.cloudMonitorActivityQuery ? window.cloudMonitorActivityQuery() : "";
        return fetch("/api/v1/activity/events?limit=500" + query)
            .then(function (response) {
                if (!response.ok) {
                    throw new Error("Activity polling failed (" + response.status + ")");
                }
                return response.json();
            })
            .then(function (snapshot) {
                if (sequence === activityRequestSequence) {
                    window.dispatchEvent(new CustomEvent("cloudmonitor:login-activity", {detail: snapshot}));
                }
            })
            .catch(function (error) {
                if (sequence === activityRequestSequence) {
                    window.dispatchEvent(new CustomEvent("cloudmonitor:login-activity-error", {detail: error}));
                    console.error(error);
                }
            });
    }

    function showNotification(alerts) {
        if (!toast) {
            toast = document.createElement("a");
            toast.className = "alert-toast visible";
            toast.href = "/alerts.html";
            toast.setAttribute("role", "status");
            toast.setAttribute("aria-live", "polite");
            document.body.appendChild(toast);
        }
        toast.textContent = alerts.length === 1
            ? alerts[0].title + " · " + alerts[0].accountName + " · View alerts"
            : alerts.length + " new important alerts · View alerts";
        toast.classList.add("visible");
        window.clearTimeout(toastTimer);
        toastTimer = window.setTimeout(function () {
            toast.classList.remove("visible");
        }, 8000);
    }

    function poll() {
        if (alertEndpointUnavailable) {
            return;
        }
        return fetch("/api/v1/alerts")
            .then(function (response) {
                if (!response.ok) {
                    if (response.status === 404) {
                        alertEndpointUnavailable = true;
                        window.dispatchEvent(new CustomEvent("cloudmonitor:alerts-unavailable"));
                        return null;
                    }
                    throw new Error("Alert polling failed (" + response.status + ")");
                }
                return response.json();
            })
            .then(function (snapshot) {
                if (!snapshot) {
                    return;
                }
                if (badge) {
                    badge.hidden = snapshot.openCount === 0;
                    badge.textContent = snapshot.openCount > 99 ? "99+" : String(snapshot.openCount);
                }

                var newAlerts = [];
                (snapshot.alerts || []).forEach(function (alert) {
                    if (!seenAlerts[alert.id]) {
                        seenAlerts[alert.id] = true;
                        if (initialized && alert.status === "OPEN") {
                            newAlerts.push(alert);
                        }
                    }
                });
                if (newAlerts.length) {
                    showNotification(newAlerts);
                }
                initialized = true;
                window.dispatchEvent(new CustomEvent("cloudmonitor:alerts", {detail: snapshot}));
            })
            .catch(function (error) {
                window.dispatchEvent(new CustomEvent("cloudmonitor:alerts-error", {detail: error}));
                console.error(error);
            });
    }

    window.refreshCloudMonitorLoginActivity = pollActivity;
    pollActivity();
    window.setInterval(pollActivity, 15000);
    poll();
    window.setInterval(poll, 30000);
}());
