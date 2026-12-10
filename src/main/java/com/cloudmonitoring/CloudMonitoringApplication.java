package com.cloudmonitoring;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class CloudMonitoringApplication {

    public static void main(String[] args) {
        SpringApplication.run(CloudMonitoringApplication.class, args);
    }
}
