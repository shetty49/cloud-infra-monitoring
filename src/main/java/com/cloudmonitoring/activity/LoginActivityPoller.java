package com.cloudmonitoring.activity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "cloud-monitoring.login-activity.polling-enabled",
        havingValue = "true", matchIfMissing = true)
public class LoginActivityPoller {

    private final LoginActivityService loginActivityService;

    public LoginActivityPoller(LoginActivityService loginActivityService) {
        this.loginActivityService = loginActivityService;
    }

    @Scheduled(fixedDelayString = "${cloud-monitoring.login-activity.poll-interval-ms:30000}",
            initialDelayString = "${cloud-monitoring.login-activity.initial-delay-ms:1000}")
    public void refreshLoginActivity() {
        loginActivityService.refresh();
    }
}
