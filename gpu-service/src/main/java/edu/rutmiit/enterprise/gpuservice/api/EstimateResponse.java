package edu.rutmiit.enterprise.gpuservice.api;

import java.util.List;
import java.util.UUID;

public record EstimateResponse(UUID repairId, List<Part> parts, int laborCost, int total,
        boolean degraded, String reason) {
    public record Part(String name, int cost) {}

    public EstimateResponse(UUID repairId, List<Part> parts, int laborCost, int total) {
        this(repairId, parts, laborCost, total, false, null);
    }

    public static EstimateResponse degraded(UUID repairId, String reason) {
        return new EstimateResponse(repairId, List.of(), 0, 0, true, reason);
    }
}
