package com.simulator.backend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        String code,
        String message,
        Map<String, String> details,
        Instant timestamp
) {
    public static ApiError of(String code, String message) {
        return new ApiError(code, message, null, Instant.now());
    }

    public static ApiError validation(String message, Map<String, String> details) {
        return new ApiError("VALIDATION_ERROR", message, details, Instant.now());
    }
}
