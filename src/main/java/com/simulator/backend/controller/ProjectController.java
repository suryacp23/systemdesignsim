package com.simulator.backend.controller;

import com.simulator.backend.dto.ProjectRequest;
import com.simulator.backend.dto.ProjectResponse;
import com.simulator.backend.service.ProjectService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService projectService;

    @PostMapping
    public ResponseEntity<ProjectResponse> createProject(@Valid @RequestBody ProjectRequest request) {
        return new ResponseEntity<>(projectService.createProject(request), HttpStatus.CREATED);
    }

    @GetMapping
    public ResponseEntity<List<ProjectResponse>> getProjects() {
        return ResponseEntity.ok(projectService.getProjects());
    }

    @GetMapping("/{id}")
    public ResponseEntity<ProjectResponse> getProject(@PathVariable UUID id) {
        return ResponseEntity.ok(projectService.getProject(id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ProjectResponse> updateProject(@PathVariable UUID id, @Valid @RequestBody ProjectRequest request) {
        return ResponseEntity.ok(projectService.updateProject(id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteProject(@PathVariable UUID id) {
        projectService.deleteProject(id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/diagram")
    public ResponseEntity<java.util.Map<String, String>> saveDiagram(@PathVariable UUID id, @RequestBody com.simulator.backend.dto.DiagramDTO data) {
        projectService.saveDiagram(id, data);
        return ResponseEntity.ok(java.util.Map.of("message", "Diagram saved successfully"));
    }

    @GetMapping("/{id}/diagram")
    public ResponseEntity<com.simulator.backend.dto.DiagramDTO> getDiagram(@PathVariable UUID id) {
        return ResponseEntity.ok(projectService.getDiagram(id));
    }
}
