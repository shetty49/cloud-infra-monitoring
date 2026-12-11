# Deploying Cloud Monitor on AWS — step by step

This guide explains each step, why it exists, and the alternatives. Do the steps in order. Use
**one Region for everything**. Your organization's Region-restriction SCP blocks other Regions,
so use `ap-southeast-2` (Sydney), the Region that worked during testing.

## 0. Decisions made for you (and the alternatives)

| Decision | Chosen | Why | Alternatives |
| --- | --- | --- | --- |
| Where the app runs | One EC2 instance running Docker | Simplest to understand and debug; matches "put the image on EC2" | ECS Fargate (no servers, more setup), App Runner (simplest managed, less network control), EKS (overkill) |
| Database | RDS PostgreSQL in private subnets | Backups, patching, not reachable from the internet | Postgres container on the same EC2 (cheapest, no private subnet needed, you manage backups), Postgres on a second EC2 (more work than RDS, no benefit) |
| How AWS access works | EC2 **instance role** that assumes a read-only role in each monitored account | No access keys stored anywhere; temporary credentials only | Access keys in `deploy.env` (works, but long-lived secrets — avoid) |
| How you open the UI | SSM port forwarding to your laptop (no open port) | The app has **no login**, so it must not be reachable from the internet | Security group allowing only your IP (simple, breaks when your IP changes); ALB + HTTPS + login (section 10) |
| Which account hosts it | A low-risk member account such as `moon-shot` (092463576321), **not** the management account | The management account should stay free of workloads | A dedicated "tooling" account (best long term) |

## 1. Architecture

```
Your laptop ──(SSM tunnel, HTTPS to AWS)──► EC2 (public subnet, no inbound ports)
                                              │  Docker: cloud-monitoring :8080
                                              │
                              ┌───────────────┼──────────────────────────┐
                              ▼               ▼                          ▼
                   RDS PostgreSQL        Internet gateway          STS AssumeRole
                   (private subnets)     (Docker Hub, AWS APIs)    ► role in each monitored account
```

## 2. Network layer (VPC)

**What and why:** a VPC is your private network. Subnets split it: *public* subnets have a route
to an internet gateway (things there can reach the internet); *private* subnets don't. The app
needs outbound internet (pull from Docker Hub, call AWS APIs). The database never should.

Console → VPC → **Create VPC** → "VPC and more":
- Name: `cloud-monitor`
- IPv4 CIDR: `10.0.0.0/16`
- Availability Zones: **2**
- Public subnets: **2**, private subnets: **2**
- NAT gateways: **None** (a NAT costs about $32/month and nothing here needs it)
- VPC endpoints: **None**
- DNS hostnames and DNS resolution: both **enabled**

Result: 2 public subnets, 2 private subnets, an internet gateway, a public route table
(`0.0.0.0/0 → igw`) and a private route table (no internet route).

*Why two AZs?* RDS requires a subnet group spanning at least two AZs, even for a single instance.
*Alternative:* put the app in a private subnet behind an ALB plus a NAT gateway — the standard
production layout, but it costs more and has more moving parts.

## 3. Security groups (firewalls)

**What and why:** a security group allows traffic by rule; everything else is denied. Reference
groups instead of IPs so the rules keep working when addresses change.

Create two in the VPC:

1. `sg-app` — **no inbound rules at all** (SSM needs none). Outbound: allow all (default).
2. `sg-db` — inbound: **PostgreSQL TCP 5432, source = `sg-app`**.

*Alternative if you skip SSM:* give `sg-app` inbound TCP 22 (SSH) and 8080 from **My IP** only.

## 4. IAM (who can do what)

