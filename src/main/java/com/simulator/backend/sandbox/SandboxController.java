package com.simulator.backend.sandbox;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/sandbox")
@RequiredArgsConstructor
public class SandboxController {

    private final SandboxService sandboxService;

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        return ResponseEntity.ok(sandboxService.checkHealth());
    }

    @PostMapping("/run")
    public ResponseEntity<SandboxStatusResponse> startRun(
            Authentication authentication,
            @Valid @RequestBody SandboxRunRequest request
    ) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(sandboxService.startRun(authentication.getName(), request));
    }

    @GetMapping("/{runId}")
    public ResponseEntity<SandboxStatusResponse> getStatus(
            Authentication authentication,
            @PathVariable String runId
    ) {
        return ResponseEntity.ok(sandboxService.getStatus(authentication.getName(), runId));
    }

    @GetMapping("/{runId}/logs")
    public ResponseEntity<Map<String, List<String>>> getLogs(
            Authentication authentication,
            @PathVariable String runId
    ) {
        return ResponseEntity.ok(sandboxService.getContainerLogs(authentication.getName(), runId));
    }

    @DeleteMapping("/{runId}")
    public ResponseEntity<SandboxStatusResponse> stopRun(
            Authentication authentication,
            @PathVariable String runId
    ) {
        return ResponseEntity.ok(sandboxService.stopRun(authentication.getName(), runId));
    }
}
