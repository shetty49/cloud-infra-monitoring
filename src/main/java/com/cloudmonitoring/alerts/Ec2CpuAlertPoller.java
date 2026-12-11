package com.cloudmonitoring.alerts;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.AwsConnectionCheckException;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountIdentityMismatchException;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.CloudWatchException;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.GetMetricDataRequest;
import software.amazon.awssdk.services.cloudwatch.model.GetMetricDataResponse;
import software.amazon.awssdk.services.cloudwatch.model.Metric;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataQuery;
import software.amazon.awssdk.services.cloudwatch.model.MetricDataResult;
import software.amazon.awssdk.services.cloudwatch.model.MetricStat;
import software.amazon.awssdk.services.cloudwatch.model.ScanBy;
import software.amazon.awssdk.services.cloudwatch.model.StatusCode;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceStateName;
import software.amazon.awssdk.services.ec2.model.Reservation;

@Component
@ConditionalOnProperty(name = "cloud-monitoring.alerts.cpu-polling-enabled",
        havingValue = "true", matchIfMissing = true)
public class Ec2CpuAlertPoller {

    private static final Logger LOGGER = LoggerFactory.getLogger(Ec2CpuAlertPoller.class);
    private static final int METRIC_BATCH_SIZE = 100;
    private static final int METRIC_PERIOD_SECONDS = 300;
    private static final int REQUIRED_PERIODS = 2;
    private static final Duration METRIC_LOOKBACK = Duration.ofMinutes(20);
    private static final Duration METRIC_DELAY = Duration.ofMinutes(5);
    private static final Duration MAX_WINDOW = Duration.ofMinutes(15);

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;
    private final AlertService alertService;
    private final String defaultRegion;
    private final Map<String, Set<String>> instanceInventoryByRegion = new ConcurrentHashMap<>();

