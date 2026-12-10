package edu.rutmiit.enterprise.gpuservice.repository;

import edu.rutmiit.enterprise.gpuservice.domain.RepairRequestEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface RepairRequestRepository extends JpaRepository<RepairRequestEntity, UUID> {
}
