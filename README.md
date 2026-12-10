# Cloud Monitoring

A provider-neutral starting point for monitoring cloud accounts, activity, costs, and alerts.
The project targets Java 8 and Spring Boot 2.7.18.

## Run

Requires Java 8 and Maven 3.6 or newer.

```sh
mvn spring-boot:run
```

Check service health at `http://localhost:8080/actuator/health`.

The account registry currently uses an in-memory H2 database. Data is cleared when the
application stops; this is for local development only, not production storage.
The application binds to `127.0.0.1` by default because authentication has not been added yet.

## Account registry API

Open `http://127.0.0.1:8080/accounts.html` to create organizations, verify and register AWS
accounts, and view all registered accounts. The billing dashboard at `http://127.0.0.1:8080/`
uses the same account registry.

Create an organization:

```http
POST /api/v1/organizations
Content-Type: application/json

{"name":"Engineering"}
```

Register an account under that organization's returned ID:

```http
POST /api/v1/organizations/{organizationId}/accounts
Content-Type: application/json

{"provider":"AWS","providerAccountId":"123456789012","name":"Production",
 "roleArn":"arn:aws:iam::123456789012:role/CustomReadOnly"}
```

An organization is an app-only grouping label; it does not create or connect an AWS Organization.
Use `GET /api/v1/organizations` to list organizations, `GET /api/v1/accounts` to list registered
accounts across organizations, and `GET /api/v1/organizations/{organizationId}/accounts` to list
accounts for one organization.

AWS account registration requires an identity check before saving. First verify the entered
12-digit account ID and optional target role ARN against the credentials already configured for
the running app:

```http
POST /api/v1/aws/connection-check
Content-Type: application/json

{"providerAccountId":"123456789012","roleArn":"arn:aws:iam::123456789012:role/CustomReadOnly"}
```

Leave `roleArn` out to use `cloud-monitoring.aws.default-role-name` (default
`CloudMonitoringReadOnly`) in the target account. Provide a full ARN when the role has a different
name or path. The create-account endpoint repeats verification before saving. The registry stores
account metadata and the optional role ARN, never credentials. OCI registration is rejected until
an OCI authentication and identity-verification flow is implemented.

## AWS connection check

The AWS connection checks and service clients use the explicit AWS SDK profile configured by
`cloud-monitoring.aws.credentials-profile` (default `cloud-monitoring-java-login-sdk`), so the
identity checked by STS is the same profile the local sign-in flow refreshes.
For local development, the Accounts page can start Builder ID sign-in through the AWS CLI.
The CLI opens the browser for authentication (including MFA when configured), and the app
never requests or stores AWS passwords, MFA codes, or access keys. The VS Code launch configuration uses
`cloud-monitoring-java-login-sdk`. That source identity is used directly for its own account; for
a different account or a different target role, the app calls STS `AssumeRole` and uses the returned
temporary credentials for verification and Cost Explorer requests. If an override ARN identifies
the role already active in the source identity, the app verifies that identity without attempting
to assume the same role again.

The app-initiated sign-in uses the `cloud-monitoring-java-login` profile and requires AWS CLI
version 2.32.0 or later. The SDK profile `cloud-monitoring-java-login-sdk` exports credentials from
that login profile. Set up
the profiles as follows if they are not already configured:

```sh
aws login --profile cloud-monitoring-java-login --region us-east-1
aws configure set credential_process \
  'aws configure export-credentials --profile cloud-monitoring-java-login --format process' \
  --profile cloud-monitoring-java-login-sdk
aws configure set region us-east-1 --profile cloud-monitoring-java-login-sdk
AWS_PROFILE=cloud-monitoring-java-login-sdk mvn spring-boot:run
```

The CLI manages the Builder ID session and source credentials; the app does not store credentials.
The login button is for local development only and is disabled if the application binds to a
non-loopback address. You can sign in and verify an account before creating an app organization;
an organization is required only to register the verified account. When sign-in succeeds, the app
displays the verified caller identity and checks the account ID and target role entered in the form.
For cross-account access, the source role must be allowed to call `sts:AssumeRole` on each target
role, and each target role's trust policy must allow the source role. The target role also needs
the read-only service permissions required for the APIs the app calls. This is a local-development
setup. Never paste access keys into the API or commit credentials to the project.

With an AWS account already registered, call:

```http
POST /api/v1/accounts/{accountId}/connection-test
```

For the source account without an override, the check calls STS `GetCallerIdentity`. If an override
matches the role already active in the source identity, it verifies the current identity; otherwise
it calls STS `AssumeRole` and verifies the returned assumed-role account. Neither path reads cloud
resources or persists temporary credentials. AWS region defaults to `us-east-1` and can be
overridden with `cloud-monitoring.aws.region`. The endpoint is a local development feature; do not
expose the unauthenticated application to a network.

## AWS activity

