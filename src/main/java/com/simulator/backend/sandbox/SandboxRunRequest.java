package com.simulator.backend.sandbox;

import com.simulator.backend.dto.DiagramDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SandboxRunRequest(
        @Size(max = 80) String projectName,
        @NotNull @Valid DiagramDTO diagram,
        @Min(1) @Max(50) int virtualUsers,
        @Min(1) @Max(20) int requestsPerVu,
        String loadBalancerAlgo,
        @Min(0) @Max(100) int packetLossPercent,
        @Min(0) @Max(2000) int networkDelayMs
) {
}
