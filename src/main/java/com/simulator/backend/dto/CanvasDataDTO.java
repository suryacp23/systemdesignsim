package com.simulator.backend.dto;

import lombok.Data;
import java.util.List;

@Data
public class CanvasDataDTO {
    private List<NodeDTO> nodes;
    private List<EdgeDTO> edges;
}