The Activity page combines successful and failed `ConsoleLogin` events and selected STS
login/session events (`AssumeRole`, `AssumeRoleWithSAML`, `AssumeRoleWithWebIdentity`,
`GetSessionToken`, and `GetFederationToken`) with CloudTrail management events marked as
write/change operations. Read-only management calls and AWS service-to-service role sessions are
excluded. The timeline supports All activity, Sign-ins, and Admin changes views, with filters for
time range, category, account, Region, result, and a search across actor, role, action, resource,
and source IP.

Selecting a row displays the identity and role recorded by CloudTrail, source identity when
available, resource, source IP, client, event ID, request parameters, response, and errors. For
assumed roles CloudTrail may identify the role session rather than the human user; the interface
shows the recorded ARN/session rather than guessing. Admin changes are grouped as Identity &
access, Security & network, or Resources. The Activity API returns at most 500 most recent events.
Read this feed from `GET /api/v1/activity/events?limit=500`; the former
`GET /api/v1/activity/logins` path remains available as an alias.

STS requests from the app include a `cloud-monitoring` user-agent prefix, and role assumptions use
a `cloud-monitoring-` role session name so app-generated activity can be distinguished from other
clients. Routine `GetCallerIdentity` checks are not login events and are excluded. The poller runs
every 30 seconds; open browser pages check for activity updates every 15 seconds. Sign-ins remain
visible in Activity and do not trigger important-alert notifications.

CloudTrail Event History is regional and retains up to 90 days of management events. This is not a
universal authentication log: it does not record users signing into the Cloud Monitor UI or
external identity providers that are not integrated. Those sources require application
authentication/audit logging or a provider-specific integration. The source or target account role
needs `cloudtrail:LookupEvents`; for automatic discovery of all enabled AWS Regions, it also needs
`ec2:DescribeRegions`. If region discovery or lookup is denied, the app displays a partial-coverage
warning. No trail or data-event selector is required for these management events.

## Daily AWS cost data (manual refresh)

The app can manually retrieve current-month daily `UnblendedCost` data for an AWS account
registered in H2:

```http
POST /api/v1/accounts/{accountId}/costs/refresh
```

This makes one Cost Explorer `GetCostAndUsage` request (currently $0.01) using the registered
account's source credentials or configured target role. Results are saved by account and date,
so repeated refreshes update the cached days rather than creating duplicate entries. No
background refresh runs. To read cached data without another AWS request:

```http
GET /api/v1/accounts/{accountId}/costs/daily?start=2026-11-01&end=2026-11-30
```

`end` is inclusive on this read endpoint. Cost Explorer's current-day data may be estimated or
delayed, and these usage-cost figures are not a generated invoice or final amount due. For a
different AWS account, the registered target role must trust the source role and grant the
Cost Explorer permission described below.

## Billing dashboard and report history

Open `http://127.0.0.1:8080/` for the local billing dashboard. Select a registered account and
choose **Generate bill** to create a cost report with:

- Current month-to-date `UnblendedCost`.
- A month-end estimate combining current month-to-date cost with Cost Explorer's forecast
  for the remaining days of the month.
- The previous completed month's cost.
- Previous-month cost through the matching calendar day.

This is a cost summary, not an invoice. A report's first generation for an AWS account on a UTC
date is saved in H2; further generations for that same account and date return the saved first
snapshot without another Cost Explorer call. `GET /api/v1/accounts/{accountId}/billing/reports`
returns saved history (up to 365 entries). Since H2 is in-memory, report history is cleared when
the app stops.

The first report may make two Cost Explorer requests (`GetCostAndUsage` and `GetCostForecast`),
currently about $0.02 total. No automatic refresh runs. The read-only AWS role needs
`ce:GetCostAndUsage` and `ce:GetCostForecast`; the report generation endpoint returns an error
instead of pretending a missing permission succeeded. Forecasts may be unavailable until AWS has
enough historical data.

## Detailed service costs and Free Tier usage

The Billing page has a **Service costs and Free Tier usage** section. Load either dataset
explicitly after selecting an account; changing the date range or using the filters does not
automatically call AWS. Service costs are grouped by AWS service and usage type for the inclusive
date range, then aggregated across daily results. The table shows `UnblendedCost`, including
negative credits or adjustments and zero-valued groups returned by Cost Explorer. It does not
list deployed resources, and a missing cost row is not evidence that a service is free.

The Free Tier table is a separate AWS API result showing reported offers, actual month-to-date
usage, forecast usage, and each offer's limit. It is not a complete list of all services that
might be free. These offers must not be interpreted as a replacement for the billed-cost table.

The API endpoints are:

```http
GET /api/v1/accounts/{accountId}/billing/cost-breakdown?start=2026-11-01&end=2026-11-30
GET /api/v1/accounts/{accountId}/billing/free-tier-usage
```

