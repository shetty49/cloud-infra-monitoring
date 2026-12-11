package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.costexplorer.model.CostExplorerException;
import software.amazon.awssdk.services.costexplorer.model.DateInterval;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageResponse;
import software.amazon.awssdk.services.costexplorer.model.GroupDefinition;
import software.amazon.awssdk.services.costexplorer.model.GroupDefinitionType;
import software.amazon.awssdk.services.costexplorer.model.Group;
import software.amazon.awssdk.services.costexplorer.model.Granularity;
import software.amazon.awssdk.services.costexplorer.model.MetricValue;
import software.amazon.awssdk.services.costexplorer.model.ResultByTime;
import software.amazon.awssdk.services.freetier.model.FreeTierException;
import software.amazon.awssdk.services.freetier.model.FreeTierUsage;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageRequest;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageResponse;

@Service
public class BillingDetailsService {

    private static final String COST_METRIC = "UnblendedCost";
    private static final int FREE_TIER_PAGE_SIZE = 100;
    private static final Duration CACHE_TTL = Duration.ofHours(1);

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final Map<CostQueryKey, CachedValue<CostBreakdownResponse>> costCache = new ConcurrentHashMap<>();
    private final Map<String, CachedValue<FreeTierUsageResponse>> freeTierCache = new ConcurrentHashMap<>();

