package com.cloudmonitoring.inventory;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.resourceexplorer2.model.ResourceExplorer2Exception;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchRequest;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchResponse;

@Service
public class ResourceInventoryService {

    private static final int PAGE_SIZE = 1000;
    private static final int RESULT_LIMIT = 1000;
    private static final int MAX_QUERY_LENGTH = 1280;
    private static final Duration CACHE_TTL = Duration.ofMinutes(15);

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final String resourceExplorerRegion;
    private final Map<QueryKey, CachedInventory> cache = new ConcurrentHashMap<>();

    public ResourceInventoryService(CloudAccountService cloudAccountService,
                                    AwsAccountRoleService awsAccountRoleService,
                                    @Value("${cloud-monitoring.aws.resource-explorer.region:${cloud-monitoring.aws.region:us-east-1}}")
                                            String resourceExplorerRegion) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
        this.resourceExplorerRegion = resourceExplorerRegion;
    }

    public synchronized ResourceInventoryResponse search(String cloudAccountId, String query, boolean forceRefresh) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }

        String normalizedQuery = normalizeQuery(query);
        QueryKey key = new QueryKey(cloudAccountId, normalizedQuery);
        Instant now = Instant.now();
        cache.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().expiresAt));
        CachedInventory cached = cache.get(key);
        if (!forceRefresh && cached != null) {
            return cached.response.withCached(true);
        }

        List<ResourceItem> resources = new ArrayList<>();
        Long totalResources = null;
        Boolean countComplete = null;
        String viewArn = null;
        String nextToken = null;
        try (AwsAccountRoleService.ResourceExplorerSession session =
                     awsAccountRoleService.openResourceExplorerSession(account)) {
            do {
                int remaining = RESULT_LIMIT - resources.size();
                SearchRequest.Builder request = SearchRequest.builder()
                        .queryString(normalizedQuery)
                        .maxResults(Math.min(PAGE_SIZE, remaining));
                if (nextToken != null) {
                    request.nextToken(nextToken);
                }

                SearchResponse response = session.getClient().search(request.build());
                if (response.count() != null) {
                    totalResources = response.count().totalResources();
                    countComplete = response.count().complete();
                }
                if (viewArn == null) {
                    viewArn = response.viewArn();
                }
                for (software.amazon.awssdk.services.resourceexplorer2.model.Resource resource
                        : response.resources()) {
                    if (resources.size() == RESULT_LIMIT) {
                        break;
                    }
                    resources.add(new ResourceItem(resource.arn(), resource.service(),
                            resource.resourceType(), resource.region(), resource.owningAccountId(),
                            resource.lastReportedAt()));
                }
                nextToken = response.nextToken();
            } while (nextToken != null && !nextToken.isEmpty() && resources.size() < RESULT_LIMIT);
        } catch (ResourceExplorer2Exception exception) {
            throw translateResourceExplorerFailure(exception);
        } catch (SdkClientException exception) {
            throw new ResourceInventoryQueryException(
                    "Could not resolve AWS credentials or reach Resource Explorer. Check the AWS profile and target role.",
                    exception);
        }

        boolean truncated = nextToken != null && !nextToken.isEmpty()
                || totalResources != null && totalResources > resources.size();
        ResourceInventoryResponse response = new ResourceInventoryResponse(
                account.getId(), account.getProviderAccountId(), normalizedQuery, resourceExplorerRegion,
                Instant.now(), false, totalResources, countComplete, truncated, viewArn, resources);
        cache.put(key, new CachedInventory(response, Instant.now().plus(CACHE_TTL)));
        return response;
    }

    public synchronized void removeAccount(String accountId) {
        cache.keySet().removeIf(key -> accountId.equals(key.accountId));
    }

    private String normalizeQuery(String query) {
        String normalized = query == null ? "" : query.trim();
        if (normalized.isEmpty()) {
            normalized = "*";
        }
        if (normalized.length() > MAX_QUERY_LENGTH) {
            throw new InvalidResourceSearchException(
                    "Resource Explorer search query cannot exceed " + MAX_QUERY_LENGTH + " characters.");
        }
        return normalized;
    }

    private ResourceInventoryQueryException translateResourceExplorerFailure(
            ResourceExplorer2Exception exception) {
        if (exception.statusCode() == 401 || exception.statusCode() == 403) {
            return new ResourceInventoryQueryException(
                    "Resource Explorer search was denied. Grant resource-explorer-2:Search for the account's default view.",
                    exception);
        }
        if (exception.statusCode() == 404) {
            return new ResourceInventoryQueryException(
                    "Resource Explorer has no usable default view in " + resourceExplorerRegion
                            + ". Enable Resource Explorer and configure a view in its aggregator Region.",
                    exception);
        }
        return new ResourceInventoryQueryException(
                "AWS Resource Explorer could not return the inventory. Check the account's Resource Explorer setup.",
                exception);
    }

    private static class QueryKey {

        private final String accountId;
        private final String query;

        private QueryKey(String accountId, String query) {
            this.accountId = accountId;
            this.query = query;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof QueryKey)) {
                return false;
            }
            QueryKey that = (QueryKey) other;
            return accountId.equals(that.accountId) && query.equals(that.query);
        }

        @Override
        public int hashCode() {
            return Objects.hash(accountId, query);
        }
    }

    private static class CachedInventory {

        private final ResourceInventoryResponse response;
        private final Instant expiresAt;

        private CachedInventory(ResourceInventoryResponse response, Instant expiresAt) {
            this.response = response;
            this.expiresAt = expiresAt;
        }
    }

    public static class ResourceInventoryResponse {

        private final String cloudAccountId;
        private final String providerAccountId;
        private final String query;
        private final String searchRegion;
        private final Instant retrievedAt;
        private final boolean cached;
        private final Long totalResources;
        private final Boolean countComplete;
        private final boolean truncated;
        private final String viewArn;
        private final List<ResourceItem> resources;

        private ResourceInventoryResponse(String cloudAccountId, String providerAccountId, String query,
                                          String searchRegion, Instant retrievedAt, boolean cached,
                                          Long totalResources, Boolean countComplete, boolean truncated,
                                          String viewArn, List<ResourceItem> resources) {
            this.cloudAccountId = cloudAccountId;
            this.providerAccountId = providerAccountId;
            this.query = query;
            this.searchRegion = searchRegion;
            this.retrievedAt = retrievedAt;
            this.cached = cached;
            this.totalResources = totalResources;
            this.countComplete = countComplete;
            this.truncated = truncated;
            this.viewArn = viewArn;
            this.resources = Collections.unmodifiableList(new ArrayList<>(resources));
        }

        private ResourceInventoryResponse withCached(boolean cached) {
            return new ResourceInventoryResponse(cloudAccountId, providerAccountId, query, searchRegion,
                    retrievedAt, cached, totalResources, countComplete, truncated, viewArn, resources);
        }

        public String getCloudAccountId() {
            return cloudAccountId;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public String getQuery() {
            return query;
        }

        public String getSearchRegion() {
            return searchRegion;
        }

        public Instant getRetrievedAt() {
            return retrievedAt;
        }

        public boolean isCached() {
            return cached;
        }

        public Long getTotalResources() {
            return totalResources;
        }

        public Boolean getCountComplete() {
            return countComplete;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public String getViewArn() {
            return viewArn;
        }

        public List<ResourceItem> getResources() {
            return resources;
        }
    }

    public static class ResourceItem {

        private final String arn;
        private final String service;
        private final String resourceType;
        private final String region;
        private final String owningAccountId;
        private final Instant lastReportedAt;

        private ResourceItem(String arn, String service, String resourceType, String region,
                             String owningAccountId, Instant lastReportedAt) {
            this.arn = arn;
            this.service = service;
            this.resourceType = resourceType;
            this.region = region;
            this.owningAccountId = owningAccountId;
            this.lastReportedAt = lastReportedAt;
        }

        public String getArn() {
            return arn;
        }

        public String getService() {
            return service;
        }

        public String getResourceType() {
            return resourceType;
        }

        public String getRegion() {
            return region;
        }

        public String getOwningAccountId() {
            return owningAccountId;
        }

        public Instant getLastReportedAt() {
            return lastReportedAt;
        }
    }
}
