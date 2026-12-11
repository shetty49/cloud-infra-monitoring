package com.cloudmonitoring.account;

import java.util.Collections;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/aws/login")
public class AwsCliLoginController {

    private final AwsCliLoginService awsCliLoginService;

    public AwsCliLoginController(AwsCliLoginService awsCliLoginService) {
        this.awsCliLoginService = awsCliLoginService;
    }

    @PostMapping(value = "/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AwsCliLoginService.LoginStatus start(@RequestBody Map<String, Object> request) {
        return awsCliLoginService.startLogin();
    }

    @GetMapping("/available")
    public Map<String, Boolean> available() {
        return Collections.singletonMap("available", awsCliLoginService.isAvailable());
    }

    @GetMapping("/status")
    public AwsCliLoginService.LoginStatus status() {
        return awsCliLoginService.getStatus();
    }
}
