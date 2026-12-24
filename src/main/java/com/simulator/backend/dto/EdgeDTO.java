package com.simulator.backend.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.Map;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class EdgeDTO {
    private String id;
    private String source;
    private String target;
    private String label;
    private String sourceHandle;
    private String targetHandle;
    private String type;
    private Map<String, Object> data;
}
