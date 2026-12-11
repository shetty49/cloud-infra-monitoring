package com.cloudmonitoring.alerts;

import com.cloudmonitoring.activity.LoginActivityEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class AlertService {

    private static final Set<String> HIGH_RISK_IDENTITY_EVENTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("AddUserToGroup", "AttachRolePolicy", "AttachUserPolicy",
                    "CreateAccessKey", "CreateLoginProfile", "CreatePolicy", "CreatePolicyVersion",
                    "CreateUser", "DeleteAccessKey", "DeleteLoginProfile", "DeletePolicy",
                    "DeleteRolePolicy", "DeleteUser", "DetachRolePolicy", "DetachUserPolicy",
                    "PutRolePolicy", "PutUserPolicy", "RemoveUserFromGroup", "SetDefaultPolicyVersion",
                    "UpdateAssumeRolePolicy", "UpdateLoginProfile")));
    private static final Set<String> CRITICAL_EVENT_NAMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("DeleteTrail", "StopLogging", "PutEventSelectors",
                    "UpdateAssumeRolePolicy", "CreateAccessKey", "DeleteAccessKey")));
    private static final Set<String> CRITICAL_RESOURCE_TYPES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("AWS::EC2::Instance", "AWS::EC2::VPC",
                    "AWS::EC2::SecurityGroup", "AWS::RDS::DBInstance", "AWS::S3::Bucket")));
    private static final int ALERT_LIMIT = 250;

    private final ConcurrentMap<String, AlertRuleSettings> rulesByAccount = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, AlertItem> alertsByFingerprint = new ConcurrentHashMap<>();
    private final Set<String> removedAccountIds = ConcurrentHashMap.newKeySet();
    private volatile List<String> monitoringWarnings = Collections.emptyList();

    public synchronized AlertRuleSettings getRuleSettings(String accountId, String accountName) {
        requireActiveAccount(accountId);
        return rulesByAccount.computeIfAbsent(accountId,
                key -> AlertRuleSettings.defaults(accountId, accountName));
    }

    public synchronized AlertRuleSettings updateRuleSettings(String accountId, String accountName,
                                                boolean networkChangesEnabled,
                                                boolean resourceDeletionsEnabled,
                                                boolean identityChangesEnabled,
                                                boolean cpuEnabled,
                                                double cpuThresholdPercent,
                                                BigDecimal monthlyBudgetAmount) {
        requireActiveAccount(accountId);
        AlertRuleSettings settings = new AlertRuleSettings(accountId, accountName, networkChangesEnabled,
                resourceDeletionsEnabled, identityChangesEnabled, cpuEnabled, cpuThresholdPercent,
                monthlyBudgetAmount);
        rulesByAccount.put(accountId, settings);
        if (!cpuEnabled) {
            resolveAlerts("CPU:" + accountId + ":");
        }
        if (!networkChangesEnabled) {
            resolveRuleAlerts(accountId, "NETWORK_CHANGE");
        }
        if (!resourceDeletionsEnabled) {
            resolveRuleAlerts(accountId, "RESOURCE_DELETION");
        }
        if (!identityChangesEnabled) {
            resolveRuleAlerts(accountId, "IDENTITY_SECURITY_CHANGE");
        }
        if (monthlyBudgetAmount == null) {
            resolveAlerts("MONTHLY_BUDGET:" + accountId + ":");
        }
        return settings;
    }

    public synchronized void removeAccount(String accountId, String providerAccountId, String accountName) {
        removedAccountIds.add(accountId);
        rulesByAccount.remove(accountId);
        rulesByAccount.remove(providerAccountId);
        alertsByFingerprint.values().removeIf(alert -> accountId.equals(alert.getAccountId())
                || providerAccountId.equals(alert.getAccountId()));
        monitoringWarnings = monitoringWarnings.stream()
                .filter(warning -> !warning.startsWith(accountName + " (" + providerAccountId + ")"))
                .collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    private void requireActiveAccount(String accountId) {
        if (removedAccountIds.contains(accountId)) {
            throw new com.cloudmonitoring.organization.ResourceNotFoundException(
                    "Cloud account not found: " + accountId);
        }
    }

    public void evaluateActivityEvent(LoginActivityEvent event, String accountId) {
        if (!"SUCCESS".equals(event.getResult()) || "Sign-ins".equals(event.getCategory())) {
            return;
        }

        AlertRuleSettings settings = getRuleSettings(accountId, event.getAccountName());
        String fingerprint;
        String ruleCode;
        String severity;
        String title;
        String reason;

        if ("Identity & access".equals(event.getCategory())
                && HIGH_RISK_IDENTITY_EVENTS.contains(event.getEventName())
                && settings.isIdentityChangesEnabled()) {
            ruleCode = "IDENTITY_SECURITY_CHANGE";
            fingerprint = "EVENT:" + event.getId() + ":" + ruleCode;
            severity = isCriticalEvent(event) ? "CRITICAL" : "HIGH";
            title = "Sensitive identity or access change";
            reason = "This action can change permissions, credentials, or role trust.";
        } else if (isDeletion(event) && settings.isResourceDeletionsEnabled()) {
            ruleCode = "RESOURCE_DELETION";
            fingerprint = "EVENT:" + event.getId() + ":" + ruleCode;
            severity = isCriticalResource(event) || isCriticalEvent(event) ? "CRITICAL" : "HIGH";
            title = "Cloud resource deleted";
            reason = "A successful delete action can cause service disruption or data loss.";
        } else if ("Security & network".equals(event.getCategory()) && settings.isNetworkChangesEnabled()) {
            ruleCode = "NETWORK_CHANGE";
            fingerprint = "EVENT:" + event.getId() + ":" + ruleCode;
            severity = isCriticalEvent(event) ? "CRITICAL" : "HIGH";
            title = "Network or security configuration changed";
            reason = "A successful network or security configuration change can affect exposure or protections.";
        } else {
            return;
        }

        String summary = reason + " CloudTrail recorded " + event.getEventName()
                + " in " + event.getRegion() + ".";
        raiseOnce(fingerprint, ruleCode, severity, title, summary, accountId,
                event.getAccountName(), event.getRegion(), event.getResourceName(),
                event.getEventId(), event.getEventName(), event.getEventTime(), null, null, null);
    }

    public void evaluateCpuCondition(String accountId, String accountName, String region,
                                     String instanceId, String instanceName, double thresholdPercent,
                                     Double tenMinuteAverage, Boolean thresholdExceeded) {
        String fingerprint = cpuFingerprint(accountId, region, instanceId);
        if (thresholdExceeded == null) {
            return;
        }
        if (!thresholdExceeded) {
            resolveAlert(fingerprint);
            return;
        }

        String resourceName = instanceName == null || instanceName.trim().isEmpty()
                ? instanceId : instanceName + " (" + instanceId + ")";
        String summary = String.format(java.util.Locale.ROOT,
                "EC2 CPU remained at or above %.1f%% across two consecutive five-minute periods; "
                        + "the measured 10-minute average was %.1f%%.",
                thresholdPercent, tenMinuteAverage);
        raiseSignal(fingerprint, "EC2_CPU_HIGH", "HIGH", "Sustained high EC2 CPU",
                summary, accountId, accountName, region, resourceName, null,
                "CPUUtilization", Instant.now(), tenMinuteAverage,
                BigDecimal.valueOf(thresholdPercent), "PERCENT");
    }

    public void evaluateMonthlyBudget(String accountId, String accountName, LocalDate reportDate,
                                      BigDecimal actualMonthToDate, BigDecimal forecastMonthEnd,
                                      boolean forecastAvailable, String currency) {
        AlertRuleSettings settings = getRuleSettings(accountId, accountName);
        String fingerprint = monthlyBudgetFingerprint(accountId, reportDate);
        BigDecimal budget = settings.getMonthlyBudgetAmount();
        if (budget == null) {
            resolveAlert(fingerprint);
            return;
        }

        boolean actualExceeded = actualMonthToDate.compareTo(budget) >= 0;
        boolean forecastExceeded = forecastAvailable && forecastMonthEnd != null
                && forecastMonthEnd.compareTo(budget) >= 0;
        if (!actualExceeded && !forecastExceeded) {
            resolveAlert(fingerprint);
            return;
        }

        String severity = actualExceeded ? "CRITICAL" : "HIGH";
        String reason = actualExceeded
                ? "Month-to-date actual spend has reached the configured budget."
                : "The month-end forecast has reached the configured budget.";
        String summary = reason + " Actual: " + actualMonthToDate + " " + currency
                + (forecastAvailable && forecastMonthEnd != null
                        ? "; forecast: " + forecastMonthEnd + " " + currency : "")
                + "; budget: " + budget + " " + currency + ".";
        raiseSignal(fingerprint, "MONTHLY_BUDGET", severity, "Monthly cost budget at risk",
                summary, accountId, accountName, null, null, null, "Cost Explorer",
                Instant.now(), actualMonthToDate.doubleValue(), budget, currency);
    }

    public void resolveCpuAlert(String accountId, String region, String instanceId) {
        resolveAlert(cpuFingerprint(accountId, region, instanceId));
    }

    public void setMonitoringWarnings(List<String> warnings) {
        monitoringWarnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    }

    public AlertSnapshot latest(boolean includeClosed) {
        List<AlertItem> items = alertsByFingerprint.values().stream()
                .filter(item -> includeClosed || isActive(item.getStatus()))
                .sorted(Comparator.comparing(AlertItem::getUpdatedAt).reversed())
                .limit(ALERT_LIMIT)
                .collect(Collectors.toList());
        int openCount = (int) alertsByFingerprint.values().stream()
                .filter(item -> "OPEN".equals(item.getStatus()))
                .count();
        return new AlertSnapshot(items, openCount, monitoringWarnings);
    }

    public AlertItem acknowledge(String alertId) {
        return updateStatus(alertId, "ACKNOWLEDGED");
    }

    public AlertItem dismiss(String alertId) {
        return updateStatus(alertId, "DISMISSED");
    }

    private AlertItem updateStatus(String alertId, String status) {
        for (Map.Entry<String, AlertItem> entry : alertsByFingerprint.entrySet()) {
            AlertItem item = entry.getValue();
            if (item.getId().equals(alertId) && isActive(item.getStatus())) {
                AlertItem updated = item.withStatus(status, Instant.now());
                if (alertsByFingerprint.replace(entry.getKey(), item, updated)) {
                    return updated;
                }
            }
        }
        throw new com.cloudmonitoring.organization.ResourceNotFoundException("Alert not found: " + alertId);
    }

    private void raiseOnce(String fingerprint, String ruleCode, String severity, String title,
                          String summary, String accountId, String accountName, String region,
                          String resourceName, String sourceEventId, String sourceEventName,
                          Instant occurredAt, Double metricValue, BigDecimal threshold, String unit) {
        alertsByFingerprint.computeIfAbsent(fingerprint, key -> new AlertItem(
                UUID.randomUUID().toString(), ruleCode, severity, title, summary,
                accountId, accountName, region, resourceName, sourceEventId, sourceEventName,
                occurredAt, Instant.now(), "OPEN", metricValue, threshold, unit));
    }

    private void raiseSignal(String fingerprint, String ruleCode, String severity, String title,
                             String summary, String accountId, String accountName, String region,
                             String resourceName, String sourceEventId, String sourceEventName,
                             Instant occurredAt, Double metricValue, BigDecimal threshold, String unit) {
        alertsByFingerprint.compute(fingerprint, (key, current) -> {
            if (current == null || "RESOLVED".equals(current.getStatus())) {
                return new AlertItem(UUID.randomUUID().toString(), ruleCode, severity, title, summary,
                        accountId, accountName, region, resourceName, sourceEventId, sourceEventName,
                        occurredAt, Instant.now(), "OPEN", metricValue, threshold, unit);
            }
            return current.refreshed(severity, summary, metricValue, threshold, unit, Instant.now());
        });
    }

    private void resolveAlerts(String fingerprintPrefix) {
        alertsByFingerprint.forEach((fingerprint, item) -> {
            if (fingerprint.startsWith(fingerprintPrefix)) {
                resolveAlert(fingerprint);
            }
        });
    }

    private void resolveRuleAlerts(String accountId, String ruleCode) {
        alertsByFingerprint.forEach((fingerprint, item) -> {
            if (accountId.equals(item.getAccountId()) && ruleCode.equals(item.getRuleCode())) {
                resolveAlert(fingerprint);
            }
        });
    }

    private void resolveAlert(String fingerprint) {
        alertsByFingerprint.computeIfPresent(fingerprint,
                (key, current) -> current.withStatus("RESOLVED", Instant.now()));
    }

    private boolean isActive(String status) {
        return "OPEN".equals(status) || "ACKNOWLEDGED".equals(status);
    }

    private String cpuFingerprint(String accountId, String region, String instanceId) {
        return "CPU:" + accountId + ":" + region + ":" + instanceId;
    }

    private String monthlyBudgetFingerprint(String accountId, LocalDate date) {
        return "MONTHLY_BUDGET:" + accountId + ":" + YearMonth.from(date);
    }

    private boolean isDeletion(LoginActivityEvent event) {
        String name = event.getEventName();
        return name.startsWith("Delete") || name.startsWith("Terminate")
                || name.startsWith("Deregister") || name.startsWith("Remove")
                || name.startsWith("Revoke");
    }

    private boolean isCriticalResource(LoginActivityEvent event) {
        return event.getResourceType() != null
                && CRITICAL_RESOURCE_TYPES.contains(event.getResourceType());
    }

    private boolean isCriticalEvent(LoginActivityEvent event) {
        return CRITICAL_EVENT_NAMES.contains(event.getEventName());
    }

    public static class AlertRuleSettings {

        private final String accountId;
        private final String accountName;
        private final boolean networkChangesEnabled;
        private final boolean resourceDeletionsEnabled;
        private final boolean identityChangesEnabled;
        private final boolean cpuEnabled;
        private final double cpuThresholdPercent;
        private final BigDecimal monthlyBudgetAmount;

        private AlertRuleSettings(String accountId, String accountName, boolean networkChangesEnabled,
                                  boolean resourceDeletionsEnabled, boolean identityChangesEnabled,
                                  boolean cpuEnabled, double cpuThresholdPercent,
                                  BigDecimal monthlyBudgetAmount) {
            this.accountId = accountId;
            this.accountName = accountName;
            this.networkChangesEnabled = networkChangesEnabled;
            this.resourceDeletionsEnabled = resourceDeletionsEnabled;
            this.identityChangesEnabled = identityChangesEnabled;
            this.cpuEnabled = cpuEnabled;
            this.cpuThresholdPercent = cpuThresholdPercent;
            this.monthlyBudgetAmount = monthlyBudgetAmount;
        }

        private static AlertRuleSettings defaults(String accountId, String accountName) {
            return new AlertRuleSettings(accountId, accountName, true, true, true, true,
                    90.0, null);
        }

        public String getAccountId() {
            return accountId;
        }

        public String getAccountName() {
            return accountName;
        }

        public boolean isNetworkChangesEnabled() {
            return networkChangesEnabled;
        }

        public boolean isResourceDeletionsEnabled() {
            return resourceDeletionsEnabled;
        }

        public boolean isIdentityChangesEnabled() {
            return identityChangesEnabled;
        }

        public boolean isCpuEnabled() {
            return cpuEnabled;
        }

        public double getCpuThresholdPercent() {
            return cpuThresholdPercent;
        }

        public BigDecimal getMonthlyBudgetAmount() {
            return monthlyBudgetAmount;
        }
    }

    public static class AlertItem {

        private final String id;
        private final String ruleCode;
        private final String severity;
        private final String title;
        private final String summary;
        private final String accountId;
        private final String accountName;
        private final String region;
        private final String resourceName;
        private final String sourceEventId;
        private final String sourceEventName;
        private final Instant occurredAt;
        private final Instant updatedAt;
        private final String status;
        private final Double metricValue;
        private final BigDecimal threshold;
        private final String unit;

        private AlertItem(String id, String ruleCode, String severity, String title, String summary,
                          String accountId, String accountName, String region, String resourceName,
                          String sourceEventId, String sourceEventName, Instant occurredAt, Instant updatedAt,
                          String status, Double metricValue, BigDecimal threshold, String unit) {
            this.id = id;
            this.ruleCode = ruleCode;
            this.severity = severity;
            this.title = title;
            this.summary = summary;
            this.accountId = accountId;
            this.accountName = accountName;
            this.region = region;
            this.resourceName = resourceName;
            this.sourceEventId = sourceEventId;
            this.sourceEventName = sourceEventName;
            this.occurredAt = occurredAt;
            this.updatedAt = updatedAt;
            this.status = status;
            this.metricValue = metricValue;
            this.threshold = threshold;
            this.unit = unit;
        }

        private AlertItem withStatus(String newStatus, Instant now) {
            return new AlertItem(id, ruleCode, severity, title, summary, accountId, accountName,
                    region, resourceName, sourceEventId, sourceEventName, occurredAt, now,
                    newStatus, metricValue, threshold, unit);
        }

        private AlertItem refreshed(String newSeverity, String newSummary, Double newMetricValue,
                                    BigDecimal newThreshold, String newUnit, Instant now) {
            return new AlertItem(id, ruleCode, newSeverity, title, newSummary, accountId, accountName,
                    region, resourceName, sourceEventId, sourceEventName, occurredAt, now,
                    status, newMetricValue, newThreshold, newUnit);
        }

        public String getId() { return id; }
        public String getRuleCode() { return ruleCode; }
        public String getSeverity() { return severity; }
        public String getTitle() { return title; }
        public String getSummary() { return summary; }
        public String getAccountId() { return accountId; }
        public String getAccountName() { return accountName; }
        public String getRegion() { return region; }
        public String getResourceName() { return resourceName; }
        public String getSourceEventId() { return sourceEventId; }
        public String getSourceEventName() { return sourceEventName; }
        public Instant getOccurredAt() { return occurredAt; }
        public Instant getUpdatedAt() { return updatedAt; }
        public String getStatus() { return status; }
        public Double getMetricValue() { return metricValue; }
        public BigDecimal getThreshold() { return threshold; }
        public String getUnit() { return unit; }
    }

    public static class AlertSnapshot {

        private final List<AlertItem> alerts;
        private final int openCount;
        private final List<String> monitoringWarnings;

        private AlertSnapshot(List<AlertItem> alerts, int openCount, List<String> monitoringWarnings) {
            this.alerts = alerts;
            this.openCount = openCount;
            this.monitoringWarnings = monitoringWarnings;
        }

        public List<AlertItem> getAlerts() { return alerts; }
        public int getOpenCount() { return openCount; }
        public List<String> getMonitoringWarnings() { return monitoringWarnings; }
    }
}
