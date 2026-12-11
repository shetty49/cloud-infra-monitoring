package com.cloudmonitoring.billing;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BillingReportRepository extends JpaRepository<BillingReport, String> {
    void deleteAllByCloudAccountId(String cloudAccountId);

    @EntityGraph(attributePaths = "cloudAccount")
    Optional<BillingReport> findByCloudAccountIdAndReportDate(String cloudAccountId, LocalDate reportDate);

    @EntityGraph(attributePaths = "cloudAccount")
    List<BillingReport> findAllByCloudAccountIdOrderByReportDateDesc(String cloudAccountId, Pageable pageable);
}
