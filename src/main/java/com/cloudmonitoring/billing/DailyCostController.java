package com.cloudmonitoring.billing;

import java.time.LocalDate;
import javax.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/costs")
public class DailyCostController {

    private final DailyCostService dailyCostService;

    public DailyCostController(DailyCostService dailyCostService) {
        this.dailyCostService = dailyCostService;
    }

    @PostMapping("/refresh")
    public DailyCostService.DailyCostResponse refresh(@PathVariable String accountId) {
        return dailyCostService.refreshCurrentMonth(accountId);
    }

    @GetMapping("/daily")
    public DailyCostService.DailyCostResponse findDaily(
            @PathVariable String accountId,
            @NotNull @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @NotNull @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
        return dailyCostService.find(accountId, start, end);
    }
}