    public BillingDetailsService(CloudAccountService cloudAccountService,
                                 AwsAccountRoleService awsAccountRoleService) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
    }

    public synchronized CostBreakdownResponse costBreakdown(String cloudAccountId,
                                                             LocalDate startDate,
                                                             LocalDate endDate,
                                                             boolean forceRefresh) {
        CloudAccount account = requireAwsAccount(cloudAccountId);
        validateDateRange(startDate, endDate);

        CostQueryKey key = new CostQueryKey(cloudAccountId, startDate, endDate);
        Instant now = Instant.now();
        removeExpiredEntries(costCache, now);
        CachedValue<CostBreakdownResponse> cached = costCache.get(key);
        if (!forceRefresh && cached != null && cached.isFresh(now)) {
            return cached.getValue().withCached(true);
        }

        Map<CostKey, CostAccumulator> costs = new HashMap<>();
        String[] currency = new String[1];
        boolean estimated = false;
        String nextPageToken = null;
        try (AwsAccountRoleService.CostExplorerSession session =
                     awsAccountRoleService.openCostExplorerSession(account)) {
            do {
                GetCostAndUsageRequest.Builder request = GetCostAndUsageRequest.builder()
                        .timePeriod(DateInterval.builder()
                                .start(startDate.toString())
                                .end(endDate.plusDays(1).toString())
                                .build())
                        .granularity(Granularity.DAILY)
                        .metrics(COST_METRIC)
                        .groupBy(
                                GroupDefinition.builder()
                                        .type(GroupDefinitionType.DIMENSION)
                                        .key("SERVICE")
                                        .build(),
                                GroupDefinition.builder()
                                        .type(GroupDefinitionType.DIMENSION)
                                        .key("USAGE_TYPE")
                                        .build());
                if (nextPageToken != null) {
                    request.nextPageToken(nextPageToken);
                }

                GetCostAndUsageResponse response = session.getClient().getCostAndUsage(request.build());
                for (ResultByTime result : response.resultsByTime()) {
                    estimated |= result.estimated();
                    for (Group group : result.groups()) {
                        addGroupCost(costs, currency, group);
                    }
                }
                nextPageToken = response.nextPageToken();
            } while (nextPageToken != null && !nextPageToken.isEmpty());
        } catch (CostExplorerException exception) {
            throw new AwsCostQueryException(
                    "AWS Cost Explorer could not return detailed costs. Check Cost Explorer access for the target role.",
                    exception);
        } catch (SdkClientException exception) {
            throw new AwsCostQueryException(
                    "Could not resolve AWS credentials or reach Cost Explorer. Check the AWS profile and target role.",
                    exception);
        }

        List<CostDetailItem> items = new ArrayList<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        for (Map.Entry<CostKey, CostAccumulator> entry : costs.entrySet()) {
            CostAccumulator accumulator = entry.getValue();
            items.add(new CostDetailItem(entry.getKey().service, entry.getKey().usageType,
                    accumulator.amount, accumulator.currency));
            totalCost = totalCost.add(accumulator.amount);
        }
        items.sort(Comparator.comparing(CostDetailItem::getAmount).reversed()
                .thenComparing(CostDetailItem::getService)
                .thenComparing(CostDetailItem::getUsageType));

        CostBreakdownResponse response = new CostBreakdownResponse(account.getId(),
                account.getProviderAccountId(), startDate, endDate, Instant.now(), false,
                estimated, currency[0], totalCost, items);
        costCache.put(key, new CachedValue<>(response, Instant.now().plus(CACHE_TTL)));
        return response;
    }

    public synchronized FreeTierUsageResponse freeTierUsage(String cloudAccountId, boolean forceRefresh) {
        CloudAccount account = requireAwsAccount(cloudAccountId);
        Instant now = Instant.now();
        removeExpiredEntries(freeTierCache, now);
        CachedValue<FreeTierUsageResponse> cached = freeTierCache.get(cloudAccountId);
        if (!forceRefresh && cached != null && cached.isFresh(now)) {
            return cached.getValue().withCached(true);
        }

        List<FreeTierOfferUsage> usages = new ArrayList<>();
        String nextToken = null;
        try (AwsAccountRoleService.FreeTierSession session =
                     awsAccountRoleService.openFreeTierSession(account)) {
            do {
                GetFreeTierUsageRequest.Builder request = GetFreeTierUsageRequest.builder()
                        .maxResults(FREE_TIER_PAGE_SIZE);
                if (nextToken != null) {
                    request.nextToken(nextToken);
                }
                GetFreeTierUsageResponse response = session.getClient().getFreeTierUsage(request.build());
                for (FreeTierUsage usage : response.freeTierUsages()) {
                    usages.add(toFreeTierOfferUsage(usage));
                }
                nextToken = response.nextToken();
            } while (nextToken != null && !nextToken.isEmpty());
        } catch (FreeTierException exception) {
            throw new AwsFreeTierQueryException(
                    "AWS Free Tier could not return usage. Check freetier:GetFreeTierUsage access for the target role.",
                    exception);
        } catch (SdkClientException exception) {
            throw new AwsFreeTierQueryException(
                    "Could not resolve AWS credentials or reach the AWS Free Tier API. Check the AWS profile and target role.",
                    exception);
        }

        usages.sort(Comparator.comparing(FreeTierOfferUsage::getService)
                .thenComparing(FreeTierOfferUsage::getDescription));
        FreeTierUsageResponse response = new FreeTierUsageResponse(account.getId(),
                account.getProviderAccountId(), Instant.now(), false, usages);
        freeTierCache.put(cloudAccountId, new CachedValue<>(response, Instant.now().plus(CACHE_TTL)));
        return response;
    }

    public synchronized void removeAccount(String accountId) {
        costCache.keySet().removeIf(key -> accountId.equals(key.accountId));
        freeTierCache.remove(accountId);
    }

    private CloudAccount requireAwsAccount(String cloudAccountId) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }
        return account;
    }

    private void validateDateRange(LocalDate startDate, LocalDate endDate) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (startDate == null || endDate == null || endDate.isBefore(startDate)) {
            throw new InvalidCostDateRangeException("End date must be on or after start date");
        }
        if (endDate.isAfter(today)) {
            throw new InvalidCostDateRangeException("End date cannot be in the future");
        }
    }

    private void addGroupCost(Map<CostKey, CostAccumulator> costs, String[] currency, Group group) {
        if (group.keys().size() != 2) {
            throw new AwsCostQueryException("AWS Cost Explorer returned an incomplete service cost group.", null);
        }
        MetricValue value = group.metrics().get(COST_METRIC);
        if (value == null || value.amount() == null || value.unit() == null) {
            throw new AwsCostQueryException("AWS Cost Explorer returned an incomplete service cost value.", null);
        }
        if (currency[0] == null) {
            currency[0] = value.unit();
        } else if (!currency[0].equals(value.unit())) {
            throw new AwsCostQueryException("AWS Cost Explorer returned mixed currencies for one account.", null);
        }

        BigDecimal amount;
        try {
            amount = new BigDecimal(value.amount());
        } catch (NumberFormatException exception) {
            throw new AwsCostQueryException("AWS Cost Explorer returned an invalid service cost amount.", exception);
        }
        CostKey key = new CostKey(group.keys().get(0), group.keys().get(1));
        CostAccumulator accumulator = costs.get(key);
        if (accumulator == null) {
            accumulator = new CostAccumulator(value.unit());
            costs.put(key, accumulator);
        }
        accumulator.amount = accumulator.amount.add(amount);
    }

    private FreeTierOfferUsage toFreeTierOfferUsage(FreeTierUsage usage) {
        return new FreeTierOfferUsage(usage.service(), usage.operation(), usage.usageType(),
                usage.region(), decimal(usage.actualUsageAmount()), decimal(usage.forecastedUsageAmount()),
                decimal(usage.limit()), usage.unit(), usage.description(), usage.freeTierType());
    }

    private BigDecimal decimal(Double value) {
        if (value == null) {
            return null;
        }
        if (!Double.isFinite(value)) {
            throw new AwsFreeTierQueryException("AWS Free Tier returned an invalid usage value.", null);
        }
        return BigDecimal.valueOf(value);
    }

    private <K, V> void removeExpiredEntries(Map<K, CachedValue<V>> cache, Instant now) {
        cache.entrySet().removeIf(entry -> !entry.getValue().isFresh(now));
    }

    private static class CostKey {

        private final String service;
        private final String usageType;

        private CostKey(String service, String usageType) {
            this.service = service == null ? "" : service;
            this.usageType = usageType == null ? "" : usageType;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CostKey)) {
                return false;
            }
            CostKey costKey = (CostKey) other;
            return service.equals(costKey.service) && usageType.equals(costKey.usageType);
        }

        @Override
        public int hashCode() {
            return Objects.hash(service, usageType);
        }
    }

    private static class CostAccumulator {

        private BigDecimal amount = BigDecimal.ZERO;
        private final String currency;

        private CostAccumulator(String currency) {
            this.currency = currency;
        }
    }

    private static class CachedValue<T> {

        private final T value;
        private final Instant expiresAt;

        private CachedValue(T value, Instant expiresAt) {
            this.value = value;
            this.expiresAt = expiresAt;
        }

        private T getValue() {
            return value;
        }

        private boolean isFresh(Instant now) {
            return now.isBefore(expiresAt);
        }
    }

    private static class CostQueryKey {

        private final String accountId;
        private final LocalDate startDate;
        private final LocalDate endDate;

        private CostQueryKey(String accountId, LocalDate startDate, LocalDate endDate) {
            this.accountId = accountId;
            this.startDate = startDate;
            this.endDate = endDate;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CostQueryKey)) {
                return false;
            }
            CostQueryKey that = (CostQueryKey) other;
            return accountId.equals(that.accountId)
                    && startDate.equals(that.startDate)
                    && endDate.equals(that.endDate);
        }

        @Override
        public int hashCode() {
            return Objects.hash(accountId, startDate, endDate);
        }
    }

    public static class CostBreakdownResponse {

        private final String cloudAccountId;
        private final String providerAccountId;
        private final LocalDate startDate;
        private final LocalDate endDate;
        private final Instant retrievedAt;
        private final boolean cached;
        private final boolean estimated;
        private final String currency;
        private final BigDecimal totalCost;
        private final List<CostDetailItem> items;

        private CostBreakdownResponse(String cloudAccountId, String providerAccountId,
                                      LocalDate startDate, LocalDate endDate, Instant retrievedAt,
                                      boolean cached, boolean estimated, String currency,
                                      BigDecimal totalCost, List<CostDetailItem> items) {
            this.cloudAccountId = cloudAccountId;
            this.providerAccountId = providerAccountId;
            this.startDate = startDate;
            this.endDate = endDate;
            this.retrievedAt = retrievedAt;
            this.cached = cached;
            this.estimated = estimated;
            this.currency = currency;
            this.totalCost = totalCost;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }

        private CostBreakdownResponse withCached(boolean cached) {
            return new CostBreakdownResponse(cloudAccountId, providerAccountId, startDate, endDate,
                    retrievedAt, cached, estimated, currency, totalCost, items);
        }

        public String getCloudAccountId() {
            return cloudAccountId;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public String getMetric() {
            return COST_METRIC;
        }

        public LocalDate getStartDate() {
            return startDate;
        }

        public LocalDate getEndDate() {
            return endDate;
        }

        public Instant getRetrievedAt() {
            return retrievedAt;
        }

        public boolean isCached() {
            return cached;
        }

        public boolean isEstimated() {
            return estimated;
        }

        public String getCurrency() {
            return currency;
        }

        public BigDecimal getTotalCost() {
            return totalCost;
        }

        public List<CostDetailItem> getItems() {
            return items;
        }
    }

    public static class CostDetailItem {

        private final String service;
        private final String usageType;
        private final BigDecimal amount;
        private final String currency;

        private CostDetailItem(String service, String usageType, BigDecimal amount, String currency) {
            this.service = service;
            this.usageType = usageType;
            this.amount = amount;
            this.currency = currency;
        }

        public String getService() {
            return service;
        }

        public String getUsageType() {
            return usageType;
        }

        public BigDecimal getAmount() {
            return amount;
        }

        public String getCurrency() {
            return currency;
        }

        public String getChargeStatus() {
            if (amount.signum() > 0) {
                return "CHARGE";
            }
            if (amount.signum() < 0) {
                return "CREDIT_OR_ADJUSTMENT";
            }
            return "ZERO_REPORTED";
        }
    }

    public static class FreeTierUsageResponse {

        private final String cloudAccountId;
        private final String providerAccountId;
        private final Instant retrievedAt;
        private final boolean cached;
        private final List<FreeTierOfferUsage> usages;

        private FreeTierUsageResponse(String cloudAccountId, String providerAccountId,
                                      Instant retrievedAt, boolean cached, List<FreeTierOfferUsage> usages) {
            this.cloudAccountId = cloudAccountId;
            this.providerAccountId = providerAccountId;
            this.retrievedAt = retrievedAt;
            this.cached = cached;
            this.usages = Collections.unmodifiableList(new ArrayList<>(usages));
        }

        private FreeTierUsageResponse withCached(boolean cached) {
            return new FreeTierUsageResponse(cloudAccountId, providerAccountId, retrievedAt, cached, usages);
        }

        public String getCloudAccountId() {
            return cloudAccountId;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public Instant getRetrievedAt() {
            return retrievedAt;
        }

        public boolean isCached() {
            return cached;
        }

        public List<FreeTierOfferUsage> getUsages() {
            return usages;
        }
    }

    public static class FreeTierOfferUsage {

        private final String service;
        private final String operation;
        private final String usageType;
        private final String region;
        private final BigDecimal actualUsageAmount;
        private final BigDecimal forecastedUsageAmount;
        private final BigDecimal limit;
        private final String unit;
        private final String description;
        private final String freeTierType;

        private FreeTierOfferUsage(String service, String operation, String usageType, String region,
                                   BigDecimal actualUsageAmount, BigDecimal forecastedUsageAmount,
                                   BigDecimal limit, String unit, String description, String freeTierType) {
            this.service = service;
            this.operation = operation;
            this.usageType = usageType;
            this.region = region;
            this.actualUsageAmount = actualUsageAmount;
            this.forecastedUsageAmount = forecastedUsageAmount;
            this.limit = limit;
            this.unit = unit;
            this.description = description;
            this.freeTierType = freeTierType;
        }

        public String getService() {
            return service;
        }

        public String getOperation() {
            return operation;
        }

        public String getUsageType() {
            return usageType;
        }

        public String getRegion() {
            return region;
        }

        public BigDecimal getActualUsageAmount() {
            return actualUsageAmount;
        }

        public BigDecimal getForecastedUsageAmount() {
            return forecastedUsageAmount;
        }

        public BigDecimal getLimit() {
            return limit;
        }

        public String getUnit() {
            return unit;
        }

        public String getDescription() {
            return description;
        }

        public String getFreeTierType() {
            return freeTierType;
        }
    }
}