    public Ec2CpuAlertPoller(CloudAccountService cloudAccountService,
                             AwsAccountRoleService awsAccountRoleService,
                             AlertService alertService,
                             @Value("${cloud-monitoring.aws.region:us-east-1}") String defaultRegion) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
        this.alertService = alertService;
        this.defaultRegion = defaultRegion;
    }

    @Scheduled(fixedDelayString = "${cloud-monitoring.alerts.cpu-poll-interval-ms:300000}",
            initialDelayString = "${cloud-monitoring.alerts.cpu-initial-delay-ms:60000}")
    public synchronized void refresh() {
        List<String> warnings = new ArrayList<>();
        try {
            for (CloudAccount account : cloudAccountService.findAll()) {
                if (account.getProvider() == CloudProvider.AWS) {
                    pollAccount(account, warnings);
                }
            }
        } finally {
            alertService.setMonitoringWarnings(warnings);
        }
    }

    public synchronized void removeAccount(String accountId) {
        instanceInventoryByRegion.keySet().removeIf(key -> key.startsWith(accountId + ":"));
    }

    private void pollAccount(CloudAccount account, List<String> warnings) {
        AlertService.AlertRuleSettings rules =
                alertService.getRuleSettings(account.getId(), account.getName());
        if (!rules.isCpuEnabled()) {
            return;
        }

        try (AwsAccountRoleService.MonitoringSession session =
                     awsAccountRoleService.openMonitoringSession(account)) {
            List<String> regions = discoverRegions(account, session, warnings);
            for (String regionName : regions) {
                pollRegion(account, session, regionName, rules, warnings);
            }
        } catch (AwsConnectionCheckException | CloudAccountIdentityMismatchException exception) {
            warnings.add(account.getName() + " (" + account.getProviderAccountId()
                    + "): EC2 CPU monitoring could not assume the account role.");
            LOGGER.warn("Could not establish an AWS monitoring session for CPU alerts on account {}.",
                    account.getProviderAccountId(), exception);
        }
    }

    private List<String> discoverRegions(CloudAccount account,
                                         AwsAccountRoleService.MonitoringSession session,
                                         List<String> warnings) {
        try (Ec2Client client = session.createEc2Client(Region.of(defaultRegion))) {
            List<String> regions = client.describeRegions().regions().stream()
                    .map(software.amazon.awssdk.services.ec2.model.Region::regionName)
                    .filter(region -> region != null && !region.trim().isEmpty())
                    .distinct()
                    .collect(Collectors.toList());
            if (!regions.isEmpty()) {
                return regions;
            }
            warnings.add(account.getName() + " (" + account.getProviderAccountId()
                    + "): AWS returned no enabled Regions for CPU monitoring.");
        } catch (Ec2Exception | SdkClientException exception) {
            warnings.add(account.getName() + " (" + account.getProviderAccountId()
                    + "): EC2 CPU monitoring could not discover enabled Regions; "
                    + "checking " + defaultRegion + " only.");
            LOGGER.warn("Could not discover AWS Regions for CPU alerts on account {}.",
                    account.getProviderAccountId(), exception);
        }
        return Collections.singletonList(defaultRegion);
    }

    private void pollRegion(CloudAccount account, AwsAccountRoleService.MonitoringSession session,
                            String regionName, AlertService.AlertRuleSettings rules,
                            List<String> warnings) {
        List<Instance> instances = new ArrayList<>();
        try (Ec2Client client = session.createEc2Client(Region.of(regionName))) {
            String nextToken = null;
            do {
                DescribeInstancesRequest.Builder request = DescribeInstancesRequest.builder();
                if (nextToken != null) {
                    request.nextToken(nextToken);
                }
                DescribeInstancesResponse response = client.describeInstances(request.build());
                for (Reservation reservation : response.reservations()) {
                    instances.addAll(reservation.instances());
                }
                nextToken = response.nextToken();
            } while (nextToken != null);
        } catch (Ec2Exception | SdkClientException exception) {
            warnings.add(account.getName() + " (" + account.getProviderAccountId() + "), " + regionName
                    + ": EC2 CPU monitoring could not list instances. Check ec2:DescribeInstances.");
            LOGGER.warn("Could not list EC2 instances for CPU alerts in account {} and Region {}.",
                    account.getProviderAccountId(), regionName, exception);
            return;
        }

        Set<String> currentInstanceIds = instances.stream()
                .map(Instance::instanceId)
                .filter(instanceId -> instanceId != null)
                .collect(Collectors.toSet());
        String inventoryKey = account.getId() + ":" + regionName;
        Set<String> previousInstanceIds = instanceInventoryByRegion.put(
                inventoryKey, Collections.unmodifiableSet(new HashSet<>(currentInstanceIds)));
        if (previousInstanceIds != null) {
            previousInstanceIds.stream()
                    .filter(instanceId -> !currentInstanceIds.contains(instanceId))
                    .forEach(instanceId -> alertService.resolveCpuAlert(
                            account.getId(), regionName, instanceId));
        }

        List<Instance> runningInstances = new ArrayList<>();
        for (Instance instance : instances) {
            String instanceId = instance.instanceId();
            if (instanceId == null) {
                continue;
            }
            if (instance.state() != null && instance.state().name() == InstanceStateName.RUNNING) {
                runningInstances.add(instance);
            } else {
                alertService.resolveCpuAlert(account.getId(), regionName, instanceId);
            }
        }

        try (CloudWatchClient client = session.createCloudWatchClient(Region.of(regionName))) {
            Instant now = Instant.now();
            Instant startTime = now.minus(METRIC_LOOKBACK);
            Instant endTime = now.minus(METRIC_DELAY);
            for (int start = 0; start < runningInstances.size(); start += METRIC_BATCH_SIZE) {
                int end = Math.min(start + METRIC_BATCH_SIZE, runningInstances.size());
                pollMetricBatch(client, account, regionName, rules,
                        runningInstances.subList(start, end), startTime, endTime, now);
            }
        } catch (CloudWatchException | SdkClientException exception) {
            warnings.add(account.getName() + " (" + account.getProviderAccountId() + "), " + regionName
                    + ": EC2 CPU metrics are unavailable. Check cloudwatch:GetMetricData.");
            LOGGER.warn("Could not query EC2 CPU metrics for account {} and Region {}.",
                    account.getProviderAccountId(), regionName, exception);
        }
    }

    private void pollMetricBatch(CloudWatchClient client, CloudAccount account, String regionName,
                                 AlertService.AlertRuleSettings rules, List<Instance> instances,
                                 Instant startTime, Instant endTime, Instant now) {
        List<MetricDataQuery> queries = new ArrayList<>();
        Map<String, Instance> instancesByQueryId = new HashMap<>();
        for (int index = 0; index < instances.size(); index++) {
            Instance instance = instances.get(index);
            String queryId = "cpu" + index;
            instancesByQueryId.put(queryId, instance);
            Metric metric = Metric.builder()
                    .namespace("AWS/EC2")
                    .metricName("CPUUtilization")
                    .dimensions(Dimension.builder().name("InstanceId").value(instance.instanceId()).build())
                    .build();
            MetricStat metricStat = MetricStat.builder()
                    .metric(metric)
                    .period(METRIC_PERIOD_SECONDS)
                    .stat("Average")
                    .build();
            queries.add(MetricDataQuery.builder()
                    .id(queryId)
                    .metricStat(metricStat)
                    .returnData(true)
                    .build());
        }

        Map<String, List<MetricPoint>> pointsByQueryId = new HashMap<>();
        Map<String, StatusCode> statusByQueryId = new HashMap<>();
        String nextToken = null;
        do {
            GetMetricDataRequest.Builder request = GetMetricDataRequest.builder()
                    .metricDataQueries(queries)
                    .startTime(startTime)
                    .endTime(endTime)
                    .scanBy(ScanBy.TIMESTAMP_ASCENDING);
            if (nextToken != null) {
                request.nextToken(nextToken);
            }
            GetMetricDataResponse response = client.getMetricData(request.build());
            for (MetricDataResult result : response.metricDataResults()) {
                statusByQueryId.put(result.id(), result.statusCode());
                List<MetricPoint> points = pointsByQueryId.computeIfAbsent(
                        result.id(), key -> new ArrayList<>());
                for (int index = 0; index < result.timestamps().size() && index < result.values().size(); index++) {
                    points.add(new MetricPoint(result.timestamps().get(index), result.values().get(index)));
                }
            }
            nextToken = response.nextToken();
        } while (nextToken != null);

        for (Map.Entry<String, Instance> entry : instancesByQueryId.entrySet()) {
            List<MetricPoint> points = pointsByQueryId.get(entry.getKey());
            if (points == null || statusByQueryId.get(entry.getKey()) != StatusCode.COMPLETE) {
                continue;
            }
            CpuEvaluation evaluation = evaluate(points, now, rules.getCpuThresholdPercent());
            if (evaluation == null) {
                continue;
            }
            Instance instance = entry.getValue();
            String instanceName = instance.tags().stream()
                    .filter(tag -> "Name".equals(tag.key()))
                    .map(software.amazon.awssdk.services.ec2.model.Tag::value)
                    .findFirst().orElse(null);
            alertService.evaluateCpuCondition(account.getId(), account.getName(), regionName,
                    instance.instanceId(), instanceName, rules.getCpuThresholdPercent(),
                    evaluation.getAverage(), evaluation.isThresholdExceeded());
        }
    }

    CpuEvaluation evaluate(List<MetricPoint> points, Instant now, double thresholdPercent) {
        List<MetricPoint> ordered = points.stream()
                .filter(point -> point.getTimestamp() != null && !point.getTimestamp().isAfter(now.minus(METRIC_DELAY)))
                .sorted(Comparator.comparing(MetricPoint::getTimestamp))
                .collect(Collectors.toList());
        if (ordered.size() < REQUIRED_PERIODS) {
            return null;
        }

        List<MetricPoint> latestPoints = ordered.subList(
                ordered.size() - REQUIRED_PERIODS, ordered.size());
        if (latestPoints.get(0).getTimestamp().isBefore(now.minus(MAX_WINDOW))) {
            return null;
        }
        for (int index = 1; index < latestPoints.size(); index++) {
            if (Duration.between(latestPoints.get(index - 1).getTimestamp(),
                    latestPoints.get(index).getTimestamp()).getSeconds() > METRIC_PERIOD_SECONDS + 60) {
                return null;
            }
        }

        double sum = 0.0;
        boolean exceeded = true;
        for (MetricPoint point : latestPoints) {
            sum += point.getValue();
            exceeded &= point.getValue() >= thresholdPercent;
        }
        return new CpuEvaluation(sum / REQUIRED_PERIODS, exceeded);
    }

    static class MetricPoint {

        private final Instant timestamp;
        private final double value;

        MetricPoint(Instant timestamp, double value) {
            this.timestamp = timestamp;
            this.value = value;
        }

        Instant getTimestamp() {
            return timestamp;
        }

        double getValue() {
            return value;
        }
    }

    static class CpuEvaluation {

        private final double average;
        private final boolean thresholdExceeded;

        private CpuEvaluation(double average, boolean thresholdExceeded) {
            this.average = average;
            this.thresholdExceeded = thresholdExceeded;
        }

        double getAverage() {
            return average;
        }

        boolean isThresholdExceeded() {
            return thresholdExceeded;
        }
    }
}
