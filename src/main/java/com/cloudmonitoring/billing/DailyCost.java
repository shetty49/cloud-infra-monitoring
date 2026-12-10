package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.CloudAccount;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.FetchType;
import javax.persistence.ForeignKey;
import javax.persistence.Id;
import javax.persistence.JoinColumn;
import javax.persistence.ManyToOne;
import javax.persistence.Table;
import javax.persistence.UniqueConstraint;

@Entity
@Table(name = "daily_costs", uniqueConstraints = {
        @UniqueConstraint(name = "uk_daily_cost_account_date",
                columnNames = {"cloud_account_id", "cost_date"})
})
public class DailyCost {

    @Id
    @Column(length = 36)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "cloud_account_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_daily_cost_cloud_account"))
    private CloudAccount cloudAccount;

    @Column(name = "cost_date", nullable = false)
    private LocalDate costDate;

    @Column(nullable = false, precision = 24, scale = 10)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false)
    private Instant refreshedAt;

    protected DailyCost() {
    }

    public DailyCost(CloudAccount cloudAccount, LocalDate costDate, BigDecimal amount,
                     String currency, Instant refreshedAt) {
        this.id = java.util.UUID.randomUUID().toString();
        this.cloudAccount = cloudAccount;
        this.costDate = costDate;
        update(amount, currency, refreshedAt);
    }

    public void update(BigDecimal amount, String currency, Instant refreshedAt) {
        this.amount = amount;
        this.currency = currency;
        this.refreshedAt = refreshedAt;
    }

    public LocalDate getCostDate() {
        return costDate;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getRefreshedAt() {
        return refreshedAt;
    }
}
