package com.simulator.backend.dto;

import lombok.Data;

@Data
public class EdgeDTO {
    private String id;
    private String source;
    private String target;
    private String label;
    private String sourceHandle;
    private String targetHandle;
    private String type;
}
