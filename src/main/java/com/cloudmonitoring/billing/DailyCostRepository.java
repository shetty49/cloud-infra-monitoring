package com.cloudmonitoring.billing;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DailyCostRepository extends JpaRepository<DailyCost, String> {

    List<DailyCost> findAllByCloudAccountIdAndCostDateBetweenOrderByCostDateAsc(
            String cloudAccountId, LocalDate startDate, LocalDate endDate);
}
