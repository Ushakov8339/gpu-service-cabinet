package edu.rutmiit.enterprise.gpuservice.service;

import java.util.List;
import java.util.UUID;

/**
 * Ответ внутреннего сервиса смет. Контракт downstream не содержит признаков деградации:
 * degraded/reason добавляет сам кабинет, когда зависимость недоступна.
 */
public record BillingEstimate(UUID repairId, List<Part> parts, int laborCost, int total) {
    public record Part(String name, int cost) {
    }

    public BillingEstimate {
        parts = parts == null ? List.of() : List.copyOf(parts);
    }
}
