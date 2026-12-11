package com.cloudmonitoring.alerts;

import com.cloudmonitoring.activity.LoginActivityEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class AlertServiceTest {

    @Test
    public void normalSignInsDoNotCreateAlerts() {
        AlertService service = new AlertService();

        service.evaluateActivityEvent(event("ConsoleLogin", "Sign-ins", "SUCCESS", null, null), "account-1");

        assertEquals(0, service.latest(true).getAlerts().size());
    }

    @Test
    public void successfulResourceDeletionCreatesCriticalAlertAndCanBeDismissed() {
        AlertService service = new AlertService();
        service.evaluateActivityEvent(event("DeleteBucket", "Resources", "SUCCESS",
                "AWS::S3::Bucket", "production-data"), "account-1");

        AlertService.AlertItem alert = service.latest(false).getAlerts().get(0);
        assertEquals("CRITICAL", alert.getSeverity());
        assertEquals("RESOURCE_DELETION", alert.getRuleCode());

        assertEquals("DISMISSED", service.dismiss(alert.getId()).getStatus());
        service.evaluateActivityEvent(event("DeleteBucket", "Resources", "SUCCESS",
                "AWS::S3::Bucket", "production-data"), "account-1");
        assertEquals(0, service.latest(false).getAlerts().size());
    }

    @Test
    public void activityAlertsUseRegisteredAccountRules() {
        AlertService service = new AlertService();
        service.updateRuleSettings("local-account", "Production", true, false, true, true, 90.0, null);
        service.evaluateActivityEvent(event("DeleteBucket", "Resources", "SUCCESS",
                "AWS::S3::Bucket", "production-data"), "local-account");
        assertEquals(0, service.latest(true).getAlerts().size());

        service.updateRuleSettings("local-account", "Production", true, true, true, true, 90.0, null);
        service.evaluateActivityEvent(event("DeleteBucket", "Resources", "SUCCESS",
                "AWS::S3::Bucket", "production-data"), "local-account");
        assertEquals("local-account", service.latest(false).getAlerts().get(0).getAccountId());
    }

    @Test
    public void monthlyBudgetUsesForecastAndActualThresholds() {
        AlertService service = new AlertService();
        service.updateRuleSettings("account-1", "Production", true, true, true,
                true, 90.0, new BigDecimal("100.00"));
        LocalDate reportDate = LocalDate.of(2026, 11, 24);

        service.evaluateMonthlyBudget("account-1", "Production", reportDate,
                new BigDecimal("50.00"), new BigDecimal("110.00"), true, "USD");
        assertEquals("HIGH", service.latest(false).getAlerts().get(0).getSeverity());

        service.evaluateMonthlyBudget("account-1", "Production", reportDate,
                new BigDecimal("100.00"), new BigDecimal("110.00"), true, "USD");
        assertEquals("CRITICAL", service.latest(false).getAlerts().get(0).getSeverity());

        service.updateRuleSettings("account-1", "Production", true, true, true,
                true, 90.0, null);
        assertEquals(0, service.latest(false).getAlerts().size());
        assertEquals("RESOLVED", service.latest(true).getAlerts().get(0).getStatus());
    }

    @Test
    public void sustainedCpuConditionRaisesAndClearsAlert() {
        AlertService service = new AlertService();

        service.evaluateCpuCondition("account-1", "Production", "us-east-1",
                "i-123", "api-server", 90.0, 94.0, true);
        AlertService.AlertItem alert = service.latest(false).getAlerts().get(0);
        assertEquals("EC2_CPU_HIGH", alert.getRuleCode());
        assertEquals(94.0, alert.getMetricValue());

        service.evaluateCpuCondition("account-1", "Production", "us-east-1",
                "i-123", "api-server", 90.0, 70.0, false);
        assertEquals(0, service.latest(false).getAlerts().size());
        assertEquals("RESOLVED", service.latest(true).getAlerts().get(0).getStatus());
    }

    private LoginActivityEvent event(String eventName, String category, String result,
                                     String resourceType, String resourceName) {
        return new LoginActivityEvent("event-id", "event-id", "account-1", "Production",
                "us-east-1", Instant.now(), "Admin change", eventName, "s3.amazonaws.com",
                category, "alice", "IAMUser", null, null, null, result, null, null,
                "AWS Console", false, resourceName, resourceType, null, null, null, null, null, null);
    }
}
