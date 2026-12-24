package com.simulator.backend.sandbox;

import com.simulator.backend.dto.DiagramDTO;
import com.simulator.backend.dto.EdgeDTO;
import com.simulator.backend.dto.NodeDTO;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SandboxManifestGeneratorTest {

    private final SandboxManifestGenerator generator = new SandboxManifestGenerator();

    @Test
    void sanitizesDnsNamesSafely() {
        assertThat(SandboxManifestGenerator.toDnsName("My API; rm -rf /", "api"))
                .isEqualTo("my-api-rm-rf");
        assertThat(SandboxManifestGenerator.toDnsName("123-node", "api"))
                .isEqualTo("n-123-node");
        assertThat(SandboxManifestGenerator.toDnsName("!!!", "svc"))
                .isEqualTo("svc");
    }

    @Test
    void generatesPinnedResourceBoundedComposeAndNginx() {
        NodeDTO client = node("c1", "client", "Client", null, null);
        NodeDTO lb = node("lb1", "loadBalancer", "Global LB", null, 5);
        NodeDTO api1 = node("a1", "api", "API 1; bad", "large", 25);
        NodeDTO api2 = node("a2", "api", "API 2", "small", 15);
        NodeDTO redis = node("r1", "redis", "Redis Cache", "medium", 5);
        NodeDTO db = node("d1", "database", "Primary DB", "medium", 60);

        DiagramDTO diagram = new DiagramDTO();
        diagram.setNodes(List.of(client, lb, api1, api2, redis, db));
        diagram.setEdges(List.of(
                edge("e1", "c1", "lb1"),
                edge("e2", "lb1", "a1"),
                edge("e3", "lb1", "a2"),
                edge("e4", "a1", "r1"),
                edge("e5", "a2", "r1"),
                edge("e6", "r1", "d1")
        ));

        SandboxRunRequest request = new SandboxRunRequest("Test", diagram, 10, 5, "leastConnections", 5, 10);
        SandboxBundle bundle = generator.generate(request, 18080);

        assertThat(bundle.entryService()).isEqualTo("global-lb");
        assertThat(bundle.services()).hasSize(5);
        assertThat(bundle.composeYaml())
                .contains("nginx:1.27-alpine")
                .contains("node:22-alpine")
                .contains("redis:7.4-alpine")
                .contains("postgres:16-alpine")
                .contains("pg_isready -U sim_user -d sim_db")
                .contains("127.0.0.1:18080:80")
                .contains("pids_limit: 128")
                .doesNotContain(";");
        assertThat(bundle.nginxConfigs()).containsKey("nginx-global-lb.conf");
        assertThat(bundle.nginxConfigs().get("nginx-global-lb.conf"))
                .contains("least_conn;")
                .contains("server api-1-bad:8080;")
                .contains("server api-2:8080;");
        assertThat(bundle.envFile()).contains("POSTGRES_PASSWORD=");
    }

    @Test
    void separatesCdnAndLoadBalancerNginxConfigsWithoutProxyLoop() {
        DiagramDTO diagram = new DiagramDTO();
        diagram.setNodes(List.of(
                node("c1", "client", "Client", null, null),
                node("cdn1", "cdn", "Edge CDN", "large", 10),
                node("lb1", "loadBalancer", "Global LB", null, 5),
                node("a1", "api", "Playback API", "medium", 25)
        ));
        diagram.setEdges(List.of(
                edge("e1", "c1", "cdn1"),
                edge("e2", "cdn1", "lb1"),
                edge("e3", "lb1", "a1")
        ));

        SandboxBundle bundle = generator.generate(
                new SandboxRunRequest("Streaming", diagram, 5, 2, "roundRobin", 0, 0),
                18080
        );

        assertThat(bundle.nginxConfigs()).containsKeys("nginx-edge-cdn.conf", "nginx-global-lb.conf");
        assertThat(bundle.nginxConfigs().get("nginx-edge-cdn.conf"))
                .contains("proxy_cache edge_cache;")
                .contains("server global-lb:80;")
                .doesNotContain("playback-api");
        assertThat(bundle.nginxConfigs().get("nginx-global-lb.conf"))
                .contains("server playback-api:8080;")
                .doesNotContain("global-lb:80;")
                .doesNotContain("proxy_cache");
        assertThat(bundle.composeYaml())
                .contains("./nginx-edge-cdn.conf:/etc/nginx/nginx.conf:ro")
                .contains("./nginx-global-lb.conf:/etc/nginx/nginx.conf:ro");
    }

    @Test
    void runsKafkaAsRabbitMqAndPointsTheApiAtItsRealPort() {
        DiagramDTO diagram = new DiagramDTO();
        diagram.setNodes(List.of(
                node("c1", "client", "Client", null, null),
                node("a1", "api", "Orders API", null, 10),
                node("k1", "kafka", "Events", null, null)
        ));
        diagram.setEdges(List.of(edge("e1", "c1", "a1"), edge("e2", "a1", "k1")));

        String compose = generator.generate(
                new SandboxRunRequest("Events", diagram, 5, 2, "roundRobin", 0, 0), 18080).composeYaml();

        assertThat(compose)
                .contains("DOWNSTREAM_URLS: \"amqp://events:5672\"")
                .doesNotContain("9092")
                .doesNotContain("rabbitmq-diagnostics");
    }

    @Test
    void everyContainerCarriesItsExpiryTime() {
        DiagramDTO diagram = new DiagramDTO();
        diagram.setNodes(List.of(node("a1", "api", "API", null, 10), node("d1", "database", "DB", null, null)));
        diagram.setEdges(List.of(edge("e1", "a1", "d1")));

        String compose = generator.generate(
                new SandboxRunRequest("Labels", diagram, 5, 2, "roundRobin", 0, 0), 18080).composeYaml();

        assertThat(compose.split("syssim.expires-at: \"\\$\\{SIM_EXPIRES_AT}\"", -1)).hasSize(3);
    }

    @Test
    void sweepsOnlyExpiredSandboxesOfThisApp() {
        Instant now = Instant.ofEpochSecond(1_000);
        assertThat(SandboxService.expiredRunIds(List.of(
                "sim-0123456789 999",
                "sim-0123456789 999",
                "sim-aaaaaaaaaa 1001",
                "someone-elses-project 1",
                "sim-bbbbbbbbbb",
                "sim-cccccccccc soon",
                ""
        ), now)).containsExactly("sim-0123456789");
    }

    @Test
    void rejectsDiagramWithNoServerNodes() {
        DiagramDTO diagram = new DiagramDTO();
        diagram.setNodes(List.of(node("c1", "client", "Client", null, null)));
        diagram.setEdges(List.of());

        SandboxRunRequest request = new SandboxRunRequest("Empty", diagram, 5, 2, "roundRobin", 0, 0);

        assertThatThrownBy(() -> generator.generate(request, 18080))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one server node");
    }

    private NodeDTO node(String id, String type, String label, String size, Integer processingTime) {
        NodeDTO dto = new NodeDTO();
        dto.setId(id);
        dto.setType("custom");
        java.util.HashMap<String, Object> data = new java.util.HashMap<>();
        data.put("type", type);
        data.put("label", label);
        if (size != null) data.put("instanceSize", size);
        if (processingTime != null) data.put("processingTime", processingTime);
        dto.setData(data);
        return dto;
    }

    private EdgeDTO edge(String id, String source, String target) {
        EdgeDTO dto = new EdgeDTO();
        dto.setId(id);
        dto.setSource(source);
        dto.setTarget(target);
        dto.setType("custom");
        dto.setData(Map.of("type", "smoothstep"));
        return dto;
    }
}
