package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountRepository;
import com.cloudmonitoring.organization.ResourceNotFoundException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BillingReportStorageService {

    private final BillingReportRepository billingReportRepository;
    private final CloudAccountRepository cloudAccountRepository;

    public BillingReportStorageService(BillingReportRepository billingReportRepository,
                                       CloudAccountRepository cloudAccountRepository) {
        this.billingReportRepository = billingReportRepository;
        this.cloudAccountRepository = cloudAccountRepository;
    }

    @Transactional(readOnly = true)
    public Optional<BillingReport> findForDate(String cloudAccountId, LocalDate reportDate) {
        return billingReportRepository.findByCloudAccountIdAndReportDate(cloudAccountId, reportDate);
    }

    @Transactional(readOnly = true)
    public List<BillingReport> findHistory(String cloudAccountId, int limit) {
        if (!cloudAccountRepository.existsById(cloudAccountId)) {
            throw new ResourceNotFoundException("Cloud account not found: " + cloudAccountId);
        }
        return billingReportRepository.findAllByCloudAccountIdOrderByReportDateDesc(
                cloudAccountId, PageRequest.of(0, limit));
    }

    @Transactional
    public BillingReport saveFirstForDate(String cloudAccountId, LocalDate reportDate,
                                          BigDecimal currentMonthCost, BigDecimal forecastedMonthEndCost,
                                          ForecastStatus forecastStatus, String forecastMessage,
                                          BigDecimal lastMonthCost, BigDecimal lastMonthToDateCost,
                                          String currency, String metric, Instant generatedAt) {
        Optional<BillingReport> existing = billingReportRepository
                .findByCloudAccountIdAndReportDate(cloudAccountId, reportDate);
        if (existing.isPresent()) {
            return existing.get();
        }
        CloudAccount account = cloudAccountRepository.findById(cloudAccountId)
                .orElseThrow(() -> new ResourceNotFoundException("Cloud account not found: " + cloudAccountId));
        BillingReport report = new BillingReport(account, reportDate, currentMonthCost,
                forecastedMonthEndCost, forecastStatus, forecastMessage, lastMonthCost,
                lastMonthToDateCost, currency, metric, generatedAt);
        return billingReportRepository.save(report);
    }
}