### 4a. The instance role (the app's identity)
IAM → Roles → Create role → trusted entity **AWS service → EC2**.
- Attach managed policy `AmazonSSMManagedInstanceCore` (lets you connect without SSH).
- Name it `CloudMonitorAppRole`, then add this inline policy (`AssumeMonitoringRoles`):

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Action": "sts:AssumeRole",
    "Resource": "arn:aws:iam::*:role/CloudMonitoringReadOnly"
  }]
}
```

The `*` lets it assume that role name in any account that trusts it. Tighten to specific account
IDs if you prefer.

### 4b. The read-only role in every monitored account
You already have `CloudMonitoringReadOnly` with the read-only permissions policy
(`ReadOnlyMonitoring`, plus the extra EC2/ELB/RDS describe actions from the README). The only
change: its **trust policy** must allow the EC2 role to assume it. Edit the role → Trust
relationships → add a statement (keep your existing one for local use):

```json
{
  "Effect": "Allow",
  "Principal": { "AWS": "arn:aws:iam::<APP_ACCOUNT_ID>:role/CloudMonitorAppRole" },
  "Action": "sts:AssumeRole"
}
```

Do this in **every** account you want to monitor, including the account hosting the app. Create
the role first in accounts that don't have it. For many accounts in an Organization, deploy it
with a CloudFormation StackSet.

*Why two hops?* The server holds no standing access to your accounts. Compromising it gives
read-only access, and you can revoke it centrally by editing a trust policy.

## 5. Database (RDS PostgreSQL)

RDS → **Subnet groups** → Create: name `cloud-monitor-db`, the VPC, both AZs, the two **private**
subnets.

RDS → **Create database** → Standard create:
- Engine **PostgreSQL 15**, template **Dev/Test**, **Single-AZ**
- Identifier `cloud-monitor-db`, master username `cloudmonitoring`, a password you choose
  (save it in a password manager)
- Instance `db.t4g.micro`, storage 20 GiB gp3, storage autoscaling off
- VPC `cloud-monitor`, subnet group `cloud-monitor-db`, **Public access: No**, security group `sg-db`
- Additional configuration: initial database name **`cloudmonitoring`**, backup retention 7 days

When it's available, copy the **endpoint**. The JDBC URL is:

```
jdbc:postgresql://<endpoint>:5432/cloudmonitoring?sslmode=require
```

`sslmode=require` is needed because RDS PostgreSQL 15 forces TLS by default. The app creates its
tables itself on first start (Flyway), so you do not create tables by hand.

*Cheapest alternative:* skip RDS and use `docker-compose.prod.yml`, which runs Postgres in a
container on the same EC2. Then sections 2–3 still apply, but the private subnets stay unused.

## 6. The EC2 instance

EC2 → **Launch instance**:
- Name `cloud-monitor-app`, AMI **Amazon Linux 2023**, type **t3.small** (2 GiB RAM; the Java
  app needs about 512 MB, a t3.micro is tight)
- Key pair: **proceed without** (you'll use SSM)
- Network: VPC `cloud-monitor`, a **public** subnet, **auto-assign public IP: enable**,
  security group `sg-app`
- Storage 20 GiB gp3
- Advanced details → IAM instance profile: `CloudMonitorAppRole`
- Advanced details → **Metadata version: V2 only**, **Metadata response hop limit: 2**

**The hop limit matters:** the app runs inside a Docker container, which is one network hop away
from the instance metadata service. With the default limit of 1 the container can't get the
instance role's credentials and every AWS call fails.

## 7. Install Docker and run the app

Connect: EC2 console → select the instance → **Connect** → **Session Manager** (needs a minute
after launch to register). Then:

```bash
sudo dnf install -y docker
sudo systemctl enable --now docker
sudo usermod -aG docker ssm-user
sudo mkdir -p /usr/local/lib/docker/cli-plugins
sudo curl -SL https://github.com/docker/compose/releases/latest/download/docker-compose-linux-x86_64 \
  -o /usr/local/lib/docker/cli-plugins/docker-compose
sudo chmod +x /usr/local/lib/docker/cli-plugins/docker-compose
sudo mkdir -p /opt/cloud-monitoring && sudo chown ssm-user /opt/cloud-monitoring
```

Reconnect the session, then create the two files in `/opt/cloud-monitoring` (paste with
`nano` or `cat > file`). Copy the content of `deploy/docker-compose.rds.yml` from this repo to
`docker-compose.rds.yml`, and create `deploy.env`:

```
DOCKERHUB_USERNAME=<your-username>
IMAGE_NAME=cloud-monitoring
DB_URL=jdbc:postgresql://<rds-endpoint>:5432/cloudmonitoring?sslmode=require
DB_USERNAME=cloudmonitoring
DB_PASSWORD=<rds-password>
AWS_REGION=ap-southeast-2
```

Start it (the image must be public on Docker Hub, otherwise run `docker login` first):

```bash
cd /opt/cloud-monitoring
docker compose --env-file deploy.env -f docker-compose.rds.yml up -d
docker compose --env-file deploy.env -f docker-compose.rds.yml logs -f   # Ctrl+C to leave
curl localhost:8080/actuator/health                                       # {"status":"UP"}
```

## 8. Open the UI from your laptop (no public port)

Install the AWS CLI and the Session Manager plugin on your laptop, sign in, then:

```bash
aws ssm start-session --target <instance-id> --region ap-southeast-2 \
  --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["8080"],"localPortNumber":["8080"]}'
