package edu.rutmiit.enterprise.gpuservice.api;

import edu.rutmiit.enterprise.gpuservice.service.RepairRequestService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RepairController {
    private final RepairRequestService service;

    public RepairController(RepairRequestService service) {
        this.service = service;
    }

    @GetMapping("/requests")
    @PreAuthorize("hasAnyRole('READER','EDITOR')")
    List<RepairResponse> requests() {
        return service.findAll();
    }

    @GetMapping("/requests/{id}")
    @PreAuthorize("hasAnyRole('READER','EDITOR')")
    RepairResponse request(@PathVariable UUID id) {
        return service.findById(id);
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('EDITOR')")
    RepairResponse create(@Valid @RequestBody CreateRepairRequest request) {
        return service.create(request);
    }

    @PatchMapping("/requests/{id}")
    @PreAuthorize("hasRole('EDITOR')")
    RepairResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateRepairRequest request) {
        return service.update(id, request);
    }
}
