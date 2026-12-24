package com.simulator.backend.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.Map;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class NodeDTO {
    private String id;
    private String type;
    private PositionDTO position;
    private Double width;
    private Double height;
    private Map<String, Object> data;
}
