package com.simulator.backend.sandbox;

import java.util.List;
import java.util.Map;

public record SandboxBundle(
        String composeYaml,
        Map<String, String> nginxConfigs,
        String mockApiJs,
        String envFile,
        String entryService,
        List<String> services,
        Map<String, String> nameMap
) {
}
