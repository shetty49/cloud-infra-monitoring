package com.cloudmonitoring.organization;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrganizationRepository extends JpaRepository<Organization, String> {

    List<Organization> findAllByOrderByNameAsc();
}
