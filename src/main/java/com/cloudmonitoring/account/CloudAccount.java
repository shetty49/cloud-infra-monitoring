package com.cloudmonitoring.account;

import com.cloudmonitoring.organization.Organization;
import java.time.Instant;
import java.util.UUID;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.EnumType;
import javax.persistence.Enumerated;
import javax.persistence.FetchType;
import javax.persistence.ForeignKey;
import javax.persistence.Id;
import javax.persistence.JoinColumn;
import javax.persistence.ManyToOne;
import javax.persistence.Table;
import javax.persistence.UniqueConstraint;

@Entity
@Table(name = "cloud_accounts", uniqueConstraints = {
        @UniqueConstraint(name = "uk_cloud_account_provider_id",
                columnNames = {"provider", "provider_account_id"})
})
public class CloudAccount {

    @Id
    @Column(length = 36)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_cloud_account_organization"))
    private Organization organization;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CloudProvider provider;

    @Column(name = "provider_account_id", nullable = false, length = 128)
    private String providerAccountId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "role_arn", length = 2048)
    private String roleArn;

    @Column(nullable = false)
    private Instant createdAt;

    protected CloudAccount() {
    }

    public CloudAccount(Organization organization, CloudProvider provider, String providerAccountId,
                        String name, String roleArn) {
        this.id = UUID.randomUUID().toString();
        this.organization = organization;
        this.provider = provider;
        this.providerAccountId = providerAccountId;
        this.name = name;
        this.roleArn = roleArn;
        this.createdAt = Instant.now();
    }

    public String getId() {
        return id;
    }

    public Organization getOrganization() {
        return organization;
    }

    public CloudProvider getProvider() {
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

    public Instant getCreatedAt() {
        return createdAt;
    }
}
