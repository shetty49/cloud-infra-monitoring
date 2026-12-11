package com.cloudmonitoring.account;

import com.cloudmonitoring.architecture.AwsNetworkFlowRecorder;
import com.cloudmonitoring.architecture.AwsNetworkFlowRecorder.AccountScope;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.elasticloadbalancingv2.ElasticLoadBalancingV2Client;
import software.amazon.awssdk.services.rds.RdsClient;
import software.amazon.awssdk.services.freetier.FreeTierClient;
import software.amazon.awssdk.services.resourceexplorer2.ResourceExplorer2Client;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;
import software.amazon.awssdk.services.sts.model.StsException;

@Service
public class AwsAccountRoleService {

    private static final Pattern ROLE_NAME_PATTERN = Pattern.compile("[A-Za-z0-9+=,.@_-]{1,64}");
    private static final Pattern ROLE_ARN_PATTERN =
            Pattern.compile("^arn:[A-Za-z0-9-]+:iam::([0-9]{12}):role/.+$");

    private final StsClient stsClient;
    private final CostExplorerClient defaultCostExplorerClient;
    private final FreeTierClient defaultFreeTierClient;
    private final ResourceExplorer2Client defaultResourceExplorer2Client;
    private final String defaultRoleName;
    private final String resourceExplorerRegion;
    private final String credentialsProfile;
    private final ClientOverrideConfiguration awsClientOverrideConfiguration;
    private final AwsNetworkFlowRecorder networkFlowRecorder;

    public AwsAccountRoleService(StsClient stsClient, CostExplorerClient defaultCostExplorerClient,
                                 FreeTierClient defaultFreeTierClient,
                                 ResourceExplorer2Client defaultResourceExplorer2Client,
                                 @Value("${cloud-monitoring.aws.default-role-name:CloudMonitoringReadOnly}")
                                         String defaultRoleName,
                                 @Value("${cloud-monitoring.aws.resource-explorer.region:${cloud-monitoring.aws.region:us-east-1}}")
                                         String resourceExplorerRegion,
                                 @Value("${cloud-monitoring.aws.credentials-profile:cloud-monitoring-java-login-sdk}")
                                         String credentialsProfile,
                                 ClientOverrideConfiguration awsClientOverrideConfiguration,
                                 AwsNetworkFlowRecorder networkFlowRecorder) {
        this.stsClient = stsClient;
        this.defaultCostExplorerClient = defaultCostExplorerClient;
        this.defaultFreeTierClient = defaultFreeTierClient;
        this.defaultResourceExplorer2Client = defaultResourceExplorer2Client;
        this.resourceExplorerRegion = resourceExplorerRegion;
        this.credentialsProfile = credentialsProfile;
        this.awsClientOverrideConfiguration = awsClientOverrideConfiguration;
        this.networkFlowRecorder = networkFlowRecorder;
        if (defaultRoleName == null || !ROLE_NAME_PATTERN.matcher(defaultRoleName).matches()) {
            throw new IllegalArgumentException("cloud-monitoring.aws.default-role-name must be a valid IAM role name");
        }
        this.defaultRoleName = defaultRoleName;
    }

    public Verification verifyAccountId(String providerAccountId, String roleArn) {
        SourceIdentity sourceIdentity = getSourceIdentity();
        if (roleArn == null || roleArn.trim().isEmpty()) {
            if (providerAccountId.equals(sourceIdentity.getAccountId())) {
                return new Verification(providerAccountId, null, false);
            }
        }

        String targetRoleArn = resolveRoleArn(providerAccountId, roleArn);
        if (isCurrentAssumedRole(sourceIdentity, targetRoleArn)) {
            return new Verification(providerAccountId, targetRoleArn, false);
        }
        AssumeRoleResponse response = assumeRole(targetRoleArn);
        String assumedAccountId = accountIdFromAssumedRole(response);
        if (!providerAccountId.equals(assumedAccountId)) {
            throw new CloudAccountIdentityMismatchException();
        }
        return new Verification(assumedAccountId, targetRoleArn, true);
    }

