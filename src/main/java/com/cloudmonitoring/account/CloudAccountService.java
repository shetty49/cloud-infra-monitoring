package com.cloudmonitoring.account;

import com.cloudmonitoring.organization.Organization;
import com.cloudmonitoring.organization.ResourceNotFoundException;
import com.cloudmonitoring.organization.OrganizationService;
import com.cloudmonitoring.billing.BillingReportRepository;
import com.cloudmonitoring.billing.DailyCostRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CloudAccountService {

    private final CloudAccountRepository cloudAccountRepository;
    private final OrganizationService organizationService;
    private final DailyCostRepository dailyCostRepository;
    private final BillingReportRepository billingReportRepository;

    public CloudAccountService(CloudAccountRepository cloudAccountRepository,
                               OrganizationService organizationService,
                               DailyCostRepository dailyCostRepository,
                               BillingReportRepository billingReportRepository) {
        this.cloudAccountRepository = cloudAccountRepository;
        this.organizationService = organizationService;
        this.dailyCostRepository = dailyCostRepository;
        this.billingReportRepository = billingReportRepository;
    }

    @Transactional
    public CloudAccount create(String organizationId, CloudProvider provider, String providerAccountId,
                               String name, String roleArn) {
        Organization organization = organizationService.findById(organizationId);
        String normalizedProviderAccountId = providerAccountId.trim();
        if (cloudAccountRepository.existsByProviderAndProviderAccountId(provider, normalizedProviderAccountId)) {
            throw new DuplicateCloudAccountException(provider, normalizedProviderAccountId);
        }
        return cloudAccountRepository.save(new CloudAccount(
                organization, provider, normalizedProviderAccountId, name.trim(),
                roleArn == null || roleArn.trim().isEmpty() ? null : roleArn.trim()));
    }

    @Transactional(readOnly = true)
    public List<CloudAccount> findAll() {
        return cloudAccountRepository.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public List<CloudAccount> findByOrganization(String organizationId) {
        organizationService.findById(organizationId);
        return cloudAccountRepository.findAllByOrganizationIdOrderByCreatedAtDesc(organizationId);
    }

    @Transactional(readOnly = true)
    public CloudAccount findById(String id) {
        return cloudAccountRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Cloud account not found: " + id));
    }

    @Transactional
    public CloudAccount delete(String id) {
        CloudAccount account = findById(id);
        billingReportRepository.deleteAllByCloudAccountId(id);
        dailyCostRepository.deleteAllByCloudAccountId(id);
        cloudAccountRepository.delete(account);
        return account;
    }
}
