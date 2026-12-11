CREATE TABLE organizations (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE TABLE cloud_accounts (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    organization_id VARCHAR(36) NOT NULL,
    provider VARCHAR(20) NOT NULL,
    provider_account_id VARCHAR(128) NOT NULL,
    name VARCHAR(120) NOT NULL,
    role_arn VARCHAR(2048),
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_cloud_account_organization FOREIGN KEY (organization_id) REFERENCES organizations (id),
    CONSTRAINT uk_cloud_account_provider_id UNIQUE (provider, provider_account_id)
);

CREATE TABLE daily_costs (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    cloud_account_id VARCHAR(36) NOT NULL,
    cost_date DATE NOT NULL,
    amount NUMERIC(24, 10) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    refreshed_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_daily_cost_cloud_account FOREIGN KEY (cloud_account_id) REFERENCES cloud_accounts (id),
    CONSTRAINT uk_daily_cost_account_date UNIQUE (cloud_account_id, cost_date)
);

CREATE TABLE billing_reports (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    cloud_account_id VARCHAR(36) NOT NULL,
    report_date DATE NOT NULL,
    current_month_cost NUMERIC(24, 10) NOT NULL,
    forecasted_month_end_cost NUMERIC(24, 10),
    forecast_status VARCHAR(20) NOT NULL,
    forecast_message VARCHAR(240),
    last_month_cost NUMERIC(24, 10) NOT NULL,
    last_month_to_date_cost NUMERIC(24, 10) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    metric VARCHAR(30) NOT NULL,
    generated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_billing_report_cloud_account FOREIGN KEY (cloud_account_id) REFERENCES cloud_accounts (id),
    CONSTRAINT uk_billing_report_account_date UNIQUE (cloud_account_id, report_date)
);
