package com.cloudmonitoring.billing;

import com.cloudmonitoring.alerts.AlertService;
import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.costexplorer.model.CostExplorerException;
import software.amazon.awssdk.services.costexplorer.model.DateInterval;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageResponse;
import software.amazon.awssdk.services.costexplorer.model.GetCostForecastRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostForecastResponse;
import software.amazon.awssdk.services.costexplorer.model.Granularity;
import software.amazon.awssdk.services.costexplorer.model.MetricValue;
import software.amazon.awssdk.services.costexplorer.model.ResultByTime;

@Service
public class BillingReportService {

    private static final String METRIC = "UnblendedCost";
    private static final String FORECAST_METRIC = "UNBLENDED_COST";
    private static final String FORECAST_UNAVAILABLE_MESSAGE =
            "AWS Cost Explorer does not have enough history to forecast this account yet.";

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final DailyCostStorageService dailyCostStorageService;
    private final BillingReportStorageService reportStorageService;
    private final AlertService alertService;

    public BillingReportService(CloudAccountService cloudAccountService,
                                AwsAccountRoleService awsAccountRoleService,
                                DailyCostStorageService dailyCostStorageService,
                                BillingReportStorageService reportStorageService,
                                AlertService alertService) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
        this.dailyCostStorageService = dailyCostStorageService;
        this.reportStorageService = reportStorageService;
        this.alertService = alertService;
    }

    public synchronized BillingReportResponse generate(String cloudAccountId) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Optional<BillingReport> existing = reportStorageService.findForDate(cloudAccountId, today);
        if (existing.isPresent()) {
            evaluateBudget(existing.get(), account);
            return BillingReportResponse.from(existing.get(), true);
        }

        LocalDate currentMonthStart = today.withDayOfMonth(1);
        LocalDate previousMonthStart = today.minusMonths(1).withDayOfMonth(1);
        LocalDate nextMonthStart = currentMonthStart.plusMonths(1);
        LocalDate endDateExclusive = today.plusDays(1);

        Map<LocalDate, DailyCostStorageService.CostValue> dailyCosts;
        String currency;
        BigDecimal currentMonthCost;
        Forecast forecast;
        try (AwsAccountRoleService.CostExplorerSession session =
                     awsAccountRoleService.openCostExplorerSession(account)) {
            GetCostAndUsageResponse usage = queryDailyCosts(session.getClient(), previousMonthStart, endDateExclusive);
            dailyCosts = parseDailyCosts(usage.resultsByTime());
            currency = dailyCosts.values().stream()
                    .map(DailyCostStorageService.CostValue::getCurrency)
                    .findFirst()
                    .orElseThrow(() -> new AwsCostQueryException(
                            "AWS Cost Explorer returned no daily cost data for the requested period.", null));
            validateCurrency(dailyCosts, currency);
            currentMonthCost = sum(dailyCosts, currentMonthStart, today);
            LocalDate forecastStart = today.plusDays(1);
            if (forecastStart.isBefore(nextMonthStart)) {
                Forecast remainingForecast = queryForecast(
                    session.getClient(), forecastStart, nextMonthStart, currency);
                forecast = remainingForecast.getStatus() == ForecastStatus.AVAILABLE
                    ? new Forecast(currentMonthCost.add(remainingForecast.getAmount()),
                            ForecastStatus.AVAILABLE, null)
                    : remainingForecast;
            } else {
                forecast = new Forecast(currentMonthCost, ForecastStatus.AVAILABLE, null);
            }
        }

        BigDecimal lastMonthCost = sum(dailyCosts, previousMonthStart, currentMonthStart.minusDays(1));
        int comparisonDay = Math.min(today.getDayOfMonth(), currentMonthStart.minusDays(1).lengthOfMonth());
        LocalDate lastMonthComparisonEnd = previousMonthStart.plusDays(comparisonDay - 1L);
        BigDecimal lastMonthToDateCost = sum(dailyCosts, previousMonthStart, lastMonthComparisonEnd);

        Instant generatedAt = Instant.now();
        dailyCostStorageService.save(cloudAccountId, previousMonthStart, today, dailyCosts, generatedAt);

        BillingReport saved = reportStorageService.saveFirstForDate(cloudAccountId, today, currentMonthCost,
                forecast.getAmount(), forecast.getStatus(), forecast.getMessage(),
                lastMonthCost, lastMonthToDateCost, currency, METRIC, generatedAt);
        evaluateBudget(saved, account);
        return BillingReportResponse.from(saved, false);
    }

    private void evaluateBudget(BillingReport report, CloudAccount account) {
        alertService.evaluateMonthlyBudget(account.getId(), account.getName(), report.getReportDate(),
                report.getCurrentMonthCost(), report.getForecastedMonthEndCost(),
                report.getForecastStatus() == ForecastStatus.AVAILABLE,
                report.getCurrency());
    }

    public List<BillingReportResponse> history(String cloudAccountId, int limit) {
        if (limit < 1 || limit > 365) {
            throw new InvalidBillingHistoryLimitException("History limit must be between 1 and 365");
        }
        return reportStorageService.findHistory(cloudAccountId, limit).stream()
                .map(report -> BillingReportResponse.from(report, false))
                .collect(Collectors.toList());
    }

    private GetCostAndUsageResponse queryDailyCosts(CostExplorerClient client,
                                                    LocalDate startDate, LocalDate endDateExclusive) {
        GetCostAndUsageRequest request = GetCostAndUsageRequest.builder()
                .timePeriod(DateInterval.builder()
                        .start(startDate.toString())
                        .end(endDateExclusive.toString())
                        .build())
                .granularity(Granularity.DAILY)
                .metrics(METRIC)
                .build();
        try {
            return client.getCostAndUsage(request);
        } catch (CostExplorerException exception) {
            throw new AwsCostQueryException(
                    "AWS Cost Explorer could not return cost history. Check access for the target role.",
                    exception);
        } catch (SdkClientException exception) {
            throw new AwsCostQueryException(
                    "Could not resolve AWS credentials or reach Cost Explorer. Check the AWS profile and target role.",
                    exception);
        }
    }

    private Map<LocalDate, DailyCostStorageService.CostValue> parseDailyCosts(List<ResultByTime> results) {
        Map<LocalDate, DailyCostStorageService.CostValue> dailyCosts = new HashMap<>();
        for (ResultByTime result : results) {
            MetricValue value = result.total().get(METRIC);
            if (value == null || value.amount() == null || value.unit() == null) {
                throw new AwsCostQueryException("AWS Cost Explorer returned an incomplete daily cost value.", null);
            }
            dailyCosts.put(LocalDate.parse(result.timePeriod().start()),
                    new DailyCostStorageService.CostValue(new BigDecimal(value.amount()), value.unit()));
        }
        return dailyCosts;
    }

    private void validateCurrency(Map<LocalDate, DailyCostStorageService.CostValue> costs, String currency) {
        boolean hasDifferentCurrency = costs.values().stream()
                .anyMatch(value -> !currency.equals(value.getCurrency()));
        if (hasDifferentCurrency) {
            throw new AwsCostQueryException("AWS Cost Explorer returned mixed currencies for one account.", null);
        }
    }

    private BigDecimal sum(Map<LocalDate, DailyCostStorageService.CostValue> costs,
                           LocalDate startDate, LocalDate endDateInclusive) {
        return costs.entrySet().stream()
                .filter(entry -> !entry.getKey().isBefore(startDate) && !entry.getKey().isAfter(endDateInclusive))
                .map(entry -> entry.getValue().getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Forecast queryForecast(CostExplorerClient client,
                                   LocalDate startDate, LocalDate endDateExclusive, String currency) {
        GetCostForecastRequest request = GetCostForecastRequest.builder()
                .timePeriod(DateInterval.builder()
                        .start(startDate.toString())
                        .end(endDateExclusive.toString())
                        .build())
                .granularity(Granularity.MONTHLY)
                .metric(FORECAST_METRIC)
                .predictionIntervalLevel(80)
                .build();
        try {
            GetCostForecastResponse response = client.getCostForecast(request);
            MetricValue total = response.total();
            if (total == null || total.amount() == null || total.unit() == null) {
                throw new AwsCostQueryException("AWS Cost Explorer returned an incomplete monthly forecast.", null);
            }
            if (!currency.equals(total.unit())) {
                throw new AwsCostQueryException("AWS Cost Explorer returned a forecast in a different currency.", null);
            }
            return new Forecast(new BigDecimal(total.amount()), ForecastStatus.AVAILABLE, null);
        } catch (CostExplorerException exception) {
            if (exception.awsErrorDetails() != null
                    && "DataUnavailableException".equals(exception.awsErrorDetails().errorCode())) {
                return new Forecast(null, ForecastStatus.UNAVAILABLE, FORECAST_UNAVAILABLE_MESSAGE);
            }
            throw new AwsCostQueryException(
                    "AWS Cost Explorer could not return a forecast. Check forecast access for the target role.",
                    exception);
        } catch (SdkClientException exception) {
            throw new AwsCostQueryException(
                    "Could not resolve AWS credentials or reach Cost Explorer. Check the AWS profile and target role.",
                    exception);
        }
    }

    private static class Forecast {

        private final BigDecimal amount;
        private final ForecastStatus status;
        private final String message;

        private Forecast(BigDecimal amount, ForecastStatus status, String message) {
            this.amount = amount;
            this.status = status;
            this.message = message;
        }

        private BigDecimal getAmount() {
            return amount;
        }

        private ForecastStatus getStatus() {
            return status;
        }

        private String getMessage() {
            return message;
        }
    }

    public static class BillingReportResponse {

        private final String id;
        private final String cloudAccountId;
        private final String providerAccountId;
        private final LocalDate reportDate;
        private final Instant generatedAt;
        private final String metric;
        private final String currency;
        private final BigDecimal currentMonthCost;
        private final BigDecimal forecastedMonthEndCost;
        private final ForecastStatus forecastStatus;
        private final String forecastMessage;
        private final BigDecimal lastMonthCost;
        private final BigDecimal lastMonthToDateCost;
        private final boolean reusedExisting;

        private BillingReportResponse(BillingReport report, boolean reusedExisting) {
            this.id = report.getId();
            this.cloudAccountId = report.getCloudAccount().getId();
            this.providerAccountId = report.getCloudAccount().getProviderAccountId();
            this.reportDate = report.getReportDate();
            this.generatedAt = report.getGeneratedAt();
            this.metric = report.getMetric();
            this.currency = report.getCurrency();
            this.currentMonthCost = report.getCurrentMonthCost();
            this.forecastedMonthEndCost = report.getForecastedMonthEndCost();
            this.forecastStatus = report.getForecastStatus();
            this.forecastMessage = report.getForecastMessage();
            this.lastMonthCost = report.getLastMonthCost();
            this.lastMonthToDateCost = report.getLastMonthToDateCost();
            this.reusedExisting = reusedExisting;
        }

        public static BillingReportResponse from(BillingReport report, boolean reusedExisting) {
            return new BillingReportResponse(report, reusedExisting);
        }

        public String getId() {
            return id;
        }

        public String getCloudAccountId() {
            return cloudAccountId;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public LocalDate getReportDate() {
            return reportDate;
        }

        public Instant getGeneratedAt() {
            return generatedAt;
        }

        public String getMetric() {
            return metric;
        }

        public String getCurrency() {
            return currency;
        }

        public BigDecimal getCurrentMonthCost() {
            return currentMonthCost;
        }

        public BigDecimal getForecastedMonthEndCost() {
            return forecastedMonthEndCost;
        }

        public ForecastStatus getForecastStatus() {
            return forecastStatus;
        }

        public String getForecastMessage() {
            return forecastMessage;
        }

        public BigDecimal getLastMonthCost() {
            return lastMonthCost;
        }

        public BigDecimal getLastMonthToDateCost() {
            return lastMonthToDateCost;
        }

        public boolean isReusedExisting() {
            return reusedExisting;
        }
    }
}
