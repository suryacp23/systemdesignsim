package com.simulator.backend.sandbox;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record SandboxStatusResponse(
        String runId,
        String state,
        String message,
        Integer hostPort,
        String entryService,
        int totalRequests,
        int completedRequests,
        int failedRequests,
        long minLatencyMs,
        long avgLatencyMs,
        long p95LatencyMs,
        long p99LatencyMs,
        long maxLatencyMs,
        Map<String, Integer> statusCodes,
        List<String> services,
        List<String> logs,
        Instant startedAt,
        Instant expiresAt
) {
}
