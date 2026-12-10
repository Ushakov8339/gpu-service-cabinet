package edu.rutmiit.enterprise.gpuservice.api;

import edu.rutmiit.enterprise.gpuservice.service.IdempotentRepairService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.UUID;

@RestController
@RequestMapping("/api/requests")
public class IdempotentRepairController {
    private final IdempotentRepairService service;

    public IdempotentRepairController(IdempotentRepairService service) {
        this.service = service;
    }

    @PostMapping("/idempotent")
    @PreAuthorize("hasRole('EDITOR')")
    ResponseEntity<RepairResponse> create(Principal principal,
            @RequestHeader("Idempotency-Key") String rawKey,
            @Valid @RequestBody CreateRepairRequest request) {
        if (!rawKey.matches("(?i)^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Idempotency-Key должен быть полным UUID без кавычек");
        }
        var result = service.create(PrincipalIdentity.of(principal), UUID.fromString(rawKey), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Idempotency-Replayed", Boolean.toString(result.replayed()))
                .body(result.response());
    }
}
