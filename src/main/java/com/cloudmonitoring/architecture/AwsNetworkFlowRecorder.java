package com.cloudmonitoring.architecture;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class AwsNetworkFlowRecorder {

    private static final Logger LOGGER = LoggerFactory.getLogger(AwsNetworkFlowRecorder.class);
    private static final Duration DNS_CACHE_TTL = Duration.ofMinutes(5);
    private static final int MAX_RECORDED_OPERATIONS = 20;

    private final ConcurrentMap<String, MutableEndpoint> endpoints = new ConcurrentHashMap<>();
    private final Set<String> removedAccountIds = ConcurrentHashMap.newKeySet();
    // AWS clients are synchronous; the session scope tags requests on their calling thread.
    private final ThreadLocal<String> activeAccountId = new ThreadLocal<>();

    public AccountScope forAccount(String accountId) {
        if (accountId == null || accountId.trim().isEmpty()) {
            throw new IllegalArgumentException("A local cloud account ID is required for network observations.");
        }
        String previousAccountId = activeAccountId.get();
        activeAccountId.set(accountId);
        return new AccountScope(this, previousAccountId);
    }

    public synchronized String recordAttempt(String serviceName, String operationName, URI endpointUri) {
        if (endpointUri == null || endpointUri.getHost() == null
                || endpointUri.getHost().trim().isEmpty()) {
            LOGGER.warn("Could not record an AWS request because its endpoint URI has no host.");
            return null;
        }

        String scheme = endpointUri.getScheme() == null
                ? "unknown" : endpointUri.getScheme().toLowerCase(java.util.Locale.ROOT);
        int port = endpointUri.getPort();
        if (port < 0) {
            port = "https".equals(scheme) ? 443 : "http".equals(scheme) ? 80 : -1;
        }
        String service = nonBlank(serviceName, "Unknown AWS service");
        String operation = nonBlank(operationName, "Unknown operation");
        String host = endpointUri.getHost().toLowerCase(java.util.Locale.ROOT);
        String accountId = activeAccountId.get();
        if (accountId != null && removedAccountIds.contains(accountId)) {
            return null;
        }
        String key = (accountId == null ? "unscoped" : accountId)
                + "|" + service + "|" + scheme + "|" + host + "|" + port;
        final int endpointPort = port;
        MutableEndpoint endpoint = endpoints.computeIfAbsent(key,
                ignored -> new MutableEndpoint(accountId, service, scheme, host, endpointPort));
        endpoint.recordAttempt(operation);
        return key;
    }

    public synchronized void removeAccount(String accountId) {
        removedAccountIds.add(accountId);
        endpoints.values().removeIf(endpoint -> accountId.equals(endpoint.accountId));
    }

    public void recordSuccess(String endpointKey, Integer httpStatus) {
        MutableEndpoint endpoint = endpointKey == null ? null : endpoints.get(endpointKey);
        if (endpoint != null) {
            endpoint.recordSuccess(httpStatus);
        }
    }

    public void recordFailure(String endpointKey, Integer httpStatus, String exceptionType) {
        MutableEndpoint endpoint = endpointKey == null ? null : endpoints.get(endpointKey);
        if (endpoint != null) {
            endpoint.recordFailure(httpStatus, exceptionType);
        }
    }

    public NetworkSnapshot snapshot(String accountId, String accountName, String provider,
                                    String bindAddress, int listenPort, boolean refreshDns) {
        List<EndpointSnapshot> observedEndpoints = endpoints.values().stream()
                .filter(endpoint -> accountId.equals(endpoint.accountId))
                .map(endpoint -> endpoint.snapshot(refreshDns))
                .sorted(Comparator.comparing(EndpointSnapshot::getService)
                        .thenComparing(EndpointSnapshot::getHost)
                        .thenComparingInt(EndpointSnapshot::getPort))
                .collect(Collectors.toList());
        return new NetworkSnapshot(accountId, accountName, provider, bindAddress, listenPort,
                listenerScope(bindAddress), Instant.now(), observedEndpoints);
    }

    private void restoreAccountId(String accountId) {
        if (accountId == null) {
            activeAccountId.remove();
        } else {
            activeAccountId.set(accountId);
        }
    }

    private String listenerScope(String address) {
        if (address == null || address.trim().isEmpty()) {
            return "UNKNOWN";
        }
        String normalized = address.trim().toLowerCase(java.util.Locale.ROOT);
        if ("localhost".equals(normalized) || "::1".equals(normalized)
                || normalized.startsWith("127.")) {
            return "LOOPBACK_ONLY";
        }
        try {
            return InetAddress.getByName(normalized).isLoopbackAddress()
                    ? "LOOPBACK_ONLY" : "NON_LOOPBACK";
        } catch (UnknownHostException exception) {
            return "UNKNOWN";
        }
    }

    private String nonBlank(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private static class MutableEndpoint {

        private final String accountId;
        private final String service;
        private final String scheme;
        private final String host;
        private final int port;
        private final Set<String> operations = new LinkedHashSet<>();
        private final List<String> resolvedIps = new ArrayList<>();
        private Instant firstObservedAt = Instant.now();
        private Instant lastObservedAt = firstObservedAt;
        private Instant lastSuccessAt;
        private Instant lastFailureAt;
        private Instant ipResolvedAt;
        private String lastOutcome = "ATTEMPTED";
        private String dnsStatus = "NOT_RESOLVED";
        private String dnsError;
        private String transportErrorType;
        private Integer lastHttpStatus;
        private long attemptCount;

        private MutableEndpoint(String accountId, String service, String scheme, String host, int port) {
            this.accountId = accountId;
            this.service = service;
            this.scheme = scheme;
            this.host = host;
            this.port = port;
        }

        private synchronized void recordAttempt(String operation) {
            lastObservedAt = Instant.now();
            attemptCount++;
            lastOutcome = "IN_PROGRESS";
            lastHttpStatus = null;
            transportErrorType = null;
            operations.add(operation);
            while (operations.size() > MAX_RECORDED_OPERATIONS) {
                operations.remove(operations.iterator().next());
            }
        }

        private synchronized void recordSuccess(Integer httpStatus) {
            lastObservedAt = Instant.now();
            lastSuccessAt = lastObservedAt;
            lastOutcome = "SUCCESS";
            lastHttpStatus = httpStatus;
            transportErrorType = null;
        }

        private synchronized void recordFailure(Integer httpStatus, String exceptionType) {
            lastObservedAt = Instant.now();
            lastFailureAt = lastObservedAt;
            if (httpStatus != null) {
                lastOutcome = "HTTP_ERROR";
                lastHttpStatus = httpStatus;
                transportErrorType = null;
            } else {
                lastOutcome = "TRANSPORT_ERROR";
                lastHttpStatus = null;
                transportErrorType = exceptionType;
            }
        }

        private synchronized EndpointSnapshot snapshot(boolean refreshDns) {
            Instant now = Instant.now();
            boolean dnsCacheExpired = ipResolvedAt == null
                    || !now.isBefore(ipResolvedAt.plus(DNS_CACHE_TTL));
            if (refreshDns || dnsCacheExpired) {
                resolveDns();
            }
            return new EndpointSnapshot(accountId, service, scheme, host, port,
                    new ArrayList<>(operations), new ArrayList<>(resolvedIps),
                    firstObservedAt, lastObservedAt, lastSuccessAt, lastFailureAt,
                    ipResolvedAt, dnsStatus, dnsError, lastOutcome, lastHttpStatus,
                    transportErrorType, attemptCount);
        }

        private void resolveDns() {
            try {
                Set<String> addresses = new java.util.TreeSet<>();
                for (InetAddress address : InetAddress.getAllByName(host)) {
                    addresses.add(address.getHostAddress());
                }
                resolvedIps.clear();
                resolvedIps.addAll(addresses);
                dnsStatus = resolvedIps.isEmpty() ? "NO_ADDRESSES" : "RESOLVED";
                dnsError = null;
            } catch (UnknownHostException exception) {
                resolvedIps.clear();
                dnsStatus = "FAILED";
                dnsError = "The endpoint hostname did not resolve through the local DNS resolver.";
                LOGGER.warn("Could not resolve observed AWS endpoint host {}.", host, exception);
            } catch (SecurityException exception) {
                resolvedIps.clear();
                dnsStatus = "DENIED";
                dnsError = "The runtime denied DNS lookup for this endpoint.";
                LOGGER.warn("The runtime denied DNS lookup for observed AWS endpoint host {}.", host, exception);
            }
            ipResolvedAt = Instant.now();
        }
    }

    public static class NetworkSnapshot {

        private final String accountId;
        private final String accountName;
        private final String provider;
        private final String bindAddress;
        private final int listenPort;
        private final String listenerScope;
        private final Instant capturedAt;
        private final boolean allowRulesAvailable = false;
        private final boolean vpcRouteTablesAvailable = false;
        private final String networkConfigurationNote =
                "The app does not configure or inspect host firewalls, AWS security groups, "
                        + "VPC route tables, or network ACLs.";
        private final String observedIpNote =
                "Resolved addresses are DNS observations, not proof of an allow rule or a durable "
                        + "AWS IP range.";
        private final List<EndpointSnapshot> endpoints;

        private NetworkSnapshot(String accountId, String accountName, String provider,
                                String bindAddress, int listenPort, String listenerScope,
                                Instant capturedAt, List<EndpointSnapshot> endpoints) {
            this.accountId = accountId;
            this.accountName = accountName;
            this.provider = provider;
            this.bindAddress = bindAddress;
            this.listenPort = listenPort;
            this.listenerScope = listenerScope;
            this.capturedAt = capturedAt;
            this.endpoints = Collections.unmodifiableList(new ArrayList<>(endpoints));
        }

        public String getAccountId() { return accountId; }
        public String getAccountName() { return accountName; }
        public String getProvider() { return provider; }
        public String getBindAddress() { return bindAddress; }
        public int getListenPort() { return listenPort; }
        public String getListenerScope() { return listenerScope; }
        public Instant getCapturedAt() { return capturedAt; }
        public boolean isAllowRulesAvailable() { return allowRulesAvailable; }
        public boolean isVpcRouteTablesAvailable() { return vpcRouteTablesAvailable; }
        public String getNetworkConfigurationNote() { return networkConfigurationNote; }
        public String getObservedIpNote() { return observedIpNote; }
        public List<EndpointSnapshot> getEndpoints() { return endpoints; }
    }

    public static class EndpointSnapshot {

        private final String accountId;
        private final String service;
        private final String scheme;
        private final String host;
        private final int port;
        private final List<String> operations;
        private final List<String> resolvedIps;
        private final Instant firstObservedAt;
        private final Instant lastObservedAt;
        private final Instant lastSuccessAt;
        private final Instant lastFailureAt;
        private final Instant ipResolvedAt;
        private final String dnsStatus;
        private final String dnsError;
        private final String lastOutcome;
        private final Integer lastHttpStatus;
        private final String transportErrorType;
        private final long attemptCount;

        private EndpointSnapshot(String accountId, String service, String scheme, String host, int port,
                                 List<String> operations, List<String> resolvedIps,
                                 Instant firstObservedAt, Instant lastObservedAt,
                                 Instant lastSuccessAt, Instant lastFailureAt,
                                 Instant ipResolvedAt, String dnsStatus, String dnsError,
                                 String lastOutcome, Integer lastHttpStatus,
                                 String transportErrorType, long attemptCount) {
            this.accountId = accountId;
            this.service = service;
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.operations = Collections.unmodifiableList(operations);
            this.resolvedIps = Collections.unmodifiableList(resolvedIps);
            this.firstObservedAt = firstObservedAt;
            this.lastObservedAt = lastObservedAt;
            this.lastSuccessAt = lastSuccessAt;
            this.lastFailureAt = lastFailureAt;
            this.ipResolvedAt = ipResolvedAt;
            this.dnsStatus = dnsStatus;
            this.dnsError = dnsError;
            this.lastOutcome = lastOutcome;
            this.lastHttpStatus = lastHttpStatus;
            this.transportErrorType = transportErrorType;
            this.attemptCount = attemptCount;
        }

        public String getAccountId() { return accountId; }
        public String getService() { return service; }
        public String getScheme() { return scheme; }
        public String getHost() { return host; }
        public int getPort() { return port; }
        public List<String> getOperations() { return operations; }
        public List<String> getResolvedIps() { return resolvedIps; }
        public Instant getFirstObservedAt() { return firstObservedAt; }
        public Instant getLastObservedAt() { return lastObservedAt; }
        public Instant getLastSuccessAt() { return lastSuccessAt; }
        public Instant getLastFailureAt() { return lastFailureAt; }
        public Instant getIpResolvedAt() { return ipResolvedAt; }
        public String getDnsStatus() { return dnsStatus; }
        public String getDnsError() { return dnsError; }
        public String getLastOutcome() { return lastOutcome; }
        public Integer getLastHttpStatus() { return lastHttpStatus; }
        public String getTransportErrorType() { return transportErrorType; }
        public long getAttemptCount() { return attemptCount; }
    }

    public static class AccountScope implements AutoCloseable {

        private final AwsNetworkFlowRecorder recorder;
        private final String previousAccountId;
        private boolean closed;

        private AccountScope(AwsNetworkFlowRecorder recorder, String previousAccountId) {
            this.recorder = recorder;
            this.previousAccountId = previousAccountId;
        }

        @Override
        public void close() {
            if (!closed) {
                recorder.restoreAccountId(previousAccountId);
                closed = true;
            }
        }
    }
}
