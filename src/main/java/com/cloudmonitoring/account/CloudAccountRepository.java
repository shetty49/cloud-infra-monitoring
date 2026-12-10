package com.cloudmonitoring.account;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CloudAccountRepository extends JpaRepository<CloudAccount, String> {

    boolean existsByProviderAndProviderAccountId(CloudProvider provider, String providerAccountId);

    List<CloudAccount> findAllByOrderByCreatedAtDesc();

    List<CloudAccount> findAllByOrganizationIdOrderByCreatedAtDesc(String organizationId);
}
