package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.CloudAccount;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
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
@Table(name = "billing_reports", uniqueConstraints = {
        @UniqueConstraint(name = "uk_billing_report_account_date",
                columnNames = {"cloud_account_id", "report_date"})
})
public class BillingReport {

    @Id
    @Column(length = 36)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "cloud_account_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_billing_report_cloud_account"))
    private CloudAccount cloudAccount;

    @Column(name = "report_date", nullable = false)
    private LocalDate reportDate;

    @Column(nullable = false, precision = 24, scale = 10)
    private BigDecimal currentMonthCost;

    @Column(precision = 24, scale = 10)
    private BigDecimal forecastedMonthEndCost;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ForecastStatus forecastStatus;

    @Column(length = 240)
    private String forecastMessage;

    @Column(nullable = false, precision = 24, scale = 10)
    private BigDecimal lastMonthCost;

    @Column(nullable = false, precision = 24, scale = 10)
    private BigDecimal lastMonthToDateCost;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false, length = 30)
    private String metric;

    @Column(nullable = false)
    private Instant generatedAt;

    protected BillingReport() {
    }

    public BillingReport(CloudAccount cloudAccount, LocalDate reportDate,
                         BigDecimal currentMonthCost, BigDecimal forecastedMonthEndCost,
                         ForecastStatus forecastStatus, String forecastMessage,
                         BigDecimal lastMonthCost, BigDecimal lastMonthToDateCost,
                         String currency, String metric, Instant generatedAt) {
        this.id = UUID.randomUUID().toString();
        this.cloudAccount = cloudAccount;
        this.reportDate = reportDate;
        this.currentMonthCost = currentMonthCost;
        this.forecastedMonthEndCost = forecastedMonthEndCost;
        this.forecastStatus = forecastStatus;
        this.forecastMessage = forecastMessage;
        this.lastMonthCost = lastMonthCost;
        this.lastMonthToDateCost = lastMonthToDateCost;
        this.currency = currency;
        this.metric = metric;
        this.generatedAt = generatedAt;
    }

    public String getId() {
        return id;
    }

    public CloudAccount getCloudAccount() {
        return cloudAccount;
    }

    public LocalDate getReportDate() {
        return reportDate;
    }

    public BigDecimal getCurrentMonthCost() {
        return currentMonthCost;
    }

    public BigDecimal getForecastedMonthEndCost() {
        return forecastedMonthEndCost;
    }

    public ForecastStatus getForecastStatus() {
        return forecastStatus;
    }

    public String getForecastMessage() {
        return forecastMessage;
    }

    public BigDecimal getLastMonthCost() {
        return lastMonthCost;
    }

    public BigDecimal getLastMonthToDateCost() {
        return lastMonthToDateCost;
    }

    public String getCurrency() {
        return currency;
    }

    public String getMetric() {
        return metric;
    }

    public Instant getGeneratedAt() {
        return generatedAt;
    }
}
