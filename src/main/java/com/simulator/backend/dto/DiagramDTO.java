package com.simulator.backend.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class DiagramDTO {
    @Valid
    private List<NodeDTO> nodes;
    @Valid
    private List<EdgeDTO> edges;
}
