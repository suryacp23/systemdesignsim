package com.simulator.backend.repository;

import com.simulator.backend.entity.NodeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface NodeRepository extends JpaRepository<NodeEntity, String> {
    List<NodeEntity> findByProjectId(UUID projectId);
    void deleteByProjectId(UUID projectId);
}
