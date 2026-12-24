package com.simulator.backend.service;

import com.simulator.backend.dto.DiagramDTO;
import com.simulator.backend.dto.ProjectRequest;
import com.simulator.backend.dto.ProjectResponse;
import com.simulator.backend.entity.Project;
import com.simulator.backend.entity.User;
import com.simulator.backend.exception.ResourceNotFoundException;
import com.simulator.backend.mapper.ProjectMapper;
import com.simulator.backend.repository.ProjectRepository;
import com.simulator.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final ProjectMapper projectMapper;

    private User getAuthenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found"));
    }

    @Transactional
    public ProjectResponse createProject(ProjectRequest request) {
        User user = getAuthenticatedUser();
        Project project = projectMapper.toEntity(request);
        project.setOwner(user);
        Project savedProject = projectRepository.save(project);
        return projectMapper.toResponse(savedProject);
    }

    @Transactional(readOnly = true)
    public List<ProjectResponse> getProjects() {
        User user = getAuthenticatedUser();
        return projectRepository.findByOwnerIdOrderByUpdatedAtDesc(user.getId())
                .stream()
                .map(projectMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public ProjectResponse getProject(UUID id) {
        return projectMapper.toResponse(getProjectIfOwner(id));
    }

    @Transactional
    public ProjectResponse updateProject(UUID id, ProjectRequest request) {
        Project project = getProjectIfOwner(id);
        project.setTitle(request.getTitle());
        project.setDescription(request.getDescription());
        return projectMapper.toResponse(projectRepository.save(project));
    }

    @Transactional
    public void deleteProject(UUID id) {
        Project project = getProjectIfOwner(id);
        projectRepository.delete(project);
    }

    private Project getProjectIfOwner(UUID id) {
        User user = getAuthenticatedUser();
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found"));

        if (!project.getOwner().getId().equals(user.getId())) {
            throw new AccessDeniedException("You do not have permission to access this project");
        }

        return project;
    }

    @Transactional
    public void saveDiagram(UUID projectId, DiagramDTO data) {
        Project project = getProjectIfOwner(projectId);
        project.setDiagramJson(data);
        projectRepository.save(project);
    }

    @Transactional(readOnly = true)
    public DiagramDTO getDiagram(UUID projectId) {
        Project project = getProjectIfOwner(projectId);
        DiagramDTO diagram = project.getDiagramJson();
        if (diagram == null) {
            diagram = new DiagramDTO();
            diagram.setNodes(Collections.emptyList());
            diagram.setEdges(Collections.emptyList());
        }
        return diagram;
    }
}
