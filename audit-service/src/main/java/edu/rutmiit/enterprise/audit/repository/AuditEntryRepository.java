package edu.rutmiit.enterprise.audit.repository;

import edu.rutmiit.enterprise.audit.domain.AuditEntryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface AuditEntryRepository extends JpaRepository<AuditEntryEntity, UUID> {
}
