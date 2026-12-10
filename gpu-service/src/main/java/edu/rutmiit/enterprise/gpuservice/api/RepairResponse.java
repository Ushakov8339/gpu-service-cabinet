package edu.rutmiit.enterprise.gpuservice.api;

import edu.rutmiit.enterprise.gpuservice.domain.RepairPriority;
import edu.rutmiit.enterprise.gpuservice.domain.RepairStatus;

import java.time.Instant;
import java.util.UUID;

public record RepairResponse(
        UUID id,
        String clientName,
        String gpuModel,
        String issueDescription,
        RepairStatus status,
        RepairPriority priority,
        Instant createdAt
) {
}
