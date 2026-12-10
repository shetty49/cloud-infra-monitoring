package com.cloudmonitoring.activity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/activity/events", "/api/v1/activity/logins"})
public class LoginActivityController {

    private final LoginActivityService loginActivityService;

    public LoginActivityController(LoginActivityService loginActivityService) {
        this.loginActivityService = loginActivityService;
    }

    @GetMapping
    public LoginActivityService.LoginActivitySnapshot latest(
            @RequestParam(defaultValue = "100") int limit) {
        return loginActivityService.latest(limit);
    }
}
