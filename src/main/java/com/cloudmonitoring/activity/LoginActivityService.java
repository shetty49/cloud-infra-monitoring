package com.cloudmonitoring.activity;

import com.cloudmonitoring.alerts.AlertService;
import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.AwsConnectionCheckException;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountIdentityMismatchException;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.CloudTrailException;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupAttribute;
import software.amazon.awssdk.services.cloudtrail.model.LookupAttributeKey;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

@Service
public class LoginActivityService {

    private static final Logger LOGGER = LoggerFactory.getLogger(LoginActivityService.class);
    private static final Duration EVENT_HISTORY_RETENTION = Duration.ofDays(90);
    private static final Duration RESCAN_OVERLAP = Duration.ofMinutes(15);
    private static final int MAX_RESULTS_PER_REQUEST = 50;

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final CloudTrailLoginEventMapper eventMapper;
    private final AlertService alertService;
    private final String defaultRegion;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final Map<String, LoginActivityEvent> eventsById = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastScannedByAccountRegion = new ConcurrentHashMap<>();
    private final Map<String, BackfillState> historyByAccountRegion = new ConcurrentHashMap<>();

    private volatile Instant lastUpdated;
    private volatile List<String> warnings = Collections.emptyList();

    public LoginActivityService(CloudAccountService cloudAccountService,
                                AwsAccountRoleService awsAccountRoleService,
                                CloudTrailLoginEventMapper eventMapper,
                                AlertService alertService,
                                @Value("${cloud-monitoring.aws.region:us-east-1}") String defaultRegion) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
        this.eventMapper = eventMapper;
        this.alertService = alertService;
        this.defaultRegion = defaultRegion;
    }

    public void refresh() {
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }

        try {
            synchronized (this) {
                List<String> refreshWarnings = new ArrayList<>();
                Instant refreshTime = Instant.now();
                for (CloudAccount account : cloudAccountService.findAll()) {
                    if (account.getProvider() == CloudProvider.AWS) {
                        synchronizeAccount(account, refreshTime, refreshWarnings);
                    }
                }
                removeExpiredEvents(refreshTime);
                warnings = Collections.unmodifiableList(refreshWarnings);
                lastUpdated = refreshTime;
            }
        } finally {
            refreshing.set(false);
        }
    }

    public synchronized void removeAccount(String accountId, String providerAccountId, String accountName) {
        eventsById.values().removeIf(event -> providerAccountId.equals(event.getAccountId()));
        lastScannedByAccountRegion.keySet().removeIf(key -> key.startsWith(accountId + ":"));
        historyByAccountRegion.keySet().removeIf(key -> key.startsWith(accountId + ":"));
        warnings = warnings.stream()
                .filter(warning -> !warning.startsWith(accountName + " (" + providerAccountId + ")"))
                .collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    public LoginActivitySnapshot latest(int limit) {
        return latest(limit, "all", true);
    }

    public LoginActivitySnapshot latest(int limit, String view, boolean includeAppEvents) {
        if (limit < 1 || limit > 500) {
            throw new InvalidLoginActivityLimitException("Login activity limit must be between 1 and 500");
        }
        List<LoginActivityEvent> events = eventsById.values().stream()
                .filter(event -> includeAppEvents || !"Cloud Monitoring app".equals(event.getOrigin()))
                .filter(event -> "all".equals(view)
                        || "sign-ins".equals(view) && "Sign-ins".equals(event.getCategory())
                        || "admin".equals(view) && !"Sign-ins".equals(event.getCategory()))
                .sorted(Comparator.comparing(LoginActivityEvent::getEventTime).reversed())
                .limit(limit)
                .collect(Collectors.toList());
        boolean historyPending = historyByAccountRegion.values().stream()
                .anyMatch(state -> !state.complete || !state.adminComplete);
        return new LoginActivitySnapshot(events, lastUpdated, refreshing.get(), historyPending, warnings);
    }

    private void synchronizeAccount(CloudAccount account, Instant refreshTime, List<String> refreshWarnings) {
        try (AwsAccountRoleService.MonitoringSession session =
                     awsAccountRoleService.openMonitoringSession(account)) {
            List<String> regions = discoverRegions(account, session, refreshWarnings);
            for (String regionName : regions) {
                String scanKey = account.getId() + ":" + regionName;
                Instant earliest = refreshTime.minus(EVENT_HISTORY_RETENTION);
                Instant previousScan = lastScannedByAccountRegion.get(scanKey);
                Instant startTime = previousScan == null
                        ? refreshTime.minus(RESCAN_OVERLAP) : previousScan.minus(RESCAN_OVERLAP);
                if (startTime.isBefore(earliest)) {
                    startTime = earliest;
                }

                try (CloudTrailClient client = session.createCloudTrailClient(Region.of(regionName))) {
                    lookupEvents(client, account, regionName, startTime, refreshTime,
                            null, 0, false, refreshTime.minus(RESCAN_OVERLAP), refreshWarnings);
                    lastScannedByAccountRegion.put(scanKey, refreshTime);
                    BackfillState history = historyByAccountRegion.computeIfAbsent(scanKey,
                            key -> new BackfillState(earliest, refreshTime.minus(RESCAN_OVERLAP)));
                    if (!history.adminComplete) {
                        history.adminNextToken = lookupEvents(client, account, regionName, history.startTime,
                                history.endTime, history.adminNextToken, 1, true, refreshTime, refreshWarnings);
                        history.adminComplete = history.adminNextToken == null;
                    }
                    if (!history.complete) {
                        history.nextToken = lookupEvents(client, account, regionName, history.startTime,
                                history.endTime, history.nextToken, 1, false, refreshTime, refreshWarnings);
                        history.complete = history.nextToken == null;
                    }
                } catch (CloudTrailException | SdkClientException exception) {
                    refreshWarnings.add(cloudTrailWarning(account, regionName, exception));
                    LOGGER.warn("Could not read CloudTrail activity events for account {} in {}.",
                            account.getProviderAccountId(), regionName, exception);
                }
            }
        } catch (AwsConnectionCheckException | CloudAccountIdentityMismatchException exception) {
            String warning = account.getName() + " (" + account.getProviderAccountId()
                    + "): " + exception.getMessage();
            refreshWarnings.add(warning);
            LOGGER.warn("Could not establish an AWS monitoring session for account {}.",
                    account.getProviderAccountId(), exception);
        }
    }

    private List<String> discoverRegions(CloudAccount account,
                                        AwsAccountRoleService.MonitoringSession session,
                                        List<String> refreshWarnings) {
        try (Ec2Client client = session.createEc2Client(Region.of(defaultRegion))) {
            List<String> regions = client.describeRegions().regions().stream()
                    .map(software.amazon.awssdk.services.ec2.model.Region::regionName)
                    .filter(region -> region != null && !region.trim().isEmpty())
                    .distinct()
                    .collect(Collectors.toList());
            if (!regions.isEmpty()) {
                return regions;
            }
            refreshWarnings.add(account.getName() + " (" + account.getProviderAccountId()
                    + "): AWS returned no enabled regions; checking "
                    + defaultRegion + " only.");
        } catch (Ec2Exception | SdkClientException exception) {
            String errorCode = exception instanceof Ec2Exception
                    && ((Ec2Exception) exception).awsErrorDetails() != null
                    ? ((Ec2Exception) exception).awsErrorDetails().errorCode()
                    : exception.getClass().getSimpleName();
            refreshWarnings.add(account.getName() + " (" + account.getProviderAccountId()
                    + "): Could not discover enabled AWS regions ("
                    + errorCode + "); checking " + defaultRegion
                    + " only. Grant ec2:DescribeRegions for full regional coverage.");
            LOGGER.warn("Could not discover AWS regions for account {}.",
                    account.getProviderAccountId(), exception);
        }
        return Collections.singletonList(defaultRegion);
    }

    private String lookupEvents(CloudTrailClient client, CloudAccount account, String region,
                                Instant startTime, Instant endTime, String nextToken, int maxPages,
                                boolean adminOnly,
                                Instant alertCutoff, List<String> refreshWarnings) {
        int pages = 0;
        do {
            LookupEventsRequest.Builder request = LookupEventsRequest.builder()
                    .startTime(startTime)
                    .endTime(endTime)
                    .maxResults(MAX_RESULTS_PER_REQUEST);
            if (adminOnly) {
                request.lookupAttributes(LookupAttribute.builder()
                        .attributeKey(LookupAttributeKey.READ_ONLY).attributeValue("false").build());
            }
            if (nextToken != null) {
                request.nextToken(nextToken);
            }
            LookupEventsResponse response = client.lookupEvents(request.build());
            for (Event event : response.events()) {
                try {
                    if (!eventMapper.supportsEvent(event)) {
                        continue;
                    }
                    LoginActivityEvent activityEvent = eventMapper.map(
                            account.getProviderAccountId(), account.getName(), region, event);
                    if ("AWSService".equalsIgnoreCase(activityEvent.getIdentityType())) {
                        continue;
                    }
                    LoginActivityEvent previous = eventsById.put(activityEvent.getId(), activityEvent);
                    if (previous == null
                            && !activityEvent.getEventTime().isBefore(alertCutoff)) {
                        alertService.evaluateActivityEvent(activityEvent, account.getId());
                    }
                } catch (JsonProcessingException | IllegalArgumentException exception) {
                    refreshWarnings.add(account.getName() + " (" + account.getProviderAccountId()
                            + "): Could not parse a CloudTrail activity event in "
                            + region + ".");
                    LOGGER.warn("Could not parse a CloudTrail activity event for account {} in {}.",
                            account.getProviderAccountId(), region, exception);
                }
            }
            nextToken = response.nextToken();
            pages++;
        } while (nextToken != null && (maxPages == 0 || pages < maxPages));
        return nextToken;
    }

    private String cloudTrailWarning(CloudAccount account, String region, RuntimeException exception) {
        String errorCode = exception instanceof CloudTrailException
                && ((CloudTrailException) exception).awsErrorDetails() != null
                ? ((CloudTrailException) exception).awsErrorDetails().errorCode()
                : exception.getClass().getSimpleName();
        return account.getName() + " (" + account.getProviderAccountId()
                + "), " + region + ": CloudTrail LookupEvents failed (" + errorCode
                + "). Check cloudtrail:LookupEvents access for activity events.";
    }

    private void removeExpiredEvents(Instant now) {
        Instant earliest = now.minus(EVENT_HISTORY_RETENTION);
        eventsById.entrySet().removeIf(entry -> entry.getValue().getEventTime().isBefore(earliest));
    }

    private static class BackfillState {
        private final Instant startTime;
        private final Instant endTime;
        private volatile String nextToken;
        private volatile boolean complete;
        private volatile String adminNextToken;
        private volatile boolean adminComplete;

        private BackfillState(Instant startTime, Instant endTime) {
            this.startTime = startTime;
            this.endTime = endTime;
        }
    }

    public static class LoginActivitySnapshot {

        private final List<LoginActivityEvent> events;
        private final Instant lastUpdated;
        private final boolean refreshing;
        private final boolean historyPending;
        private final List<String> warnings;

        private LoginActivitySnapshot(List<LoginActivityEvent> events, Instant lastUpdated,
                                      boolean refreshing, boolean historyPending, List<String> warnings) {
            this.events = events;
            this.lastUpdated = lastUpdated;
            this.refreshing = refreshing;
            this.historyPending = historyPending;
            this.warnings = warnings;
        }

        public List<LoginActivityEvent> getEvents() {
            return events;
        }

        public Instant getLastUpdated() {
            return lastUpdated;
        }

        public boolean isRefreshing() {
            return refreshing;
        }

        public boolean isHistoryPending() {
            return historyPending;
        }

        public List<String> getWarnings() {
            return warnings;
        }
    }
}
