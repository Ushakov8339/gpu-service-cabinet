package edu.rutmiit.enterprise.billing.api;

import edu.rutmiit.enterprise.billing.service.BillingEstimateService;
import edu.rutmiit.enterprise.billing.service.DiagnosticMode;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/internal")
public class BillingEstimateController {
    private final BillingEstimateService estimates;
    private final DiagnosticMode diagnostics;

    public BillingEstimateController(BillingEstimateService estimates, DiagnosticMode diagnostics) {
        this.estimates = estimates;
        this.diagnostics = diagnostics;
    }

    @GetMapping("/repairs/{repairId}/estimate")
    @PreAuthorize("hasRole('SERVICE')")
    public EstimateResponse estimate(@PathVariable UUID repairId) {
        return estimates.estimate(repairId);
    }

    @GetMapping("/tariffs")
    @PreAuthorize("hasRole('OPERATOR')")
    public Map<String, Object> tariffs() {
        return Map.of(
                "service", "billing-service",
                "status", "ok",
                "tariffs", Map.of(
                        "diagnostics", 500,
                        "thermal-paste-replacement", 1500,
                        "vram-replacement", 4500));
    }

    @GetMapping("/admin/info")
    @PreAuthorize("hasRole('OPERATOR')")
    public Map<String, String> info() {
        return Map.of("service", "billing-service", "status", "ok");
    }

    @PutMapping("/admin/failure-mode")
    @PreAuthorize("hasRole('OPERATOR')")
    public DiagnosticMode.Setting changeMode(@RequestParam DiagnosticMode.Mode mode,
                                             @RequestParam(defaultValue = "90") int seconds) {
        return diagnostics.change(mode, seconds);
    }

    @GetMapping("/admin/failure-mode")
    @PreAuthorize("hasRole('OPERATOR')")
    public DiagnosticMode.Setting currentMode() {
        return diagnostics.current();
    }

    public record RepairPart(String name, int cost) {}

    public record EstimateResponse(UUID repairId, List<RepairPart> parts, int laborCost, int total) {}
}
