package com.simulator.backend.repository;

import com.simulator.backend.entity.EdgeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface EdgeRepository extends JpaRepository<EdgeEntity, String> {
    List<EdgeEntity> findByProjectId(UUID projectId);
    void deleteByProjectId(UUID projectId);
}
