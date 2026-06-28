package com.simulator.backend.dto;

import lombok.Data;
import java.util.Map;

@Data
public class NodeDTO {
    private String id;
    private String type;
    private PositionDTO position;
    private Double width;
    private Double height;
    private Map<String, Object> data;
}
