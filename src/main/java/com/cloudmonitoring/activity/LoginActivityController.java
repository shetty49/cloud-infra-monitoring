package com.cloudmonitoring.activity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping({"/api/v1/activity/events", "/api/v1/activity/logins"})
public class LoginActivityController {

    private final LoginActivityService loginActivityService;

    public LoginActivityController(LoginActivityService loginActivityService) {
        this.loginActivityService = loginActivityService;
    }

    @GetMapping
    public LoginActivityService.LoginActivitySnapshot latest(
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "all") String view,
            @RequestParam(defaultValue = "true") boolean includeAppEvents) {
        if (!"all".equals(view) && !"sign-ins".equals(view) && !"admin".equals(view)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid activity view");
        }
        return loginActivityService.latest(limit, view, includeAppEvents);
    }
}
