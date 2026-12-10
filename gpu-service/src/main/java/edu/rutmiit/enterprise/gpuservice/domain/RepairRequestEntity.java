package edu.rutmiit.enterprise.gpuservice.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "repair_requests")
public class RepairRequestEntity {
    @Id
    private UUID id;

    @Column(name = "client_name", nullable = false, length = 200)
    private String clientName;

    @Column(name = "gpu_model", nullable = false, length = 100)
    private String gpuModel;

    @Column(name = "issue_description", nullable = false, length = 500)
    private String issueDescription;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private RepairStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RepairPriority priority;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    private long version;

    protected RepairRequestEntity() {
    }

    public RepairRequestEntity(
            UUID id,
            String clientName,
            String gpuModel,
            String issueDescription,
            RepairPriority priority,
            Instant createdAt
    ) {
        this.id = id;
        this.clientName = clientName;
        this.gpuModel = gpuModel;
        this.issueDescription = issueDescription;
        this.status = RepairStatus.NEW;
        this.priority = priority;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getClientName() {
        return clientName;
    }

    public String getGpuModel() {
        return gpuModel;
    }

    public String getIssueDescription() {
        return issueDescription;
    }

    public RepairStatus getStatus() {
        return status;
    }

    public RepairPriority getPriority() {
        return priority;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public long getVersion() {
        return version;
    }

    public void setIssueDescription(String issueDescription) {
        this.issueDescription = issueDescription;
    }

    public void setStatus(RepairStatus status) {
        this.status = status;
    }

    public void setPriority(RepairPriority priority) {
        this.priority = priority;
    }
}
