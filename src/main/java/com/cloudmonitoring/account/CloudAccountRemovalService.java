package com.cloudmonitoring.account;

import com.cloudmonitoring.activity.LoginActivityService;
import com.cloudmonitoring.alerts.AlertService;
import com.cloudmonitoring.alerts.Ec2CpuAlertPoller;
import com.cloudmonitoring.architecture.AwsNetworkFlowRecorder;
import com.cloudmonitoring.architecture.AwsTopologyService;
import com.cloudmonitoring.billing.BillingDetailsService;
import com.cloudmonitoring.billing.BillingReportService;
import com.cloudmonitoring.inventory.ResourceInventoryService;
import org.springframework.stereotype.Service;

@Service
public class CloudAccountRemovalService {

    private final CloudAccountService accounts;
    private final LoginActivityService activity;
    private final Ec2CpuAlertPoller cpuPoller;
    private final BillingReportService reports;
    private final BillingDetailsService billing;
    private final ResourceInventoryService inventory;
    private final AlertService alerts;
    private final AwsNetworkFlowRecorder network;
    private final AwsTopologyService topology;

    public CloudAccountRemovalService(CloudAccountService accounts, LoginActivityService activity,
                                      Ec2CpuAlertPoller cpuPoller, BillingReportService reports,
                                      BillingDetailsService billing, ResourceInventoryService inventory,
                                      AlertService alerts, AwsNetworkFlowRecorder network, AwsTopologyService topology) {
        this.accounts = accounts;
        this.activity = activity;
        this.cpuPoller = cpuPoller;
        this.reports = reports;
        this.billing = billing;
        this.inventory = inventory;
        this.alerts = alerts;
        this.network = network;
        this.topology = topology;
    }

    public void remove(String accountId) {
        // Wait for in-flight account work before deleting and clearing its in-memory state.
        synchronized (activity) {
            synchronized (cpuPoller) {
                synchronized (reports) {
                    synchronized (billing) {
                        synchronized (inventory) {
                            synchronized (topology) {
                                synchronized (alerts) {
                                    CloudAccount account = accounts.delete(accountId);
                                    activity.removeAccount(accountId, account.getProviderAccountId(), account.getName());
                                    cpuPoller.removeAccount(accountId);
                                    billing.removeAccount(accountId);
                                    inventory.removeAccount(accountId);
                                    alerts.removeAccount(accountId, account.getProviderAccountId(), account.getName());
                                    network.removeAccount(accountId);
                                    topology.removeAccount(accountId);
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
