package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.ApiException;
import edu.rutmiit.enterprise.gpuservice.api.CreateRepairRequest;
import edu.rutmiit.enterprise.gpuservice.api.RepairResponse;
import edu.rutmiit.enterprise.gpuservice.api.UpdateRepairRequest;
import edu.rutmiit.enterprise.gpuservice.domain.RepairPriority;
import edu.rutmiit.enterprise.gpuservice.domain.RepairRequestEntity;
import edu.rutmiit.enterprise.gpuservice.domain.RepairStatus;
import edu.rutmiit.enterprise.gpuservice.repository.RepairRequestRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class RepairRequestService {
    private final RepairRequestRepository repository;
    private final RepairRequestEvents events;

    public RepairRequestService(RepairRequestRepository repository, RepairRequestEvents events) {
        this.repository = repository;
        this.events = events;
    }

    @Transactional
    public RepairResponse create(CreateRepairRequest request) {
        RepairRequestEntity entity = repository.save(new RepairRequestEntity(
                UUID.randomUUID(),
                request.clientName().trim(),
                request.gpuModel().trim(),
                request.issueDescription().trim(),
                RepairPriority.valueOf(request.priority()),
                Instant.now()
        ));
        // Запись Outbox фиксируется в той же транзакции, что и заявка.
        events.append(entity);
        return toResponse(entity);
    }

    @Transactional(readOnly = true)
    public List<RepairResponse> findAll() {
        return repository.findAll().stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public RepairResponse findById(UUID id) {
        RepairRequestEntity entity = repository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена"));
        return toResponse(entity);
    }

    @Transactional
    public RepairResponse update(UUID id, UpdateRepairRequest request) {
        RepairRequestEntity entity = repository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Заявка не найдена"));

        if (request.issueDescription() != null) {
            entity.setIssueDescription(request.issueDescription().trim());
        }
        if (request.status() != null) {
            entity.setStatus(RepairStatus.valueOf(request.status()));
        }
        if (request.priority() != null) {
            entity.setPriority(RepairPriority.valueOf(request.priority()));
        }
        return toResponse(repository.save(entity));
    }

    private RepairResponse toResponse(RepairRequestEntity entity) {
        return new RepairResponse(
                entity.getId(),
                entity.getClientName(),
                entity.getGpuModel(),
                entity.getIssueDescription(),
                entity.getStatus(),
                entity.getPriority(),
                entity.getCreatedAt()
        );
    }
}
