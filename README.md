# Cloud Monitoring

Cloud Monitoring is a local web application for checking basic activity, costs, alerts, and
indexed resources in AWS accounts. It is designed as a small, understandable starting point:
connect an AWS identity, register accounts, and use one dashboard instead of switching between
AWS pages for every check.

**Current scope:** AWS features are implemented. OCI is shown as a future provider but cannot be
connected yet. This is a local development application, not a hosted or production-ready
multi-user security product.

Repository: <https://github.com/shetty49/cloud-infra-monitoring>

## What this application does

| Area | What you can do |
| --- | --- |
| Accounts | Create local organization labels, verify an AWS account, and register it with a display name and optional IAM role ARN. |
| Sign-in | Start AWS CLI sign-in from the Accounts page and verify the resulting AWS identity. The app does not ask for AWS passwords, MFA codes, or access keys. |
| Activity | Review selected AWS console sign-ins, role/session events, and CloudTrail management changes across registered accounts. |
| Billing | Generate a daily cost summary, view AWS Cost Explorer service/usage-type costs, and view reported Free Tier offer usage. |
| Alerts | Review important successful changes, sustained EC2 CPU usage, and optional monthly budget conditions. Acknowledge or dismiss alerts. |
| Resources | Search resources indexed by AWS Resource Explorer and refine the results in the browser. |
| Architecture | Explore account/Region-specific network configuration, indexed services, and the app's observed AWS API endpoints. |

This app reads AWS data through AWS APIs. It does not create, modify, or delete AWS resources.
The only AWS role operation is `sts:AssumeRole` when you connect a target account through a role.

## Important limitations — read before connecting accounts

- **Local only:** the app binds to `127.0.0.1` and has no application sign-in, user accounts,
  authorization, or tenant isolation. Do not expose it to the internet, a shared network, or
  untrusted users.
- **Storage:** the account registry and billing snapshots are stored in PostgreSQL and survive
  restarts. Activity, alert rules, alerts, and caches are still held in memory and are cleared on
  restart.
- **AWS account setup is not automated:** this app can verify and use an existing IAM role, but
  it does not create target-account roles, change trust policies, enable AWS services, or connect
  AWS Organizations for you. An AWS administrator must prepare cross-account access.
- **Not a complete security product:** CloudTrail Event History and the selected event types do
  not represent every sign-in or security signal. The app does not monitor sign-ins to this
  application or to external identity providers.
- **No external notifications:** alerts appear in the web UI. The app does not send email, SMS,
  Slack, or pager notifications.
- **AWS only today:** OCI registration is disabled until an OCI identity-verification and service
  integration are implemented.
- **Network coverage is partial:** the topology shows supported AWS configuration where permitted,
  not observed traffic or proof of reachability. Network ACLs and host firewalls are not collected.
  App endpoint/DNS observations are a separate view.
- **Billing is an estimate/view of AWS data, not an invoice:** Cost Explorer data can be delayed,
  estimated, or adjusted later.

## How the account model works

There are two different things called an “organization” in this project:

1. A **Cloud Monitoring organization** is a local label used to group accounts in this app. For
   example, you might create `Engineering` or `Sandbox`.
2. An **AWS Organization** is an AWS service for centrally managing AWS accounts. This app does
   not create, query, or manage AWS Organizations.

The app also assigns each registered account a local record ID. In API URLs, `{accountId}` means
that local record ID, **not** the AWS 12-digit account number. The UI shows the AWS account number
and uses the local ID behind the scenes.

For an AWS account:

- The **AWS account ID** is the 12-digit number identifying the AWS account.
- A **role ARN** identifies an IAM role in that account, for example
  `arn:aws:iam::123456789012:role/CloudMonitoringReadOnly`.
- The app uses the AWS identity on the computer running the app as its source identity.
- For a different account, it asks AWS STS to assume the configured role and uses the temporary
  role credentials for read-only monitoring calls.
- If no role ARN is supplied, the app looks for the configured default role name,
  `CloudMonitoringReadOnly`, in the target account. For the source account itself, an explicit
  target role is not required when the signed-in identity already belongs to that account.

## Requirements

Install these on the computer where the app will run:

1. **Java Development Kit (JDK) 8.** Check with `java -version`. Maven must also use Java 8; check
   the Java version printed by `mvn -version`. See [Adoptium's Java downloads](https://adoptium.net/temurin/releases/?version=8)
   or your organization's approved JDK source.
2. **Apache Maven 3.6 or newer.** Check with `mvn -version`. See the
   [Maven installation guide](https://maven.apache.org/install.html).
3. **AWS CLI version 2.32.0 or newer** for the in-app AWS sign-in button. Check with
   `aws --version`. Install or update it using the
   [AWS CLI installation guide](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html).
4. An AWS identity that can sign in through `aws login`. Use a dedicated, non-root identity. The
   identity may need the AWS-managed `SignInLocalDevelopmentAccess` policy; ask your AWS
   administrator if sign-in is denied.
5. Network access from the computer to AWS APIs used by the features you enable.

The commands below use a macOS/Linux shell. On Windows, use the equivalent PowerShell syntax and
make sure Maven and the app use the intended JDK 8.

## Database (PostgreSQL)

Start a local PostgreSQL with Docker before the app (data lives in the `pgdata` volume):

```bash
docker compose up -d
```

Flyway creates the tables on startup. Add a new `V2__description.sql` file for each later schema
change; Hibernate only validates the schema (`ddl-auto=validate`). On AWS, point `DB_URL`,
`DB_USERNAME`, and `DB_PASSWORD` at an RDS instance or a separate EC2 PostgreSQL.

## Docker image and CI

The [workflow](.github/workflows/docker-publish.yml) runs the tests and, on every push to `main`,
pushes `<dockerhub-user>/<image-name>:latest` and `:<short-sha>` to Docker Hub. An optional third
job SSHes into your EC2 host and restarts the container; it only runs when the repository variable
`DEPLOY_TO_EC2` is `true`.

### One settings file

All deployment values live in one git-ignored file:

```bash
cp deploy/deploy.env.example deploy/deploy.env   # then fill it in
```

It holds the Docker Hub username/token, image name, GitHub repo and branch, the database
connection, AWS settings, and the optional EC2 deploy settings. Then:

```bash
scripts/publish.sh "Describe your change"
```

The script validates the file, uploads the CI secrets and variables with the GitHub CLI (`gh`,
if installed and logged in; otherwise add `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` under the
repository's Settings > Secrets and variables > Actions), runs `mvn verify` (skip with
`SKIP_TESTS=1`), commits everything with your message, and pushes, which triggers CI.

### Running on EC2

Copy `deploy/docker-compose.prod.yml` and your `deploy/deploy.env` to `~/cloud-monitoring` on the
host (as `docker-compose.prod.yml` and `deploy.env`). The compose file starts PostgreSQL next to
the app (data in the `pgdata` volume), so you only choose a `DB_PASSWORD`; set `DB_URL` only to use
RDS or a separate database host. Never commit the password; `deploy.env` is git-ignored. Then:

```bash
docker compose --env-file deploy.env -f docker-compose.prod.yml up -d
```

The container binds `0.0.0.0` (`SERVER_ADDRESS`). The app has no login, so restrict the security
group to your own IP.

For a complete, explained walkthrough (VPC, security groups, IAM, RDS, EC2, DNS/HTTPS), see
[docs/aws-deployment.md](docs/aws-deployment.md).

### AWS credentials and extra accounts on EC2

Browser sign-in needs the AWS CLI and a local browser, so the Accounts page hides it when the app
is not bound to localhost. On EC2 the app uses the instance role (or `AWS_ACCESS_KEY_ID` /
`AWS_SECRET_ACCESS_KEY` if set). Credential order is: the local sign-in profile, then environment
variables, then the instance role. To monitor any AWS account from EC2:

1. In the target account, create the read-only role (default name `CloudMonitoringReadOnly`).
2. Add a trust policy allowing the EC2 instance role's ARN to `sts:AssumeRole`.
3. Give the instance role `sts:AssumeRole` on that role ARN.
4. On the Accounts page enter the account ID (and role ARN if the name differs), choose
   **Verify AWS access**, then **Add account**.

## Start the application

### 1. Clone the repository

```sh
git clone https://github.com/shetty49/cloud-infra-monitoring.git
cd cloud-infra-monitoring
```

### 2. Check Java, Maven, and AWS CLI

```sh
java -version
mvn -version
aws --version
```

If `mvn -version` reports a Java version other than 1.8, configure `JAVA_HOME` to point to your
JDK 8 installation before starting Maven. For example, on macOS, find installed JDKs with:

```sh
/usr/libexec/java_home -V
```

Then set `JAVA_HOME` to the path for JDK 8 in your shell. Do not use the project’s compiled
`target/classes` folder as a standalone Java classpath; that omits Spring and AWS dependencies.
Use Maven or the packaged JAR instead.

### 3. Configure the AWS CLI profiles used by the app

The application uses two profile names:

- `cloud-monitoring-java-login` is the profile passed to `aws login`.
- `cloud-monitoring-java-login-sdk` is the AWS SDK profile. It obtains short-lived credentials
  from the first profile through AWS CLI’s `credential_process`.

Create/configure the SDK profile once:

```sh
aws configure set credential_process \
  'aws configure export-credentials --profile cloud-monitoring-java-login --format process' \
  --profile cloud-monitoring-java-login-sdk
aws configure set region us-east-1 --profile cloud-monitoring-java-login-sdk
```

This does not put AWS credentials in the project. The AWS CLI manages the sign-in session in your
local AWS configuration. Do not paste credentials into the app, source files, or this repository.

### 4. Start the app

```sh
mvn spring-boot:run
```

Wait until Spring Boot reports that it has started. In another browser tab, open:

- Dashboard: <http://127.0.0.1:8080/>
- Accounts: <http://127.0.0.1:8080/accounts.html>
- Activity: <http://127.0.0.1:8080/activity.html>
- Resources: <http://127.0.0.1:8080/resources.html>
- Architecture: <http://127.0.0.1:8080/architecture.html>
- Alerts: <http://127.0.0.1:8080/alerts.html>
- Health check: <http://127.0.0.1:8080/actuator/health>

To stop the app, return to the terminal and press **Ctrl+C**.

## First-time setup in the app

### Connect the AWS account used to sign in

1. Open **Accounts**.
2. Choose **Sign in to AWS and verify**. You can do this before creating an organization.
3. Complete the AWS browser sign-in, including MFA if AWS asks for it. The app starts the local
   AWS CLI process and checks the caller identity with AWS STS.
4. Confirm the displayed account ID is the account you intend to use.
5. Create a local organization label, such as `Personal` or `Engineering`.
6. In **Register a cloud account**, select the organization, choose **AWS**, enter the AWS
   account ID, and give it a recognizable name.
7. Leave the role ARN blank if this is the same account as the verified source identity and you
   want to use that identity directly. Otherwise, prepare a target role first (see
   [Connect another AWS account](#connect-another-aws-account)).
8. Select **Verify account**, review the result, then select **Add account**.
9. Open the **Dashboard**, **Activity**, **Resources**, or **Alerts** page and choose the
   registered account where prompted.

### Connect another AWS account

The app cannot create a role in another account. For each target account, an AWS administrator
must create or approve a role and configure its trust and permissions. This is a one-time AWS
setup per target account; afterward, you can register the role in the app.

1. **Find the source identity.** Sign in on the Accounts page and note the verified source
   account. If you do not know which IAM user or role the CLI uses, ask your AWS administrator
   to identify it.
2. **Sign in to the target account** using an AWS identity allowed to manage IAM roles.
3. In the AWS console, open **IAM → Roles → Create role**. Choose **AWS account** as the trusted
   entity type and enter the source AWS account ID. This creates the target side of the trust
   relationship. For tighter trust, have an administrator restrict the trust to the specific
   source IAM user or role instead of every identity in that account.
4. On the role's **Add permissions** step, add a read-only permissions policy for the features
   you will use. Use the action names in [AWS permissions by feature](#aws-permissions-by-feature)
   and your organization's resource-scoping standards. Do not attach `AdministratorAccess`.
5. Name the role `CloudMonitoringReadOnly` to use the app's default, or choose another name.
   Create the role and copy its complete role ARN from the role summary page.
6. In the **source account**, allow the source IAM identity or permission set to call
   `sts:AssumeRole` on that target role. Both sides are required: the source needs permission to
   assume the role, and the target role must trust the source.
7. Return to **Accounts**, create or select a local organization label, enter the target AWS
   account's 12-digit ID, and paste the target role ARN if it is not the default role.
8. Select **Verify account**. The app asks STS to assume the target role and checks that AWS
   returned the account ID you entered.
9. Select **Add account**. The registered account should now be available in the dashboard and
   monitoring pages.

To remove an account, choose **Remove** in the registered accounts table and confirm. The app
deletes that account's local billing records, activity, alerts, cached inventory, and network
observations. This does not delete AWS resources, revoke roles, or sign out the shared AWS profile.
Other registered accounts and the organization remain unchanged.

If the role ARN is blank, the app constructs
`arn:aws:iam::<target-account-id>:role/CloudMonitoringReadOnly`. If your role has a different
name or path, enter its complete IAM role ARN. The account ID embedded in the ARN must match the
account ID field. For AWS's guided background on this setup, see the
[cross-account role tutorial](https://docs.aws.amazon.com/IAM/latest/UserGuide/tutorial_cross-account-with-roles.html)
and [IAM security best practices](https://docs.aws.amazon.com/IAM/latest/UserGuide/best-practices.html).

### Multi-account and multi-user behavior

You can register multiple AWS accounts under one or more local organization labels. Each account
uses the source credentials on the computer running Cloud Monitoring, plus that account’s
configured role when needed. This is **not** automatic AWS Organizations discovery: add each
account yourself, and arrange each target role’s access separately.

This local version is intended for one trusted operator on one computer. It does not provide
shared-user login, per-user permissions, or safe multi-tenant separation.

## AWS permissions by feature

Give only the permissions needed for the features you intend to use. These are AWS IAM action
names the app calls; they are not an instruction to grant administrator access. The role’s trust
relationship and the source identity’s `sts:AssumeRole` permission are separate requirements.
Have an AWS administrator review your organization’s permission and resource-scoping standards.

| Feature | Required AWS access |
| --- | --- |
| Verify the source identity | The app calls STS `GetCallerIdentity` to confirm who signed in. |
| Verify/use a cross-account role | Source identity: `sts:AssumeRole` for the target role. Target role: trust the source identity. |
| Activity timeline | `cloudtrail:LookupEvents`; `ec2:DescribeRegions` is used to discover enabled Regions. |
| Daily billing report and daily cost data | `ce:GetCostAndUsage`; reports also use `ce:GetCostForecast`. |
| Service cost breakdown | `ce:GetCostAndUsage`. |
| Free Tier usage | `freetier:GetFreeTierUsage`. |
| Resource inventory | `resource-explorer-2:Search` and a usable default Resource Explorer view in the configured search Region. |
| Architecture network topology | `ec2:DescribeRegions`, `ec2:DescribeVpcs`, `ec2:DescribeSubnets`, `ec2:DescribeRouteTables`, `ec2:DescribeSecurityGroups`, `ec2:DescribeInternetGateways`, `ec2:DescribeNatGateways`, `ec2:DescribeVpcEndpoints`, `ec2:DescribeTransitGateways`, `ec2:DescribeTransitGatewayAttachments`, `ec2:DescribeTransitGatewayRouteTables`, `ec2:SearchTransitGatewayRoutes`, `ec2:DescribeNetworkInterfaces`, `ec2:DescribeInstances`, `ec2:DescribeNetworkAcls`, `elasticloadbalancing:DescribeLoadBalancers`, `elasticloadbalancing:DescribeListeners`, `elasticloadbalancing:DescribeTargetGroups`, `elasticloadbalancing:DescribeTargetHealth`, and `rds:DescribeDBInstances` (the last seven power the flow diagram). |
| EC2 CPU alerts | `ec2:DescribeRegions`, `ec2:DescribeInstances`, and `cloudwatch:GetMetricData`. |

Cost Explorer and Free Tier APIs are called in `us-east-1`. Resource Explorer uses
`cloud-monitoring.aws.resource-explorer.region`, which defaults to the general AWS Region
setting. Activity and CPU checks discover enabled Regions; if `ec2:DescribeRegions` is missing,
the app warns and falls back to the configured default Region, so coverage is partial.

When monitoring the same account as the signed-in identity without assuming another role, that
source identity needs the applicable feature permissions listed above. For a different account,
grant the data permissions to the target role; keep the source identity's cross-account
`sts:AssumeRole` permission scoped to the intended target role.

The app does not enable CloudTrail, Cost Explorer, Resource Explorer, or EC2 detailed monitoring.
Enable Cost Explorer in the AWS billing console before requesting billing data if it is not
already enabled. Resource Explorer must already have indexing and a default view configured in
the target account. For Resource Explorer searches, enable indexing in the Regions you need and
configure a default view in the search Region; use an aggregator index for multi-Region results.

## Using each page

### Dashboard — cost report

Open <http://127.0.0.1:8080/> and select an AWS account, then choose **Generate bill**. The
summary contains:

- **Current month cost:** month-to-date AWS `UnblendedCost`.
- **Predicted cost:** current month-to-date cost plus Cost Explorer’s forecast for the rest of
  the month, when AWS has enough history to provide a forecast.
- **Last month:** the previous completed calendar month.
- **Last month this time:** last month through the matching day of the month.

The app stores the first report generated for an account on a UTC calendar day. Generating again
that day reuses the saved snapshot; it does not refresh the AWS cost data. The report history
shows up to 365 saved snapshots, subject to the PostgreSQL database being available.

#### Service costs and Free Tier usage

These are separate datasets. Select an account, choose the date range, then explicitly load
**Service costs** or **Free Tier usage**. Changing the date range and filtering already-loaded
rows in the browser does not call AWS again.

- Service costs are grouped by AWS service and usage type for the selected inclusive date range.
  They show `UnblendedCost`, including credits/adjustments returned by Cost Explorer.
- Free Tier usage shows offers reported by AWS, actual and forecast usage, and offer limits. It
  is not a complete list of all potentially free services and is not a bill.
- Results are cached in memory for one hour. Select **Bypass 1-hour cache** to request fresh data.

#### Cost freshness and possible charges

Cost Explorer data is not real-time and can be delayed by 24 hours or more. Current-period
values can be estimated and AWS may later adjust them. Cost Explorer API requests may incur
charges; check current [AWS Cost Explorer pricing](https://aws.amazon.com/aws-cost-management/aws-cost-explorer/pricing/)
before repeatedly forcing refreshes. The app does not generate an invoice or calculate the
final amount due.

### Activity — sign-ins and administrative changes

Open <http://127.0.0.1:8080/activity.html>. The page combines:

- AWS `ConsoleLogin` events, including successful and failed logins.
- Selected role/session events: `AssumeRole`, `AssumeRoleWithSAML`,
  `AssumeRoleWithWebIdentity`, `GetSessionToken`, and `GetFederationToken`.
- CloudTrail management events marked as write/change events. Read-only management calls and
  AWS service-to-service role sessions are excluded.

Use the **All activity**, **Sign-ins**, and **Admin changes** views and filters for time range,
category, account, Region, result, and text search. Select a row to inspect the identity/role,
source IP, client, resource, event ID, request parameters, response, and errors recorded by
CloudTrail. An assumed-role event may identify a role session rather than the human who started
it; the app displays the recorded identity and does not guess the person.

The app checks registered AWS accounts every 30 seconds and the open browser page refreshes its
activity data periodically. The activity type and the **Include Cloud Monitor activity** checkbox
are applied before the newest 500 events are selected; other filters search those loaded events.
The checkbox is off by default to keep the app's own role sessions from crowding out human activity.
CloudTrail Event History retains up to 90 days of management events. The app reads this Event History;
it does not require you to create a trail for these management-event lookups. Recent activity is
checked first, and older history is loaded in bounded pages per Region per polling cycle. A separate
write-event backfill helps administrative changes appear before the full history has loaded. The page
indicates when older history is still loading. Subsequent scans overlap to catch late events.

This is not a universal authentication log. It does not capture sign-ins to the Cloud Monitoring
web page, third-party identity-provider events that are not in CloudTrail, or CloudTrail data
events such as every object read. Sign-ins appear in Activity but do not by themselves create an
important alert.

### Alerts — important conditions

Open <http://127.0.0.1:8080/alerts.html>. Alert rules are configured per registered AWS account.
Defaults enable:

- Successful network/security configuration changes.
- Resource deletions.
- Selected sensitive IAM identity/access changes.
- Sustained EC2 CPU at or above 90%.

The CPU threshold can be changed from 1% to 100%. An alert is raised only when both of the latest
two consecutive five-minute CPU averages meet the threshold (about ten minutes). The CPU monitor
checks running instances across enabled Regions every five minutes by default. Newly launched
instances may not have enough metric history yet.

An optional monthly budget can raise a **high** alert when the forecast reaches the budget and a
**critical** alert when actual month-to-date cost reaches it. Budget evaluation happens when a
daily billing report is generated or its saved snapshot is reused. It does not make an extra
Cost Explorer request.

Activity alerts are evaluated for newly discovered recent events, not historical backfill; an empty
alert list can mean no enabled rule has matched. Alerts can be acknowledged or dismissed. Dismissing an alert is not the same as fixing the
underlying AWS condition. Some critical actions include disabling/stopping CloudTrail, changing
role trust, changing access keys, or deleting critical resources. CPU and budget alerts update as
the condition changes. The page also displays monitoring warnings when permissions or AWS
services prevent a check from completing.

Alerts, alert history, and rule settings are in memory and disappear when the app stops.

### Resources — indexed AWS inventory

Open <http://127.0.0.1:8080/resources.html>, select an AWS account, and search the account’s
AWS Resource Explorer view. The default query is `*`; Resource Explorer syntax such as
`service:ec2` can narrow the AWS-side search. The page’s service, Region, resource type, and
text filters refine the loaded results locally.

Results are cached for 15 minutes. Select **Bypass 15-minute cache** to search AWS again. The
search returns at most 1,000 resources. Resource Explorer’s index and view determine what can be
found, so this is not a complete live inventory or a health check. “Last reported to index” is
the index report time, not the resource’s health or last-modified time.

The app does not configure Resource Explorer. Enable it and set up a default view in the search
Region in AWS first. To search across Regions, configure an aggregator index in that Region and
enable indexing in the Regions you want included.

### Architecture — network, services, and app connections

Open <http://127.0.0.1:8080/architecture.html>, select a registered AWS account and Region, and
choose a view:

- **Network topology:** discovered VPCs contain Availability Zones and subnets. Each subnet shows
  its explicit route-table association, or its VPC's main route table when the association is
  implicit. Attached internet gateways, NAT gateways, VPC endpoints, transit gateways, attachments,
  transit gateway route tables, and network interfaces are shown when AWS reports them. Select,
  hover, or keyboard-focus a resource to inspect its details, including route destinations and
  targets, interface IP addresses, and security-group inbound/outbound rules. Expand a VPC's
  configuration to inspect its route tables and security groups even if unattached.
- **Service inventory:** resources owned by the selected account in the chosen Region or global
  scope, as indexed by Resource Explorer. Resources are grouped by service, not connected by
  invented dependency arrows or assigned guessed application tiers.
- **App API connections:** endpoints contacted by this monitoring app for the selected account.
  Select, hover, or keyboard-focus an endpoint for its service, hostname, port, operations, result,
  and recent DNS answers. **Refresh DNS observations** asks the local resolver for fresh answers.

Network discovery is read-only, cached for one minute per account and Region, and refreshed while
the page is open; **Refresh AWS discovery** bypasses the cache. Service inventory uses the separate
15-minute Resource Explorer cache and its indexing/aggregator coverage; on that tab the refresh
button also bypasses this cache. Inventory is limited to 1,000 returned results and can be
incomplete; warnings and truncation are shown. Individual network operations can fail independently:
the page identifies missing permissions or other AWS failures instead of treating inaccessible
resources as absent. Organization SCPs can deny calls even when the role has an IAM allow.

These are configuration and inventory views, not a network reachability analyzer or observed
traffic. Route entries do not establish which path traffic actually took; a subnet with an internet
route is not necessarily reachable. Network ACLs, peering details, transit gateway route-table
associations and propagation, load balancer target groups, application dependencies, and complete
cross-account topology are not yet collected. Network interfaces show placement, not an inferred
application architecture. AWS explains [subnet route tables](https://docs.aws.amazon.com/vpc/latest/userguide/subnet-route-tables.html)
and [transit gateways](https://docs.aws.amazon.com/vpc/latest/tgw/what-is-transit-gateway.html);
its [architecture icons](https://aws.amazon.com/architecture/icons/) are a reference for diagram
conventions.

The shared AWS SDK interceptor records the local account record ID, service name, operation,
endpoint scheme/hostname/port, timestamps, outcome, and HTTP status when available. The ID is
Cloud Monitoring's local ID, not the AWS account number. It does not record request paths, query
strings, headers, credentials, or request/response bodies. Observations and DNS answers live only
in memory and reset on restart. A failed DNS lookup or missing endpoint observation is shown as
such; the app does not substitute guessed AWS IP addresses.

The browser-to-app line represents the configured local listener, not a capture of incoming
browser sessions. Observed AWS endpoint hostnames and DNS answers do not prove that a firewall
allows traffic to those addresses.
AWS's published [service endpoints](https://docs.aws.amazon.com/general/latest/gr/rande.html)
and [IP address ranges](https://docs.aws.amazon.com/vpc/latest/userguide/aws-ip-ranges.html)
are dynamic references, not a complete list of every service's current DNS answers or your
network's allow rules.

### Accounts — local account registry

Open <http://127.0.0.1:8080/accounts.html> to create local organization labels, sign in, verify
AWS identity, register accounts, and see all registered accounts. The connection check verifies
identity; it does not test every service permission required by billing, activity, resources, or
alerts. Each feature can still report a permission warning/error when you first use it.
This version does not provide account edit or delete controls.

## API reference

All endpoints are local and currently have no application authentication. Keep the service
bound to localhost. In these paths, `{accountId}` is the Cloud Monitoring account record ID
returned by `GET /api/v1/accounts`, not the AWS 12-digit account number.

### Organizations and accounts

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/v1/organizations` | Create a local organization label. JSON: `{"name":"Engineering"}`. |
| `GET` | `/api/v1/organizations` | List local organization labels. |
| `POST` | `/api/v1/aws/connection-check` | Verify a 12-digit AWS account ID and optional role ARN before registration. |
| `POST` | `/api/v1/organizations/{organizationId}/accounts` | Verify and register an AWS account under a local organization. |
| `GET` | `/api/v1/organizations/{organizationId}/accounts` | List accounts under one local organization. |
| `GET` | `/api/v1/accounts` | List all registered accounts. |
| `DELETE` | `/api/v1/accounts/{accountId}` | Remove an account and its locally stored monitoring data. |
| `POST` | `/api/v1/accounts/{accountId}/connection-test` | Verify access for a registered account. |
| `GET` | `/api/v1/architecture/network?accountId={accountId}` | Read the listener and endpoint observations for one registered local account ID. |
| `GET` | `/api/v1/architecture/network?accountId={accountId}&refreshDns=true` | Refresh DNS answers for that account's observed endpoint hostnames. |
| `GET` | `/api/v1/architecture/topology?accountId={accountId}&region=us-east-1&refresh=false` | Discover supported AWS network configuration in an enabled Region; `refresh=true` bypasses the one-minute cache. |

Example request to verify an account before registration:

```sh
curl -X POST http://127.0.0.1:8080/api/v1/aws/connection-check \
  -H 'Content-Type: application/json' \
  -d '{"providerAccountId":"123456789012","roleArn":"arn:aws:iam::123456789012:role/CloudMonitoringReadOnly"}'
```

To register an account, first create an organization and copy its returned `id`, then send:

```sh
curl -X POST http://127.0.0.1:8080/api/v1/organizations/<organization-id>/accounts \
  -H 'Content-Type: application/json' \
  -d '{"provider":"AWS","providerAccountId":"123456789012","name":"Production","roleArn":"arn:aws:iam::123456789012:role/CloudMonitoringReadOnly"}'
```

Use your own account ID and role ARN in real requests. The API rejects non-AWS providers until
their verification flow is implemented.

### AWS sign-in

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/v1/aws/login/start` | Start local AWS CLI sign-in. The request body may be `{}`. |
| `GET` | `/api/v1/aws/login/status` | Read sign-in status and the verified caller identity. |

The sign-in endpoint is available only when the app binds to a loopback address. It starts
`aws login` on the same computer that runs the app.

### Activity and alerts

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/activity/events?limit=100&view=admin&includeAppEvents=false` | Get recent activity; `view` is `all`, `sign-ins`, or `admin`, and `limit` is 1–500. Defaults include app events. `historyPending` indicates older history is loading. |
| `GET` | `/api/v1/activity/logins?limit=100` | Legacy alias for the Activity endpoint. |
| `GET` | `/api/v1/alerts` | Get active alerts and monitoring warnings. |
| `GET` | `/api/v1/alerts?includeClosed=true` | Include acknowledged, dismissed, and resolved alerts. |
| `GET` | `/api/v1/alerts/rules` | Get alert rules for registered AWS accounts. |
| `PUT` | `/api/v1/alerts/rules/{accountId}` | Replace the selected account’s alert rule settings. |
| `POST` | `/api/v1/alerts/{alertId}/acknowledge` | Acknowledge an alert. |
| `POST` | `/api/v1/alerts/{alertId}/dismiss` | Dismiss an alert. |

Example rule update (the budget is optional; use `null` to remove it):

```json
{
  "networkChangesEnabled": true,
  "resourceDeletionsEnabled": true,
  "identityChangesEnabled": true,
  "cpuEnabled": true,
  "cpuThresholdPercent": 90,
  "monthlyBudgetAmount": 500
}
```

The budget amount is interpreted in the AWS account’s Cost Explorer currency.

### Billing and resources

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/v1/accounts/{accountId}/billing/reports` | Generate or reuse today’s UTC daily billing snapshot. |
| `GET` | `/api/v1/accounts/{accountId}/billing/reports?limit=30` | Read saved reports. `limit` must be 1–365. |
| `GET` | `/api/v1/accounts/{accountId}/billing/cost-breakdown?start=YYYY-MM-DD&end=YYYY-MM-DD` | Get service/usage-type costs for an inclusive date range. |
| `GET` | `/api/v1/accounts/{accountId}/billing/cost-breakdown?start=YYYY-MM-DD&end=YYYY-MM-DD&refresh=true` | Bypass the one-hour cost breakdown cache. |
| `GET` | `/api/v1/accounts/{accountId}/billing/free-tier-usage` | Get reported Free Tier usage. |
| `GET` | `/api/v1/accounts/{accountId}/billing/free-tier-usage?refresh=true` | Bypass the one-hour Free Tier cache. |
| `POST` | `/api/v1/accounts/{accountId}/costs/refresh` | Fetch and store current-month daily `UnblendedCost` data. |
| `GET` | `/api/v1/accounts/{accountId}/costs/daily?start=YYYY-MM-DD&end=YYYY-MM-DD` | Read stored daily costs; `end` is inclusive. |
| `GET` | `/api/v1/accounts/{accountId}/resources?query=*&refresh=false` | Search Resource Explorer; set `refresh=true` to bypass the 15-minute cache. |

### Health

`GET /actuator/health` returns the Spring Boot health response. It checks application health; it
does not guarantee that AWS credentials, target roles, or each AWS service permission are valid.

## Configuration

Defaults are in [`application.properties`](src/main/resources/application.properties). Override
properties at startup with Spring Boot’s standard environment-variable or command-line options.

| Property | Default | What it controls |
| --- | --- | --- |
| `server.address` / `SERVER_ADDRESS` | `127.0.0.1` | Bind address. Keep loopback-only because the app has no user authentication. |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/cloudmonitoring`, `cloudmonitoring`, `cloudmonitoring` | PostgreSQL connection. |
| `cloud-monitoring.aws.region` | `us-east-1` | Default AWS Region for STS, CloudTrail fallback, and Region discovery. Cost Explorer and Free Tier use `us-east-1`. |
| `cloud-monitoring.aws.login-profile` | `cloud-monitoring-java-login` | AWS CLI profile passed to `aws login`. |
| `cloud-monitoring.aws.credentials-profile` | `cloud-monitoring-java-login-sdk` | AWS SDK profile used for AWS credentials. |
| `cloud-monitoring.aws.default-role-name` | `CloudMonitoringReadOnly` | Target IAM role name used when no role ARN is entered. |
| `cloud-monitoring.aws.resource-explorer.region` | Defaults to `cloud-monitoring.aws.region` | Region containing the Resource Explorer view used for searches. |
| `cloud-monitoring.login-activity.poll-interval-ms` | `30000` | Backend CloudTrail polling interval in milliseconds. |
| `cloud-monitoring.login-activity.initial-delay-ms` | `1000` | Initial delay before the first activity poll. |
| `cloud-monitoring.alerts.cpu-poll-interval-ms` | `300000` | EC2 CPU alert polling interval in milliseconds. |
| `cloud-monitoring.alerts.cpu-initial-delay-ms` | `60000` | Initial delay before CPU monitoring starts. |
| `cloud-monitoring.alerts.cpu-polling-enabled` | `true` | Enable or disable CPU polling. |

## Troubleshooting

### The app does not start or reports missing Spring classes

Run it with `mvn spring-boot:run`, or build and run the packaged application:

```sh
mvn clean package
java -jar target/cloud-monitoring-0.1.0-SNAPSHOT.jar
```

Do not run `java -cp target/classes ...`; that command does not include Maven dependencies.
Confirm Maven is using JDK 8 with `mvn -version`.

### AWS sign-in button fails or the profile cannot be resolved

1. Confirm `aws --version` is AWS CLI 2.32.0 or newer.
2. Confirm the app is running on the same computer as the AWS CLI and is bound to
   `127.0.0.1`.
3. Click **Sign in to AWS and verify** on the Accounts page and complete the browser flow.
4. Check the `credential_process` configuration for
   `cloud-monitoring-java-login-sdk` and confirm it points to
   `cloud-monitoring-java-login`.
5. If AWS denies the sign-in operation, ask the administrator of the source identity to grant
   the AWS-managed `SignInLocalDevelopmentAccess` policy.
6. Check that the signed-in source identity can be verified by STS. The app uses the explicit
   `cloud-monitoring-java-login-sdk` profile, not whichever unrelated profile happens to be the
   shell default.

### “Could not assume the target AWS role”

Check all of these:

- The role exists in the target account, and the account ID in its ARN matches the account you
  entered.
- The target role’s trust relationship allows the source identity to assume it.
- The source identity has `sts:AssumeRole` permission for that exact target role.
- The role session is not blocked by an organization SCP, permissions boundary, or other
  explicit deny.
- The role has the read permissions needed for the feature you are opening.

The source permission alone is not enough; the target role must also trust the source.

### Activity is empty or has a coverage warning

- Confirm the account is registered and the target role is usable.
- Confirm `cloudtrail:LookupEvents` permission.
- For all enabled Regions, grant `ec2:DescribeRegions`. Without it, the app only checks the
  configured default Region and reports partial coverage.
- CloudTrail Event History covers management events for up to 90 days. It does not include every
  possible authentication source or all data events.
- New activity may take a short time to appear because the backend polls periodically.

### Billing data is missing or looks out of date

- Confirm the role has `ce:GetCostAndUsage`; reports also require `ce:GetCostForecast`.
- Cost Explorer data can be delayed by 24 hours or more; current month values may be estimated.
- AWS may not have enough historical data to calculate a forecast yet. In that case the report
  still includes available actuals and marks the forecast unavailable.
- The first report for an account on a UTC date is reused for the rest of that date. It does not
  automatically refresh when you click Generate again.
- Service-cost and Free Tier data are cached for one hour unless you choose the bypass option.
- Check the monitoring page’s error message and verify the relevant service is available for the
  target account.

### Resource Explorer returns no results or access denied

- Grant `resource-explorer-2:Search` to the role.
- Enable Resource Explorer in the target account and configure a default view in the selected
  search Region.
- For cross-Region results, configure an aggregator index and enable indexing in the Regions
  you want to include.
- Confirm the query is valid Resource Explorer query syntax. The default is `*`.

### CPU alerts are missing

- Confirm CPU alerts are enabled for that account and the threshold is configured as intended.
- The monitor checks running EC2 instances only and requires `ec2:DescribeInstances`,
  `ec2:DescribeRegions`, and `cloudwatch:GetMetricData`.
- It needs two recent five-minute metric points at or above the threshold. A single spike,
  recently launched instance, missing metric, or disabled monitoring permission will not raise
  the alert.
- Look for warnings at the top of the Alerts page.

### My AWS account is not listed

Create a local organization first, sign in/verify the AWS account, then register it. The local
organization is only an app grouping. Use the `id` returned by `GET /api/v1/accounts` when
calling endpoints that take `{accountId}`.

## Build and tests

Run the unit and application tests:

```sh
mvn test
```

Build the executable Spring Boot JAR:

```sh
mvn clean package
```

No AWS account is required to run the test suite. Live AWS features require valid credentials,
permissions, and service setup.

## Architecture

```mermaid
flowchart LR
    Browser[Local browser UI] -->|HTTP / JSON| App[Spring Boot application]
    App -->|Organizations and account metadata| H2[(PostgreSQL)]
    App -->|AWS SDK using local profile| Source[AWS source identity]
    Source -->|Same-account read calls| AWS[AWS APIs]
    Source -->|STS AssumeRole| Target[Target-account read-only role]
    Target --> AWS
    AWS -->|CloudTrail, Cost Explorer, Resource Explorer, EC2, CloudWatch| App
```

The browser pages are static HTML, CSS, and JavaScript served by Spring Boot. REST controllers
validate requests and delegate to service classes. AWS access is isolated behind the account-role
service, while billing, activity, inventory, and alert services implement their respective
features. JPA repositories store account and billing records in PostgreSQL; the schema is
created and versioned by Flyway migrations in `src/main/resources/db/migration`. Tests use an
in-memory H2 database in PostgreSQL mode.

### Main source folders

| Path | Responsibility |
| --- | --- |
| `src/main/java/com/cloudmonitoring/account/` | AWS sign-in, account registration, identity verification, and role assumption. |
| `src/main/java/com/cloudmonitoring/organization/` | Local organization labels. |
| `src/main/java/com/cloudmonitoring/activity/` | CloudTrail polling, event parsing, and activity API. |
| `src/main/java/com/cloudmonitoring/billing/` | Cost Explorer queries, daily costs, reports, and Free Tier usage. |
| `src/main/java/com/cloudmonitoring/alerts/` | Alert rules, event-based alerts, CPU monitoring, and alert API. |
| `src/main/java/com/cloudmonitoring/inventory/` | Resource Explorer search and inventory API. |
| `src/main/java/com/cloudmonitoring/architecture/` | Per-account AWS endpoint recording and network snapshot API. |
| `src/main/resources/static/` | Browser pages and front-end JavaScript/CSS. |
| `src/test/java/` | Unit and application tests. |

## Project status

This project is being built incrementally. The current version provides a local AWS account
registry, AWS CLI sign-in, read-only AWS monitoring pages, and a set of REST APIs. Durable
production storage, application authentication/authorization, external alert delivery, automatic
AWS Organizations discovery, and OCI integration are not implemented yet.