    public CostExplorerSession openCostExplorerSession(CloudAccount account) {
        AccountScope accountScope = networkFlowRecorder.forAccount(account.getId());
        try {
            AwsCredentialsProvider credentialsProvider = credentialsFor(account);
            if (credentialsProvider == null) {
                return new CostExplorerSession(defaultCostExplorerClient, false, accountScope);
            }

            CostExplorerClient client = CostExplorerClient.builder()
                    .region(Region.US_EAST_1)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(awsClientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
            return new CostExplorerSession(client, true, accountScope);
        } catch (RuntimeException | Error exception) {
            accountScope.close();
            throw exception;
        }
    }

    public FreeTierSession openFreeTierSession(CloudAccount account) {
        AccountScope accountScope = networkFlowRecorder.forAccount(account.getId());
        try {
            AwsCredentialsProvider credentialsProvider = credentialsFor(account);
            if (credentialsProvider == null) {
                return new FreeTierSession(defaultFreeTierClient, false, accountScope);
            }

            FreeTierClient client = FreeTierClient.builder()
                    .region(Region.US_EAST_1)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(awsClientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
            return new FreeTierSession(client, true, accountScope);
        } catch (RuntimeException | Error exception) {
            accountScope.close();
            throw exception;
        }
    }

    public ResourceExplorerSession openResourceExplorerSession(CloudAccount account) {
        AccountScope accountScope = networkFlowRecorder.forAccount(account.getId());
        try {
            AwsCredentialsProvider credentialsProvider = credentialsFor(account);
            if (credentialsProvider == null) {
                return new ResourceExplorerSession(defaultResourceExplorer2Client, false, accountScope);
            }

            ResourceExplorer2Client client = ResourceExplorer2Client.builder()
                    .region(Region.of(resourceExplorerRegion))
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(awsClientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
            return new ResourceExplorerSession(client, true, accountScope);
        } catch (RuntimeException | Error exception) {
            accountScope.close();
            throw exception;
        }
    }

    public MonitoringSession openMonitoringSession(CloudAccount account) {
        AccountScope accountScope = networkFlowRecorder.forAccount(account.getId());
        try {
            return new MonitoringSession(credentialsFor(account), awsClientOverrideConfiguration, accountScope);
        } catch (RuntimeException | Error exception) {
            accountScope.close();
            throw exception;
        }
    }

    private AwsCredentialsProvider credentialsFor(CloudAccount account) {
        SourceIdentity sourceIdentity = getSourceIdentity();
        String roleArn = account.getRoleArn();
        if ((roleArn == null || roleArn.trim().isEmpty())
                && account.getProviderAccountId().equals(sourceIdentity.getAccountId())) {
            return null;
        }

        String targetRoleArn = resolveRoleArn(account.getProviderAccountId(), roleArn);
        if (isCurrentAssumedRole(sourceIdentity, targetRoleArn)) {
            return null;
        }
        AssumeRoleResponse response = assumeRole(targetRoleArn);
        String assumedAccountId = accountIdFromAssumedRole(response);
        if (!account.getProviderAccountId().equals(assumedAccountId)) {
            throw new CloudAccountIdentityMismatchException();
        }
        if (response.credentials() == null || response.credentials().accessKeyId() == null
                || response.credentials().secretAccessKey() == null
                || response.credentials().sessionToken() == null) {
            throw new AwsConnectionCheckException("AWS STS returned no credentials for the target role.", null);
        }

        AwsSessionCredentials credentials = AwsSessionCredentials.create(
                response.credentials().accessKeyId(),
                response.credentials().secretAccessKey(),
                response.credentials().sessionToken());
        return StaticCredentialsProvider.create(credentials);
    }

    private SourceIdentity getSourceIdentity() {
        try {
            GetCallerIdentityResponse response = stsClient.getCallerIdentity();
            return new SourceIdentity(response.account(), response.arn());
        } catch (SdkClientException exception) {
            throw new AwsConnectionCheckException(
                    credentialsFailureMessage(exception),
                    exception);
        } catch (IllegalStateException exception) {
            throw new AwsConnectionCheckException(
                    credentialsFailureMessage(exception),
                    exception);
        } catch (StsException exception) {
            throw new AwsConnectionCheckException(
                    "Could not verify the configured AWS CLI profile. Check the Builder ID session and AWS profile.",
                    exception);
        }
    }

    private AssumeRoleResponse assumeRole(String roleArn) {
        try {
            return stsClient.assumeRole(AssumeRoleRequest.builder()
                    .roleArn(roleArn)
                    .roleSessionName("cloud-monitoring-" + UUID.randomUUID().toString().substring(0, 8))
                    .build());
        } catch (SdkClientException exception) {
            throw new AwsConnectionCheckException(
                    credentialsFailureMessage(exception),
                    exception);
        } catch (IllegalStateException exception) {
            throw new AwsConnectionCheckException(
                    credentialsFailureMessage(exception),
                    exception);
        } catch (StsException exception) {
            throw new AwsConnectionCheckException(
                    "Could not assume the target AWS role. Check its trust policy and the source role's "
                            + "sts:AssumeRole permission.",
                    exception);
        }
    }

    private String credentialsFailureMessage(Throwable exception) {
        if (hasExpiredSession(exception)) {
            return "The AWS session for profile '" + credentialsProfile
                    + "' has expired. Click 'Sign in to AWS and verify' to sign in again.";
        }
        return "Could not load AWS credentials (profile '" + credentialsProfile
                + "', environment variables, or an EC2 instance role) or reach AWS STS. "
                + "Check the credentials and network connection.";
    }

    private boolean hasExpiredSession(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null
                    && cause.getMessage().toLowerCase(java.util.Locale.ROOT).contains("expired")) {
                return true;
            }
        }
        return false;
    }

    private boolean isCurrentAssumedRole(SourceIdentity sourceIdentity, String targetRoleArn) {
        if (sourceIdentity.getArn() == null) {
            return false;
        }

        String[] targetArnParts = targetRoleArn.split(":", 6);
        String[] sourceArnParts = sourceIdentity.getArn().split(":", 6);
        if (targetArnParts.length != 6 || sourceArnParts.length != 6
                || !"iam".equals(targetArnParts[2]) || !"sts".equals(sourceArnParts[2])
                || !targetArnParts[1].equals(sourceArnParts[1])
                || !targetArnParts[4].equals(sourceArnParts[4])
                || !targetArnParts[4].equals(sourceIdentity.getAccountId())
                || !targetArnParts[5].startsWith("role/")) {
            return false;
        }

        String targetRoleName = targetArnParts[5].substring(targetArnParts[5].lastIndexOf('/') + 1);
        String[] sourceResourceParts = sourceArnParts[5].split("/", 3);
        return sourceResourceParts.length == 3
                && "assumed-role".equals(sourceResourceParts[0])
                && targetRoleName.equals(sourceResourceParts[1]);
    }

    private String resolveRoleArn(String providerAccountId, String roleArn) {
        if (roleArn == null || roleArn.trim().isEmpty()) {
            return "arn:aws:iam::" + providerAccountId + ":role/" + defaultRoleName;
        }
        Matcher matcher = ROLE_ARN_PATTERN.matcher(roleArn.trim());
        if (!matcher.matches() || !providerAccountId.equals(matcher.group(1))) {
            throw new IllegalArgumentException("Role ARN must be an IAM role ARN in the selected AWS account");
        }
        return roleArn.trim();
    }

    private String accountIdFromAssumedRole(AssumeRoleResponse response) {
        if (response.assumedRoleUser() == null || response.assumedRoleUser().arn() == null) {
            throw new AwsConnectionCheckException("AWS STS returned no identity for the assumed role.", null);
        }
        String[] arnParts = response.assumedRoleUser().arn().split(":", 6);
        if (arnParts.length != 6 || arnParts[4].length() != 12) {
            throw new AwsConnectionCheckException("AWS STS returned an invalid assumed-role identity.", null);
        }
        return arnParts[4];
    }

    public static class Verification {

        private final String accountId;
        private final String roleArn;
        private final boolean assumedRole;

        private Verification(String accountId, String roleArn, boolean assumedRole) {
            this.accountId = accountId;
            this.roleArn = roleArn;
            this.assumedRole = assumedRole;
        }

        public String getAccountId() {
            return accountId;
        }

        public String getRoleArn() {
            return roleArn;
        }

        public boolean isAssumedRole() {
            return assumedRole;
        }
    }

    public static class CostExplorerSession implements AutoCloseable {

        private final CostExplorerClient client;
        private final boolean closeClient;
        private final AccountScope accountScope;

        private CostExplorerSession(CostExplorerClient client, boolean closeClient, AccountScope accountScope) {
            this.client = client;
            this.closeClient = closeClient;
            this.accountScope = accountScope;
        }

        public CostExplorerClient getClient() {
            return client;
        }

        @Override
        public void close() {
            try {
                if (closeClient) {
                    client.close();
                }
            } finally {
                accountScope.close();
            }
        }
    }

    public static class FreeTierSession implements AutoCloseable {

        private final FreeTierClient client;
        private final boolean closeClient;
        private final AccountScope accountScope;

        private FreeTierSession(FreeTierClient client, boolean closeClient, AccountScope accountScope) {
            this.client = client;
            this.closeClient = closeClient;
            this.accountScope = accountScope;
        }

        public FreeTierClient getClient() {
            return client;
        }

        @Override
        public void close() {
            try {
                if (closeClient) {
                    client.close();
                }
            } finally {
                accountScope.close();
            }
        }
    }

    public static class ResourceExplorerSession implements AutoCloseable {

        private final ResourceExplorer2Client client;
        private final boolean closeClient;
        private final AccountScope accountScope;

        private ResourceExplorerSession(ResourceExplorer2Client client, boolean closeClient,
                                        AccountScope accountScope) {
            this.client = client;
            this.closeClient = closeClient;
            this.accountScope = accountScope;
        }

        public ResourceExplorer2Client getClient() {
            return client;
        }

        @Override
        public void close() {
            try {
                if (closeClient) {
                    client.close();
                }
            } finally {
                accountScope.close();
            }
        }
    }

    public static class MonitoringSession implements AutoCloseable {

        private final AwsCredentialsProvider credentialsProvider;
        private final ClientOverrideConfiguration clientOverrideConfiguration;
        private final AccountScope accountScope;

        private MonitoringSession(AwsCredentialsProvider credentialsProvider,
                                  ClientOverrideConfiguration clientOverrideConfiguration,
                                  AccountScope accountScope) {
            this.credentialsProvider = credentialsProvider;
            this.clientOverrideConfiguration = clientOverrideConfiguration;
            this.accountScope = accountScope;
        }

        public Ec2Client createEc2Client(Region region) {
            if (credentialsProvider == null) {
                return Ec2Client.builder()
                        .region(region)
                        .overrideConfiguration(clientOverrideConfiguration)
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .build();
            }
            return Ec2Client.builder()
                    .region(region)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(clientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
        }

        public ElasticLoadBalancingV2Client createElasticLoadBalancingClient(Region region) {
            if (credentialsProvider == null) {
                return ElasticLoadBalancingV2Client.builder()
                        .region(region)
                        .overrideConfiguration(clientOverrideConfiguration)
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .build();
            }
            return ElasticLoadBalancingV2Client.builder()
                    .region(region)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(clientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
        }

        public RdsClient createRdsClient(Region region) {
            if (credentialsProvider == null) {
                return RdsClient.builder()
                        .region(region)
                        .overrideConfiguration(clientOverrideConfiguration)
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .build();
            }
            return RdsClient.builder()
                    .region(region)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(clientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
        }

        public CloudTrailClient createCloudTrailClient(Region region) {
            if (credentialsProvider == null) {
                return CloudTrailClient.builder()
                        .region(region)
                        .overrideConfiguration(clientOverrideConfiguration)
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .build();
            }
            return CloudTrailClient.builder()
                    .region(region)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(clientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
        }

        public CloudWatchClient createCloudWatchClient(Region region) {
            if (credentialsProvider == null) {
                return CloudWatchClient.builder()
                        .region(region)
                        .overrideConfiguration(clientOverrideConfiguration)
                        .httpClientBuilder(UrlConnectionHttpClient.builder())
                        .build();
            }
            return CloudWatchClient.builder()
                    .region(region)
                    .credentialsProvider(credentialsProvider)
                    .overrideConfiguration(clientOverrideConfiguration)
                    .httpClientBuilder(UrlConnectionHttpClient.builder())
                    .build();
        }

        @Override
        public void close() {
            accountScope.close();
        }
    }

    private static class SourceIdentity {

        private final String accountId;
        private final String arn;

        private SourceIdentity(String accountId, String arn) {
            this.accountId = accountId;
            this.arn = arn;
        }

        private String getAccountId() {
            return accountId;
        }

        private String getArn() {
            return arn;
        }
    }
}