The application caches each account/date-range result for one hour in memory. Select **Bypass
1-hour cache** to force another AWS request; Cost Explorer requests may incur charges (grouped
results can require multiple pages). Filtering already-loaded results is local and does not make
another AWS request. Restarting the app clears this cache. Cost Explorer data can be delayed by
24 hours or more, and current-period data may be estimated; the API exposes retrieval time and
AWS's estimated flag.

The target role needs `ce:GetCostAndUsage` for service costs and
`freetier:GetFreeTierUsage` for Free Tier data, in addition to the permissions required for the
existing report endpoints. A missing permission is returned as an API error; the UI does not
silently replace it with an empty result.

## AWS resource inventory

Open `http://127.0.0.1:8080/resources.html`, select a registered AWS account, and search its
AWS Resource Explorer view. The default query `*` returns indexed resources; Resource Explorer
query syntax (for example `service:ec2`) can narrow the AWS search. Service, type, Region, and text
filters then apply locally without another AWS request. Results are cached in memory for 15 minutes;
select **Bypass 15-minute cache** to refresh.

The endpoint is:

```http
GET /api/v1/accounts/{accountId}/resources?query=*&refresh=false
```

The app calls `Search` in `cloud-monitoring.aws.resource-explorer.region`; by default this uses
`cloud-monitoring.aws.region` (currently `us-east-1`). The selected account needs a default
Resource Explorer view in that Region and the role used by the app needs
`resource-explorer-2:Search` access to that view. The app does not create indexes, views, or a
service-linked role. Configure Resource Explorer from the AWS console. For cross-Region results,
configure an aggregator index in the search Region and enable Resource Explorer indexing in each
Region whose resources should be included.

This is an inventory of resources visible to the selected view, not a live health check or a
guaranteed complete list of every resource. Results depend on index coverage and view filters;
Resource Explorer returns at most 1,000 matches per query. `Last reported to index` is when
Resource Explorer last refreshed its record, not a resource health timestamp.

## Important alerts

Open `http://127.0.0.1:8080/alerts.html` to view and configure in-app alerts for each linked AWS
account. The defaults enable successful network/security changes, resource deletions, sensitive IAM
changes, and sustained EC2 CPU usage at 90%. Routine sign-ins are deliberately excluded. Resource
deletions and changes that can disable CloudTrail or alter critical resources are marked critical.
Alerts can be acknowledged or dismissed; they are not sent by email or SMS.
Enable any combination of built-in rules for the selected AWS account. Saving replaces that account's
current rule settings; it does not create custom rules or Activity filters.

The CPU monitor checks running EC2 instances across enabled Regions every five minutes and raises an
alert only when each of the latest two five-minute CPU averages meets the configured threshold. This
works with EC2's default five-minute metric publishing interval; detailed monitoring is not required.
It needs `ec2:DescribeRegions`, `ec2:DescribeInstances`, and `cloudwatch:GetMetricData`. Missing
permissions are shown as monitoring warnings in the Alerts page.

A monthly budget is optional. When configured, it is checked against the actual and forecast values
in the existing daily billing report, including when that day's saved report is reused. It makes no
additional Cost Explorer calls; generate the report to refresh the budget evaluation. Actual spend
at or above budget is critical, while a forecast reaching budget is high severity.

Alert rules and alert history are currently kept in memory and reset when the app restarts. The
Alerts API is:

```http
GET  /api/v1/alerts
GET  /api/v1/alerts?includeClosed=true
GET  /api/v1/alerts/rules
PUT  /api/v1/alerts/rules/{accountId}
POST /api/v1/alerts/{alertId}/acknowledge
POST /api/v1/alerts/{alertId}/dismiss
```

Run the test suite with:

```sh
mvn test
```

## Architecture

The application will grow around provider-neutral domain concepts and explicit integration
boundaries, so cloud-specific code does not leak into dashboard or business logic:

- **API**: HTTP endpoints and request/response mapping.
- **Application**: use cases coordinating reads and writes.
- **Domain**: cloud accounts, activity events, costs, and alerts independent of any vendor.
- **Infrastructure**: persistence and provider adapters (AWS, OCI, and others).

Keep integrations read-only by default and isolate each provider behind an adapter. Avoid
persisting long-lived cloud credentials; prefer provider-supported delegated, least-privilege
access when account connections are introduced.

## Incremental delivery

1. **Foundation**: Java 8/Spring Boot application and health check.
2. **Account registry (current)**: create app-only organization groupings and validate AWS account
   identity before registration; other providers need their own verification flow.
3. **AWS access and billing (current)**: verify the source profile, assume each configured
   read-only target role, and manually refresh cost data for that account.
4. **Activity**: ingest administrative/login events across the registered AWS accounts.
5. **Important alerts**: surface high-impact administrative, CPU, and budget conditions with
   per-account rules.
6. **AWS resource inventory**: discover indexed resources read-only through Resource Explorer.

Each slice should have focused tests and be independently debuggable before the next is added.
