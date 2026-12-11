package com.cloudmonitoring.account;

import java.net.URI;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.validation.Valid;
import javax.validation.constraints.AssertTrue;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CloudAccountController {

    private static final Pattern AWS_ROLE_ARN_PATTERN =
            Pattern.compile("^arn:[A-Za-z0-9-]+:iam::([0-9]{12}):role/.+$");

    private final CloudAccountService cloudAccountService;
    private final AwsConnectionCheckService awsConnectionCheckService;
    private final CloudAccountRemovalService accountRemovalService;

    public CloudAccountController(CloudAccountService cloudAccountService,
                                  AwsConnectionCheckService awsConnectionCheckService,
                                  CloudAccountRemovalService accountRemovalService) {
        this.cloudAccountService = cloudAccountService;
        this.awsConnectionCheckService = awsConnectionCheckService;
        this.accountRemovalService = accountRemovalService;
    }

    @PostMapping("/api/v1/organizations/{organizationId}/accounts")
    public ResponseEntity<CloudAccountResponse> create(
            @PathVariable String organizationId,
            @Valid @RequestBody CreateCloudAccountRequest request) {
        if (request.getProvider() != CloudProvider.AWS) {
            throw new UnsupportedCloudProviderException(request.getProvider());
        }
        awsConnectionCheckService.verifyAccountId(request.getProviderAccountId(), request.getRoleArn());
        CloudAccount account = cloudAccountService.create(organizationId, request.getProvider(),
                request.getProviderAccountId(), request.getName(), request.getRoleArn());
        CloudAccountResponse response = CloudAccountResponse.from(account);
        return ResponseEntity.created(URI.create("/api/v1/accounts/" + account.getId())).body(response);
    }

    @GetMapping("/api/v1/accounts")
    public List<CloudAccountResponse> findAll() {
        return CloudAccountResponse.from(cloudAccountService.findAll());
    }

    @DeleteMapping("/api/v1/accounts/{accountId}")
    public ResponseEntity<Void> remove(@PathVariable String accountId) {
        accountRemovalService.remove(accountId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/aws/connection-check")
    public AwsConnectionCheckService.ConnectionCheckResult verifyAwsAccount(
            @Valid @RequestBody VerifyAwsAccountRequest request) {
        return awsConnectionCheckService.verifyAccountId(request.getProviderAccountId(), request.getRoleArn());
    }

    @GetMapping("/api/v1/organizations/{organizationId}/accounts")
    public List<CloudAccountResponse> findByOrganization(@PathVariable String organizationId) {
        return CloudAccountResponse.from(cloudAccountService.findByOrganization(organizationId));
    }

    @PostMapping("/api/v1/accounts/{accountId}/connection-test")
    public AwsConnectionCheckService.ConnectionCheckResult testConnection(@PathVariable String accountId) {
        return awsConnectionCheckService.check(accountId);
    }

    public static class CreateCloudAccountRequest {

        @NotNull
        private CloudProvider provider;

        @NotBlank
        @Size(max = 128)
        private String providerAccountId;

        @NotBlank
        @Size(max = 120)
        private String name;

        @Size(max = 2048)
        private String roleArn;

        public CloudProvider getProvider() {
            return provider;
        }

        public void setProvider(CloudProvider provider) {
            this.provider = provider;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public void setProviderAccountId(String providerAccountId) {
            this.providerAccountId = providerAccountId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getRoleArn() {
            return roleArn;
        }

        public void setRoleArn(String roleArn) {
            this.roleArn = roleArn;
        }

        @AssertTrue(message = "AWS account ID must contain exactly 12 digits")
        public boolean isProviderAccountIdValid() {
            return provider != CloudProvider.AWS
                    || (providerAccountId != null && providerAccountId.matches("[0-9]{12}"));
        }

        @AssertTrue(message = "Role ARN must be an IAM role ARN in the selected AWS account")
        public boolean isRoleArnValidForAccount() {
            return provider != CloudProvider.AWS || isValidRoleArn(providerAccountId, roleArn);
        }
    }

    public static class VerifyAwsAccountRequest {

        @NotBlank
        @javax.validation.constraints.Pattern(
                regexp = "[0-9]{12}", message = "AWS account ID must contain exactly 12 digits")
        private String providerAccountId;

        @Size(max = 2048)
        private String roleArn;

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public void setProviderAccountId(String providerAccountId) {
            this.providerAccountId = providerAccountId;
        }

        public String getRoleArn() {
            return roleArn;
        }

        public void setRoleArn(String roleArn) {
            this.roleArn = roleArn;
        }

        @AssertTrue(message = "Role ARN must be an IAM role ARN in the selected AWS account")
        public boolean isRoleArnValidForAccount() {
            return isValidRoleArn(providerAccountId, roleArn);
        }
    }

    public static class CloudAccountResponse {

        private final String id;
        private final String organizationId;
        private final String provider;
        private final String providerAccountId;
        private final String name;
        private final String roleArn;

        private CloudAccountResponse(CloudAccount account) {
            this.id = account.getId();
            this.organizationId = account.getOrganization().getId();
            this.provider = account.getProvider().name();
            this.providerAccountId = account.getProviderAccountId();
            this.name = account.getName();
            this.roleArn = account.getRoleArn();
        }

        public static CloudAccountResponse from(CloudAccount account) {
            return new CloudAccountResponse(account);
        }

        public static List<CloudAccountResponse> from(List<CloudAccount> accounts) {
            return accounts.stream().map(CloudAccountResponse::new)
                    .collect(java.util.stream.Collectors.toList());
        }

        public String getId() {
            return id;
        }

        public String getOrganizationId() {
            return organizationId;
        }

        public String getProvider() {
            return provider;
        }

        public String getProviderAccountId() {
            return providerAccountId;
        }

        public String getName() {
            return name;
        }

        public String getRoleArn() {
            return roleArn;
        }
    }

    private static boolean isValidRoleArn(String providerAccountId, String roleArn) {
        if (roleArn == null || roleArn.trim().isEmpty()) {
            return true;
        }
        Matcher matcher = AWS_ROLE_ARN_PATTERN.matcher(roleArn.trim());
        return providerAccountId != null && matcher.matches() && providerAccountId.equals(matcher.group(1));
    }
}
