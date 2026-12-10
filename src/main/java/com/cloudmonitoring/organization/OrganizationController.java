package com.cloudmonitoring.organization;

import java.net.URI;
import java.util.List;
import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations")
public class OrganizationController {

    private final OrganizationService organizationService;

    public OrganizationController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    @PostMapping
    public ResponseEntity<OrganizationResponse> create(@Valid @RequestBody CreateOrganizationRequest request) {
        Organization organization = organizationService.create(request.getName());
        OrganizationResponse response = OrganizationResponse.from(organization);
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organization.getId()))
                .body(response);
    }

    @GetMapping
    public List<OrganizationResponse> findAll() {
        return OrganizationResponse.from(organizationService.findAll());
    }

    public static class CreateOrganizationRequest {

        @NotBlank
        @Size(max = 120)
        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    public static class OrganizationResponse {

        private final String id;
        private final String name;

        private OrganizationResponse(String id, String name) {
            this.id = id;
            this.name = name;
        }

        public static OrganizationResponse from(Organization organization) {
            return new OrganizationResponse(organization.getId(), organization.getName());
        }

        public static List<OrganizationResponse> from(List<Organization> organizations) {
            return organizations.stream().map(OrganizationResponse::from)
                    .collect(java.util.stream.Collectors.toList());
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }
    }
}
