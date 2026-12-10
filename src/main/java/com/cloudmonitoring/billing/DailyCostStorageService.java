package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountRepository;
import com.cloudmonitoring.organization.ResourceNotFoundException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DailyCostStorageService {

    private final CloudAccountRepository cloudAccountRepository;
    private final DailyCostRepository dailyCostRepository;

    public DailyCostStorageService(CloudAccountRepository cloudAccountRepository,
                                   DailyCostRepository dailyCostRepository) {
        this.cloudAccountRepository = cloudAccountRepository;
        this.dailyCostRepository = dailyCostRepository;
    }

    @Transactional
    public void save(String cloudAccountId, LocalDate startDate, LocalDate endDate,
                     Map<LocalDate, CostValue> costs, Instant refreshedAt) {
        CloudAccount account = cloudAccountRepository.findById(cloudAccountId)
                .orElseThrow(() -> new ResourceNotFoundException("Cloud account not found: " + cloudAccountId));
        List<DailyCost> existingCosts = dailyCostRepository
                .findAllByCloudAccountIdAndCostDateBetweenOrderByCostDateAsc(
                        cloudAccountId, startDate, endDate);
        Map<LocalDate, DailyCost> costsByDate = new HashMap<>();
        for (DailyCost existingCost : existingCosts) {
            costsByDate.put(existingCost.getCostDate(), existingCost);
        }

        for (Map.Entry<LocalDate, CostValue> entry : costs.entrySet()) {
            DailyCost dailyCost = costsByDate.get(entry.getKey());
            CostValue value = entry.getValue();
            if (dailyCost == null) {
                dailyCost = new DailyCost(account, entry.getKey(), value.getAmount(),
                        value.getCurrency(), refreshedAt);
            } else {
                dailyCost.update(value.getAmount(), value.getCurrency(), refreshedAt);
            }
            dailyCostRepository.save(dailyCost);
        }
    }

    @Transactional(readOnly = true)
    public List<DailyCost> find(String cloudAccountId, LocalDate startDate, LocalDate endDate) {
        return dailyCostRepository.findAllByCloudAccountIdAndCostDateBetweenOrderByCostDateAsc(
                cloudAccountId, startDate, endDate);
    }

    public static class CostValue {

        private final BigDecimal amount;
        private final String currency;

        public CostValue(BigDecimal amount, String currency) {
            this.amount = amount;
            this.currency = currency;
        }

        public BigDecimal getAmount() {
            return amount;
        }

        public String getCurrency() {
            return currency;
        }
    }
}
