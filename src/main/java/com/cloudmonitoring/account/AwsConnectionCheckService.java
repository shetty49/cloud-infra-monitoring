package com.cloudmonitoring.account;

import org.springframework.stereotype.Service;

@Service
public class AwsConnectionCheckService {

    private final CloudAccountService cloudAccountService;
    private final AwsAccountRoleService awsAccountRoleService;

    public AwsConnectionCheckService(CloudAccountService cloudAccountService,
                                     AwsAccountRoleService awsAccountRoleService) {
        this.cloudAccountService = cloudAccountService;
        this.awsAccountRoleService = awsAccountRoleService;
    }

    public ConnectionCheckResult check(String cloudAccountId) {
        CloudAccount account = cloudAccountService.findById(cloudAccountId);
        if (account.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(account.getProvider());
        }

        return verifyAccountId(account.getProviderAccountId(), account.getRoleArn());
    }

    public ConnectionCheckResult verifyAccountId(String providerAccountId, String roleArn) {
        AwsAccountRoleService.Verification verification =
                awsAccountRoleService.verifyAccountId(providerAccountId, roleArn);
        return new ConnectionCheckResult(verification);
    }

    public static class ConnectionCheckResult {

        private final boolean connected = true;
        private final String accountId;
        private final String roleArn;
        private final String message;

        private ConnectionCheckResult(AwsAccountRoleService.Verification verification) {
            this.accountId = verification.getAccountId();
            this.roleArn = verification.getRoleArn();
            this.message = verification.isAssumedRole()
                    ? "Target AWS role assumed and identity verified"
                    : verification.getRoleArn() == null
                            ? "Current AWS identity verified"
                            : "Current AWS identity already matches the target role";
        }

        public boolean isConnected() {
            return connected;
        }

        public String getAccountId() {
            return accountId;
        }

        public String getRoleArn() {
            return roleArn;
        }

        public String getMessage() {
            return message;
        }
    }
}
