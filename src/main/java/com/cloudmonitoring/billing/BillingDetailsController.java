package com.cloudmonitoring.billing;

import java.time.LocalDate;
import javax.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/billing")
public class BillingDetailsController {

    private final BillingDetailsService billingDetailsService;

    public BillingDetailsController(BillingDetailsService billingDetailsService) {
        this.billingDetailsService = billingDetailsService;
    }

    @GetMapping("/cost-breakdown")
    public BillingDetailsService.CostBreakdownResponse costBreakdown(
            @PathVariable String accountId,
            @NotNull @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @NotNull @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
            @RequestParam(defaultValue = "false") boolean refresh) {
        return billingDetailsService.costBreakdown(accountId, start, end, refresh);
    }

    @GetMapping("/free-tier-usage")
    public BillingDetailsService.FreeTierUsageResponse freeTierUsage(
            @PathVariable String accountId,
            @RequestParam(defaultValue = "false") boolean refresh) {
        return billingDetailsService.freeTierUsage(accountId, refresh);
    }
}
