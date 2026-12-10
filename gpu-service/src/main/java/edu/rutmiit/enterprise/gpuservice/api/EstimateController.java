package edu.rutmiit.enterprise.gpuservice.api;

import edu.rutmiit.enterprise.gpuservice.service.EstimateClient;
import edu.rutmiit.enterprise.gpuservice.service.RepairRequestService;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@Profile("!session-auth")
@RequestMapping("/api/requests")
public class EstimateController {
    private final RepairRequestService requests;
    private final EstimateClient estimates;

    public EstimateController(RepairRequestService requests, EstimateClient estimates) {
        this.requests = requests;
        this.estimates = estimates;
    }

    @GetMapping("/{id}/estimate")
    @PreAuthorize("hasAnyRole('READER','EDITOR')")
    EstimateResponse estimate(@PathVariable UUID id) {
        requests.findById(id);
        return estimates.estimate(id);
    }
}
