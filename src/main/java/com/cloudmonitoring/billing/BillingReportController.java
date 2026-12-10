package com.cloudmonitoring.billing;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/billing/reports")
public class BillingReportController {

    private final BillingReportService billingReportService;

    public BillingReportController(BillingReportService billingReportService) {
        this.billingReportService = billingReportService;
    }

    @PostMapping
    public BillingReportService.BillingReportResponse generate(@PathVariable String accountId) {
        return billingReportService.generate(accountId);
    }

    @GetMapping
    public List<BillingReportService.BillingReportResponse> history(
            @PathVariable String accountId,
            @RequestParam(defaultValue = "30") int limit) {
        return billingReportService.history(accountId, limit);
    }
}
