package edu.rutmiit.enterprise.gpuservice.api;

import edu.rutmiit.enterprise.gpuservice.domain.RepairPriority;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateRepairRequest(
        @NotBlank @Size(max = 200) String clientName,
        @NotBlank @Size(max = 100) String gpuModel,
        @NotBlank @Size(max = 500) String issueDescription,
        @NotNull @Pattern(regexp = "LOW|NORMAL|HIGH") String priority
) {
}