```

Leave it running and open http://localhost:8080. The traffic goes through AWS's encrypted SSM
channel, and nothing is exposed to the internet.

## 9. Registering accounts when it runs on AWS

The app behaves the same, with one difference: the browser sign-in button is hidden because
there is no AWS CLI or browser on the server. Everything else is identical:

1. Accounts page → create an organization (stored in RDS, so it survives restarts).
2. Enter the 12-digit account ID and, if the role name isn't `CloudMonitoringReadOnly`, its ARN.
3. **Verify AWS access** → the app uses the instance role to assume the role in that account
   and checks the account ID matches. Then **Add account**.
4. Repeat for each account. Each needs the role from 4b with the trust statement.

If verify fails: "could not assume" means the target trust policy or the instance role's
`sts:AssumeRole` permission is wrong; "could not load credentials" usually means the metadata
hop limit (section 6) or the instance profile is missing.

Billing, activity, alerts, resources and the Architecture diagram then use the same assumed
roles. Pick `ap-southeast-2` (an allowed Region) on the Architecture page. As a test, point the
Architecture page at the app's own VPC and you should see this deployment drawn.

## 10. DNS, HTTPS and login (when you want a real URL)

**Does the app work with DNS?** Yes. It doesn't care what name it's reached by. DNS only maps a
name to an address.

The app has **no authentication**. Do not put it on a public URL until you add login. A safe
layout:

1. **ACM**: request a certificate for `monitor.example.com` (DNS validation).
2. **ALB** in the two public subnets, HTTPS listener (443) with that certificate, target group
   pointing at the instance on port 8080. `sg-alb` allows 443 from the internet; change `sg-app`
   to allow 8080 **only from `sg-alb`**.
3. **Login**: on the ALB listener add the action *Authenticate with Cognito* (or any OIDC
   provider) before forwarding. Users must sign in before reaching the app.
4. **Route 53**: a public hosted zone for your domain, with an **alias A record**
   `monitor.example.com → the ALB`.

Skipping the login and exposing the ALB would let anyone view your account IDs, costs and
network layout. If you don't own a domain, keep using the SSM tunnel in section 8.

*Alternative with no ALB:* an Elastic IP on the instance plus Caddy/nginx for HTTPS. Cheaper, but
you manage certificates and still need login.

## 11. Updating and operating

```bash
cd /opt/cloud-monitoring
docker compose --env-file deploy.env -f docker-compose.rds.yml pull
docker compose --env-file deploy.env -f docker-compose.rds.yml up -d
```

Logs: `docker logs cloud-monitoring`. Database backups are automatic in RDS (7 days). Delete
anything you no longer need to stop charges (RDS and EC2 bill while idle).

## 12. Rough monthly cost (Sydney, on-demand)

EC2 t3.small about $19, RDS db.t4g.micro about $15 plus storage about $3, ALB about $20 (only
with section 10), NAT gateway about $40 (not used). Your organization has budget-limit SCPs, so
check them before launching.

## 13. Troubleshooting

| Symptom | Cause |
| --- | --- |
| Container exits at start, log says connection refused or timed out | `sg-db` doesn't allow 5432 from `sg-app`, or wrong endpoint |
| Log says "SSL required" or `no pg_hba.conf entry` | Missing `?sslmode=require` in `DB_URL` |
| "Could not load AWS credentials" | Metadata hop limit still 1, or no instance profile attached |
| Verify says could not assume the role | Missing trust statement in the target account, or the instance role lacks `sts:AssumeRole` |
| Architecture shows `explicit deny in a service control policy` | Selected Region is blocked by your org SCP; use `ap-southeast-2` |
| Can't connect with Session Manager | Missing `AmazonSSMManagedInstanceCore`, or no outbound internet from the subnet |
