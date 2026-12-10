package edu.rutmiit.enterprise.gpuservice.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateRepairRequest(
        @Size(max = 500) String issueDescription,
        @Pattern(regexp = "NEW|IN_PROGRESS|READY") String status,
        @Pattern(regexp = "LOW|NORMAL|HIGH") String priority
) {
}
