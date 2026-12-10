package com.cloudmonitoring.inventory;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/resources")
public class ResourceInventoryController {

    private final ResourceInventoryService resourceInventoryService;

    public ResourceInventoryController(ResourceInventoryService resourceInventoryService) {
        this.resourceInventoryService = resourceInventoryService;
    }

    @GetMapping
    public ResourceInventoryService.ResourceInventoryResponse search(
            @PathVariable String accountId,
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "false") boolean refresh) {
        return resourceInventoryService.search(accountId, query, refresh);
    }
}
