package com.cloudmonitoring.architecture;

import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/architecture")
public class ArchitectureNetworkController {

    private final AwsNetworkFlowRecorder recorder;
    private final CloudAccountService cloudAccountService;
    private final AwsTopologyService topology;
    private final String bindAddress;
    private final int listenPort;

    public ArchitectureNetworkController(
            AwsNetworkFlowRecorder recorder,
            CloudAccountService cloudAccountService,
            AwsTopologyService topology,
            @Value("${server.address:127.0.0.1}") String bindAddress,
            @Value("${server.port:8080}") int listenPort) {
        this.recorder = recorder;
        this.cloudAccountService = cloudAccountService;
        this.topology = topology;
        this.bindAddress = bindAddress;
        this.listenPort = listenPort;
    }

    @GetMapping("/topology")
    public java.util.Map<String, Object> getTopology(@RequestParam String accountId,
                                                     @RequestParam(required = false) String region,
                                                     @RequestParam(defaultValue = "false") boolean refresh) {
        return topology.snapshot(accountId, region, refresh);
    }

    @GetMapping("/network")
    public AwsNetworkFlowRecorder.NetworkSnapshot getNetworkSnapshot(
            @RequestParam String accountId,
            @RequestParam(defaultValue = "false") boolean refreshDns) {
        CloudAccount account = cloudAccountService.findById(accountId);
        return recorder.snapshot(account.getId(), account.getName(), account.getProvider().name(),
                bindAddress, listenPort, refreshDns);
    }
}
