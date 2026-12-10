package edu.rutmiit.enterprise.gpuservice.api;

import java.util.List;
import java.util.UUID;

public record EstimateResponse(UUID repairId, List<Part> parts, int laborCost, int total) {
    public record Part(String name, int cost) {}
}
