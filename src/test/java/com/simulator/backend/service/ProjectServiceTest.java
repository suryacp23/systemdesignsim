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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collections;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProjectServiceTest {

    @Mock private ProjectRepository projectRepository;
    @Mock private UserRepository userRepository;
    @Mock private ProjectMapper projectMapper;

    @InjectMocks private ProjectService projectService;

    private User owner;
    private UUID projectId;

    @BeforeEach
    void setUp() {
        owner = new User();
        owner.setId(UUID.randomUUID());
        owner.setEmail("owner@example.com");
        projectId = UUID.randomUUID();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("owner@example.com", null, Collections.emptyList())
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void getProjectThrowsNotFoundWhenMissing() {
        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(owner));
        when(projectRepository.findById(projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getProject(projectId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getProjectThrowsForbiddenForNonOwner() {
        User other = new User();
        other.setId(UUID.randomUUID());

        Project project = new Project();
        project.setId(projectId);
        project.setOwner(other);

        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(owner));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));

        assertThatThrownBy(() -> projectService.getProject(projectId))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void getDiagramReturnsEmptyListsWhenDiagramJsonIsNull() {
        Project project = new Project();
        project.setId(projectId);
        project.setOwner(owner);
        project.setDiagramJson(null);

        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(owner));
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));

        DiagramDTO diagram = projectService.getDiagram(projectId);

        assertThat(diagram.getNodes()).isEmpty();
        assertThat(diagram.getEdges()).isEmpty();
    }

    @Test
    void createProjectSetsAuthenticatedOwner() {
        ProjectRequest request = new ProjectRequest();
        request.setTitle("My System");
        Project entity = new Project();
        ProjectResponse response = new ProjectResponse();
        response.setTitle("My System");

        when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(owner));
        when(projectMapper.toEntity(request)).thenReturn(entity);
        when(projectRepository.save(entity)).thenReturn(entity);
        when(projectMapper.toResponse(entity)).thenReturn(response);

        ProjectResponse result = projectService.createProject(request);

        assertThat(entity.getOwner()).isSameAs(owner);
        assertThat(result.getTitle()).isEqualTo("My System");
    }
}
