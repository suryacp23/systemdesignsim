package com.simulator.backend.service;

import com.simulator.backend.dto.ProjectRequest;
import com.simulator.backend.dto.ProjectResponse;
import com.simulator.backend.dto.CanvasDataDTO;
import com.simulator.backend.dto.NodeDTO;
import com.simulator.backend.dto.EdgeDTO;
import com.simulator.backend.dto.PositionDTO;
import com.simulator.backend.entity.Project;
import com.simulator.backend.entity.User;
import com.simulator.backend.entity.NodeEntity;
import com.simulator.backend.entity.EdgeEntity;
import com.simulator.backend.mapper.ProjectMapper;
import com.simulator.backend.repository.ProjectRepository;
import com.simulator.backend.repository.UserRepository;
import com.simulator.backend.repository.NodeRepository;
import com.simulator.backend.repository.EdgeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final ProjectMapper projectMapper;
    private final NodeRepository nodeRepository;
    private final EdgeRepository edgeRepository;

    private User getAuthenticatedUser() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found"));
    }

    public ProjectResponse createProject(ProjectRequest request) {
        User user = getAuthenticatedUser();
        Project project = projectMapper.toEntity(request);
        project.setOwner(user);
        Project savedProject = projectRepository.save(project);
        return projectMapper.toResponse(savedProject);
    }

    public List<ProjectResponse> getProjects() {
        User user = getAuthenticatedUser();
        return projectRepository.findByOwnerIdOrderByUpdatedAtDesc(user.getId())
                .stream()
                .map(projectMapper::toResponse)
                .collect(Collectors.toList());
    }

    public ProjectResponse getProject(UUID id) {
        Project project = getProjectIfOwner(id);
        return projectMapper.toResponse(project);
    }

    public ProjectResponse updateProject(UUID id, ProjectRequest request) {
        Project project = getProjectIfOwner(id);
        project.setTitle(request.getTitle());
        project.setDescription(request.getDescription());
        Project updatedProject = projectRepository.save(project);
        return projectMapper.toResponse(updatedProject);
    }

    public void deleteProject(UUID id) {
        Project project = getProjectIfOwner(id);
        projectRepository.delete(project);
    }

    private Project getProjectIfOwner(UUID id) {
        User user = getAuthenticatedUser();
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
        
        if (!project.getOwner().getId().equals(user.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to access this project");
        }
        
        return project;
    }

    @Transactional
    public void saveCanvas(UUID projectId, CanvasDataDTO data) {
        Project project = getProjectIfOwner(projectId);

        // Delete existing
        nodeRepository.deleteByProjectId(projectId);
        edgeRepository.deleteByProjectId(projectId);

        // Save new nodes
        if (data.getNodes() != null) {
            List<NodeEntity> nodeEntities = data.getNodes().stream().map(dto -> {
                NodeEntity entity = new NodeEntity();
                entity.setId(dto.getId());
                entity.setProject(project);
                entity.setType(dto.getType());
                entity.setX(dto.getPosition().getX());
                entity.setY(dto.getPosition().getY());
                entity.setWidth(dto.getWidth());
                entity.setHeight(dto.getHeight());
                entity.setData(dto.getData());
                return entity;
            }).collect(Collectors.toList());
            nodeRepository.saveAll(nodeEntities);
        }

        // Save new edges
        if (data.getEdges() != null) {
            List<EdgeEntity> edgeEntities = data.getEdges().stream().map(dto -> {
                EdgeEntity entity = new EdgeEntity();
                entity.setId(dto.getId());
                entity.setProject(project);
                entity.setSource(dto.getSource());
                entity.setTarget(dto.getTarget());
                entity.setLabel(dto.getLabel());
                entity.setSourceHandle(dto.getSourceHandle());
                entity.setTargetHandle(dto.getTargetHandle());
                entity.setType(dto.getType());
                return entity;
            }).collect(Collectors.toList());
            edgeRepository.saveAll(edgeEntities);
        }
    }

    public CanvasDataDTO getCanvas(UUID projectId) {
        Project project = getProjectIfOwner(projectId);

        List<NodeEntity> nodeEntities = nodeRepository.findByProjectId(projectId);
        List<EdgeEntity> edgeEntities = edgeRepository.findByProjectId(projectId);

        List<NodeDTO> nodes = nodeEntities.stream().map(entity -> {
            NodeDTO dto = new NodeDTO();
            dto.setId(entity.getId());
            dto.setType(entity.getType());
            
            PositionDTO pos = new PositionDTO();
            pos.setX(entity.getX());
            pos.setY(entity.getY());
            dto.setPosition(pos);
            
            dto.setWidth(entity.getWidth());
            dto.setHeight(entity.getHeight());
            dto.setData(entity.getData());
            return dto;
        }).collect(Collectors.toList());

        List<EdgeDTO> edges = edgeEntities.stream().map(entity -> {
            EdgeDTO dto = new EdgeDTO();
            dto.setId(entity.getId());
            dto.setSource(entity.getSource());
            dto.setTarget(entity.getTarget());
            dto.setLabel(entity.getLabel());
            dto.setSourceHandle(entity.getSourceHandle());
            dto.setTargetHandle(entity.getTargetHandle());
            dto.setType(entity.getType());
            return dto;
        }).collect(Collectors.toList());

        CanvasDataDTO canvasData = new CanvasDataDTO();
        canvasData.setNodes(nodes);
        canvasData.setEdges(edges);
        
        return canvasData;
    }
}
