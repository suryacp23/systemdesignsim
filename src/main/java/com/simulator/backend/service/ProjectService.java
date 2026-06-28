package com.simulator.backend.service;

import com.simulator.backend.dto.ProjectRequest;
import com.simulator.backend.dto.ProjectResponse;
import com.simulator.backend.dto.DiagramDTO;
import com.simulator.backend.entity.Project;
import com.simulator.backend.entity.User;
import com.simulator.backend.mapper.ProjectMapper;
import com.simulator.backend.repository.ProjectRepository;
import com.simulator.backend.repository.UserRepository;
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
    public void saveDiagram(UUID projectId, DiagramDTO data) {
        Project project = getProjectIfOwner(projectId);
        project.setDiagramJson(data);
        projectRepository.save(project);
    }

    public DiagramDTO getDiagram(UUID projectId) {
        Project project = getProjectIfOwner(projectId);
        DiagramDTO diagram = project.getDiagramJson();
        if (diagram == null) {
            diagram = new DiagramDTO();
            diagram.setNodes(java.util.Collections.emptyList());
            diagram.setEdges(java.util.Collections.emptyList());
        }
        return diagram;
    }
}
