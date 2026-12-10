package com.cloudmonitoring.alerts;

import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import javax.validation.Valid;
import javax.validation.constraints.DecimalMax;
import javax.validation.constraints.DecimalMin;
import javax.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    private final AlertService alertService;
    private final CloudAccountService cloudAccountService;

    public AlertController(AlertService alertService, CloudAccountService cloudAccountService) {
        this.alertService = alertService;
        this.cloudAccountService = cloudAccountService;
    }

    @GetMapping
    public AlertService.AlertSnapshot latest(
            @RequestParam(defaultValue = "false") boolean includeClosed) {
        return alertService.latest(includeClosed);
    }

    @GetMapping("/rules")
    public List<AlertService.AlertRuleSettings> rules() {
        return cloudAccountService.findAll().stream()
                .filter(account -> account.getProvider() == CloudProvider.AWS)
                .map(account -> alertService.getRuleSettings(account.getId(), account.getName()))
                .collect(Collectors.toList());
    }

    @PutMapping("/rules/{accountId}")
    public AlertService.AlertRuleSettings updateRules(
            @PathVariable String accountId,
            @Valid @RequestBody UpdateAlertRulesRequest request) {
        CloudAccount account = cloudAccountService.findById(accountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }
        return alertService.updateRuleSettings(accountId, account.getName(),
                request.isNetworkChangesEnabled(), request.isResourceDeletionsEnabled(),
                request.isIdentityChangesEnabled(), request.isCpuEnabled(),
                request.getCpuThresholdPercent(), request.getMonthlyBudgetAmount());
    }

    @PostMapping("/{alertId}/acknowledge")
    public AlertService.AlertItem acknowledge(@PathVariable String alertId) {
        return alertService.acknowledge(alertId);
    }

    @PostMapping("/{alertId}/dismiss")
    public AlertService.AlertItem dismiss(@PathVariable String alertId) {
        return alertService.dismiss(alertId);
    }

    public static class UpdateAlertRulesRequest {

        private boolean networkChangesEnabled;
        private boolean resourceDeletionsEnabled;
        private boolean identityChangesEnabled;
        private boolean cpuEnabled;

        @NotNull
        @DecimalMin(value = "1.0")
        @DecimalMax(value = "100.0")
        private Double cpuThresholdPercent;

        @DecimalMin(value = "0.01")
        private BigDecimal monthlyBudgetAmount;

        public boolean isNetworkChangesEnabled() { return networkChangesEnabled; }
        public void setNetworkChangesEnabled(boolean value) { networkChangesEnabled = value; }
        public boolean isResourceDeletionsEnabled() { return resourceDeletionsEnabled; }
        public void setResourceDeletionsEnabled(boolean value) { resourceDeletionsEnabled = value; }
        public boolean isIdentityChangesEnabled() { return identityChangesEnabled; }
        public void setIdentityChangesEnabled(boolean value) { identityChangesEnabled = value; }
        public boolean isCpuEnabled() { return cpuEnabled; }
        public void setCpuEnabled(boolean value) { cpuEnabled = value; }
        public Double getCpuThresholdPercent() { return cpuThresholdPercent; }
        public void setCpuThresholdPercent(Double value) { cpuThresholdPercent = value; }
        public BigDecimal getMonthlyBudgetAmount() { return monthlyBudgetAmount; }
        public void setMonthlyBudgetAmount(BigDecimal value) { monthlyBudgetAmount = value; }
    }
}
