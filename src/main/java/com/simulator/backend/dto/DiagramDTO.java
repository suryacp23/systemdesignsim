package com.simulator.backend.dto;

import lombok.Data;
import java.util.List;

@Data
public class DiagramDTO {
    private List<NodeDTO> nodes;
    private List<EdgeDTO> edges;
}
