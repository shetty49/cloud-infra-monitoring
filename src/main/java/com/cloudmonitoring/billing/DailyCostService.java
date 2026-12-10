package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import com.cloudmonitoring.organization.ResourceNotFoundException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.costexplorer.model.CostExplorerException;
import software.amazon.awssdk.services.costexplorer.model.DateInterval;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageResponse;
import software.amazon.awssdk.services.costexplorer.model.Granularity;
import software.amazon.awssdk.services.costexplorer.model.MetricValue;

@Service
public class DailyCostService {

    private static final String METRIC = "UnblendedCost";

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final DailyCostStorageService storageService;

    public DailyCostService(CloudAccountService cloudAccountService,
                            AwsAccountRoleService awsAccountRoleService,
                            DailyCostStorageService storageService) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
        this.storageService = storageService;
    }

    public DailyCostResponse refreshCurrentMonth(String cloudAccountId) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate startDate = today.withDayOfMonth(1);
        LocalDate endDateExclusive = today.plusDays(1);
        GetCostAndUsageRequest request = GetCostAndUsageRequest.builder()
                .timePeriod(DateInterval.builder()
                        .start(startDate.toString())
                        .end(endDateExclusive.toString())
                        .build())
                .granularity(Granularity.DAILY)
                .metrics(METRIC)
                .build();

        GetCostAndUsageResponse response;
        try (AwsAccountRoleService.CostExplorerSession session =
                     awsAccountRoleService.openCostExplorerSession(account)) {
            try {
                response = session.getClient().getCostAndUsage(request);
            } catch (CostExplorerException exception) {
                throw new AwsCostQueryException(
                        "AWS Cost Explorer could not return costs. Check Cost Explorer access for the target role.",
                        exception);
            } catch (SdkClientException exception) {
                throw new AwsCostQueryException(
                        "Could not resolve AWS credentials or reach Cost Explorer. Check the AWS profile and target role.",
                        exception);
            }
        }

        Map<LocalDate, DailyCostStorageService.CostValue> costsByDate = new LinkedHashMap<>();
        for (software.amazon.awssdk.services.costexplorer.model.ResultByTime result : response.resultsByTime()) {
            LocalDate costDate = LocalDate.parse(result.timePeriod().start());
            MetricValue metricValue = result.total().get(METRIC);
            if (metricValue == null || metricValue.amount() == null || metricValue.unit() == null) {
                throw new AwsCostQueryException("AWS Cost Explorer returned an incomplete daily cost value.", null);
            }
            costsByDate.put(costDate,
                    new DailyCostStorageService.CostValue(new BigDecimal(metricValue.amount()), metricValue.unit()));
        }

        Instant refreshedAt = Instant.now();
        storageService.save(cloudAccountId, startDate, today, costsByDate, refreshedAt);
        return new DailyCostResponse(account.getId(), account.getProviderAccountId(), startDate,
                endDateExclusive, refreshedAt, responsePoints(costsByDate, refreshedAt));
    }

    public DailyCostResponse find(String cloudAccountId, LocalDate startDate, LocalDate endDate) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (endDate.isBefore(startDate)) {
            throw new InvalidCostDateRangeException("End date must be on or after start date");
        }
        List<DailyCost> costs = storageService.find(cloudAccountId, startDate, endDate);
        List<DailyCostPoint> points = costs.stream()
                .map(cost -> new DailyCostPoint(cost.getCostDate(), cost.getAmount(),
                        cost.getCurrency(), cost.getRefreshedAt()))
                .collect(Collectors.toList());
        Instant refreshedAt = points.stream().map(DailyCostPoint::getRefreshedAt)
                .max(Instant::compareTo).orElse(null);
        return new DailyCostResponse(account.getId(), account.getProviderAccountId(), startDate,
                endDate.plusDays(1), refreshedAt, points);
    }

    private List<DailyCostPoint> responsePoints(
            Map<LocalDate, DailyCostStorageService.CostValue> costsByDate, Instant refreshedAt) {
        List<DailyCostPoint> points = new ArrayList<>();
        for (Map.Entry<LocalDate, DailyCostStorageService.CostValue> entry : costsByDate.entrySet()) {
            points.add(new DailyCostPoint(entry.getKey(), entry.getValue().getAmount(),
                    entry.getValue().getCurrency(), refreshedAt));
        }
        return points;
    }

    public static class DailyCostResponse {

        private final String cloudAccountId;
        private final String providerAccountId;
        private final String metric = METRIC;
        private final LocalDate startDate;
        private final LocalDate endDateExclusive;
        private final Instant refreshedAt;
        private final List<DailyCostPoint> dailyCosts;

        private DailyCostResponse(String cloudAccountId, String providerAccountId,
                                  LocalDate startDate, LocalDate endDateExclusive,
                                  Instant refreshedAt, List<DailyCostPoint> dailyCosts) {
            this.cloudAccountId = cloudAccountId;
            this.providerAccountId = providerAccountId;
            this.startDate = startDate;
            this.endDateExclusive = endDateExclusive;
            this.refreshedAt = refreshedAt;
            this.dailyCosts = dailyCosts;
        }

        public String getCloudAccountId() {
            return cloudAccountId;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public String getMetric() {
            return metric;
        }

        public LocalDate getStartDate() {
            return startDate;
        }

        public LocalDate getEndDateExclusive() {
            return endDateExclusive;
        }

        public Instant getRefreshedAt() {
            return refreshedAt;
        }

        public List<DailyCostPoint> getDailyCosts() {
            return dailyCosts;
        }
    }

    public static class DailyCostPoint {

        private final LocalDate date;
        private final BigDecimal amount;
        private final String currency;
        private final Instant refreshedAt;

        public DailyCostPoint(LocalDate date, BigDecimal amount, String currency, Instant refreshedAt) {
            this.date = date;
            this.amount = amount;
            this.currency = currency;
            this.refreshedAt = refreshedAt;
        }

        public LocalDate getDate() {
            return date;
        }

        public BigDecimal getAmount() {
            return amount;
        }

        public String getCurrency() {
            return currency;
        }

        public Instant getRefreshedAt() {
            return refreshedAt;
        }
    }
}
