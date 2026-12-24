package com.simulator.backend.sandbox;

import com.simulator.backend.dto.DiagramDTO;
import com.simulator.backend.dto.EdgeDTO;
import com.simulator.backend.dto.NodeDTO;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Generates pinned, resource-bounded Docker Compose artifacts strictly from allowlisted templates.
 */
@Component
public class SandboxManifestGenerator {

    private static final String IMG_NODE = "node:22-alpine";
    private static final String IMG_NGINX = "nginx:1.27-alpine";
    private static final String IMG_REDIS = "redis:7.4-alpine";
    private static final String IMG_POSTGRES = "postgres:16-alpine";
    private static final String IMG_RABBITMQ = "rabbitmq:3.13-management-alpine";

    /** Label with the time (epoch seconds) after which a container may be removed. */
    static final String EXPIRES_LABEL = "syssim.expires-at";
    static final String EXPIRES_ENV = "SIM_EXPIRES_AT";

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String MOCK_API_SCRIPT = loadMockApiScript();

    private static String loadMockApiScript() {
        ClassPathResource resource = new ClassPathResource("sandbox/mock-api.js");
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to load classpath resource sandbox/mock-api.js", ex);
        }
    }

    public SandboxBundle generate(SandboxRunRequest request, int hostPort) {
        DiagramDTO diagram = request.diagram();
        List<NodeDTO> nodes = diagram.getNodes() != null ? diagram.getNodes() : List.of();
        List<EdgeDTO> edges = diagram.getEdges() != null ? diagram.getEdges() : List.of();

        List<NodeDTO> runnableNodes = nodes.stream()
                .filter(n -> !"client".equals(nodeType(n)))
                .toList();

        if (runnableNodes.isEmpty()) {
            throw new IllegalArgumentException("Diagram must contain at least one server node besides Client");
        }
        if (runnableNodes.size() > 12) {
            throw new IllegalArgumentException("Local sandbox supports at most 12 server containers per run");
        }

        Map<String, String> nameMap = buildServiceNameMap(nodes);
        Map<String, NodeDTO> byId = new HashMap<>();
        for (NodeDTO n : nodes) {
            byId.put(n.getId(), n);
        }

        NodeDTO entryNode = findEntryNode(nodes, edges, runnableNodes);
        String entryService = nameMap.get(entryNode.getId());

        Map<String, String> nginxConfigs = buildNginxConfigs(runnableNodes, edges, byId, nameMap, request.loadBalancerAlgo());
        String pgPassword = randomPassword();
        String rabbitPassword = randomPassword();
        String envFile = "POSTGRES_USER=sim_user\nPOSTGRES_PASSWORD=" + pgPassword
                + "\nPOSTGRES_DB=sim_db\nRABBITMQ_USER=sim_queue\nRABBITMQ_PASS=" + rabbitPassword + "\n";

        double errorRate = Math.max(0.0, Math.min(1.0, request.packetLossPercent() / 100.0));
        int extraDelay = Math.max(0, request.networkDelayMs());

        List<String> serviceNames = new ArrayList<>();
        StringBuilder compose = new StringBuilder();
        compose.append("services:\n");
        boolean hasDb = false;

        for (NodeDTO node : runnableNodes) {
            String type = nodeType(node);
            String svcName = nameMap.get(node.getId());
            serviceNames.add(svcName);
            boolean isEntry = node.getId().equals(entryNode.getId());
            String size = instanceSize(node);
            String cpus = switch (size) {
                case "large" -> "1.0";
                case "medium" -> "0.75";
                default -> "0.5";
            };
            int memMb = switch (size) {
                case "large" -> 512;
                case "medium" -> 384;
                default -> 256;
            };

            compose.append("  ").append(svcName).append(":\n");

            switch (type) {
                case "database" -> {
                    hasDb = true;
                    compose.append("    image: ").append(IMG_POSTGRES).append('\n')
                            .append("    environment:\n")
                            .append("      POSTGRES_USER: ${POSTGRES_USER}\n")
                            .append("      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}\n")
                            .append("      POSTGRES_DB: ${POSTGRES_DB}\n")
                            .append("    healthcheck:\n")
                            .append("      test: [\"CMD-SHELL\", \"pg_isready -U sim_user -d sim_db\"]\n")
                            .append("      interval: 5s\n")
                            .append("      timeout: 3s\n")
                            .append("      retries: 10\n");
                }
                case "redis" -> compose.append("    image: ").append(IMG_REDIS).append('\n')
                        .append("    command: [\"redis-server\", \"--maxmemory\", \"").append(Math.max(64, memMb / 2))
                        .append("mb\", \"--maxmemory-policy\", \"allkeys-lru\"]\n")
                        .append("    healthcheck:\n")
                        .append("      test: [\"CMD\", \"redis-cli\", \"ping\"]\n")
                        .append("      interval: 5s\n")
                        .append("      timeout: 3s\n")
                        .append("      retries: 10\n");
                case "queue", "kafka" -> compose.append("    image: ").append(IMG_RABBITMQ).append('\n')
                        .append("    environment:\n")
                        .append("      RABBITMQ_DEFAULT_USER: ${RABBITMQ_USER}\n")
                        .append("      RABBITMQ_DEFAULT_PASS: ${RABBITMQ_PASS}\n")
                        .append("    healthcheck:\n")
                        // Not rabbitmq-diagnostics: run as root before the server is up, it creates an
                        // .erlang.cookie the server may not read, and the server then crashes.
                        .append("      test: [\"CMD\", \"nc\", \"-z\", \"127.0.0.1\", \"5672\"]\n")
                        .append("      interval: 8s\n")
                        .append("      timeout: 5s\n")
                        .append("      retries: 10\n");
                case "loadBalancer", "cdn" -> {
                    compose.append("    image: ").append(IMG_NGINX).append('\n')
                            .append("    volumes:\n")
                            .append("      - ./nginx-").append(svcName).append(".conf:/etc/nginx/nginx.conf:ro\n");
                    if (isEntry) {
                        compose.append("    ports:\n")
                                .append("      - \"127.0.0.1:").append(hostPort).append(":80\"\n");
                    }
                }
                default -> {
                    int delayMs = processingTimeMs(node) + extraDelay;
                    String downstream = buildDownstreamEnv(node.getId(), edges, byId, nameMap);
                    compose.append("    image: ").append(IMG_NODE).append('\n')
                            .append("    entrypoint: [\"node\", \"/app/mock-api.js\"]\n")
                            .append("    user: \"1000:1000\"\n")
                            .append("    environment:\n")
                            .append("      SERVICE_NAME: \"").append(svcName).append("\"\n")
                            .append("      PROCESSING_TIME_MS: \"").append(delayMs).append("\"\n")
                            .append("      ERROR_RATE: \"").append(String.format(Locale.US, "%.2f", errorRate)).append("\"\n")
                            .append("      DOWNSTREAM_URLS: \"").append(downstream).append("\"\n")
                            .append("      POSTGRES_USER: ${POSTGRES_USER}\n")
                            .append("      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}\n")
                            .append("      POSTGRES_DB: ${POSTGRES_DB}\n")
                            .append("      RABBITMQ_USER: ${RABBITMQ_USER}\n")
                            .append("      RABBITMQ_PASS: ${RABBITMQ_PASS}\n")
                            .append("      PORT: \"8080\"\n")
                            .append("    volumes:\n")
                            .append("      - ./mock-api.js:/app/mock-api.js:ro\n");
                    if (isEntry) {
                        compose.append("    ports:\n")
                                .append("      - \"127.0.0.1:").append(hostPort).append(":8080\"\n");
                    }
                }
            }

            // Lets the clean-up find this container even after the backend has restarted.
            compose.append("    labels:\n")
                    .append("      ").append(EXPIRES_LABEL).append(": \"${").append(EXPIRES_ENV).append("}\"\n");
            compose.append("    cpus: ").append(cpus).append('\n')
                    .append("    mem_limit: ").append(memMb).append("m\n")
                    .append("    pids_limit: 128\n")
                    .append("    networks:\n")
                    .append("      - sim-net\n\n");
        }

        compose.append("networks:\n")
                .append("  sim-net:\n")
                .append("    driver: bridge\n");

        // Keep explicit note when DB exists (ephemeral container storage torn down on stop)
        if (hasDb) {
            compose.append("# Postgres uses ephemeral container storage for sandbox runs.\n");
        }

        return new SandboxBundle(compose.toString(), nginxConfigs, MOCK_API_SCRIPT, envFile, entryService, serviceNames, nameMap);
    }

    private Map<String, String> buildNginxConfigs(
            List<NodeDTO> runnableNodes,
            List<EdgeDTO> edges,
            Map<String, NodeDTO> byId,
            Map<String, String> nameMap,
            String lbAlgo
    ) {
        Map<String, String> configs = new HashMap<>();
        for (NodeDTO proxy : runnableNodes) {
            String type = nodeType(proxy);
            if (!"loadBalancer".equals(type) && !"cdn".equals(type)) continue;

            String svcName = nameMap.get(proxy.getId());
            String upstream = upstreamName(svcName);
            boolean isCdn = "cdn".equals(type);

            StringBuilder sb = new StringBuilder();
            sb.append("events {\n  worker_connections 512;\n}\n\nhttp {\n");
            if (isCdn) {
                sb.append("  proxy_cache_path /tmp/nginx_cache levels=1:2 keys_zone=edge_cache:10m max_size=64m inactive=60s use_temp_path=off;\n\n");
            }

            sb.append("  upstream ").append(upstream).append(" {\n");
            if (!isCdn && "leastConnections".equals(lbAlgo)) {
                sb.append("    least_conn;\n");
            }

            List<NodeDTO> targets = edges.stream()
                    .filter(e -> proxy.getId().equals(e.getSource()))
                    .map(e -> byId.get(e.getTarget()))
                    .filter(n -> n != null && !"client".equals(nodeType(n)))
                    .toList();

            if (targets.isEmpty()) {
                sb.append("    server 127.0.0.1:8080;\n");
            } else {
                for (NodeDTO target : targets) {
                    String tType = nodeType(target);
                    int port = ("loadBalancer".equals(tType) || "cdn".equals(tType)) ? 80 : 8080;
                    sb.append("    server ").append(nameMap.get(target.getId())).append(':').append(port);
                    if (!isCdn && "weightedRoundRobin".equals(lbAlgo)) {
                        int weight = switch (instanceSize(target)) {
                            case "large" -> 4;
                            case "medium" -> 2;
                            default -> 1;
                        };
                        sb.append(" weight=").append(weight);
                    }
                    sb.append(";\n");
                }
            }

            sb.append("  }\n\n")
                    .append("  server {\n")
                    .append("    listen 80;\n")
                    .append("    location /health {\n")
                    .append("      return 200 \"ok\";\n")
                    .append("    }\n")
                    .append("    location / {\n");
            if (isCdn) {
                sb.append("      proxy_cache edge_cache;\n")
                        .append("      proxy_cache_valid 200 10s;\n")
                        .append("      add_header X-Cache-Status $upstream_cache_status;\n");
            }
            sb.append("      proxy_pass http://").append(upstream).append(";\n")
                    .append("      proxy_set_header Host $host;\n")
                    .append("      proxy_connect_timeout 2s;\n")
                    .append("      proxy_read_timeout 10s;\n")
                    .append("    }\n")
                    .append("  }\n")
                    .append("}\n");

            configs.put("nginx-" + svcName + ".conf", sb.toString());
        }
        return configs;
    }

    private String buildDownstreamEnv(
            String nodeId,
            List<EdgeDTO> edges,
            Map<String, NodeDTO> byId,
            Map<String, String> nameMap
    ) {
        List<String> urls = new ArrayList<>();
        for (EdgeDTO edge : edges) {
            if (!nodeId.equals(edge.getSource())) continue;
            NodeDTO target = byId.get(edge.getTarget());
            if (target == null) continue;
            String tName = nameMap.get(target.getId());
            switch (nodeType(target)) {
                case "api" -> urls.add("http://" + tName + ":8080/");
                case "loadBalancer", "cdn" -> urls.add("http://" + tName + ":80/");
                case "redis" -> urls.add("redis://" + tName + ":6379");
                case "database" -> urls.add("pg://" + tName + ":5432");
                // Kafka nodes run as RabbitMQ here, because a Kafka broker needs too much memory.
                case "queue", "kafka" -> urls.add("amqp://" + tName + ":5672");
                default -> { }
            }
        }
        return String.join(",", urls);
    }

    private Map<String, String> buildServiceNameMap(List<NodeDTO> nodes) {
        Map<String, String> map = new HashMap<>();
        Set<String> used = new HashSet<>();
        for (NodeDTO node : nodes) {
            Object label = node.getData() != null ? node.getData().get("label") : null;
            String base = toDnsName(label != null ? String.valueOf(label) : node.getId(), nodeType(node));
            String candidate = base;
            int idx = 2;
            while (used.contains(candidate)) {
                candidate = base.substring(0, Math.min(base.length(), 36)) + "-" + idx++;
            }
            used.add(candidate);
            map.put(node.getId(), candidate);
        }
        return map;
    }

    private NodeDTO findEntryNode(List<NodeDTO> allNodes, List<EdgeDTO> edges, List<NodeDTO> runnableNodes) {
        NodeDTO client = allNodes.stream()
                .filter(n -> "client".equals(nodeType(n)))
                .findFirst()
                .orElse(null);
        if (client != null) {
            for (EdgeDTO e : edges) {
                if (client.getId().equals(e.getSource())) {
                    NodeDTO target = runnableNodes.stream()
                            .filter(n -> n.getId().equals(e.getTarget()))
                            .findFirst()
                            .orElse(null);
                    if (target != null) return target;
                }
            }
        }
        return runnableNodes.stream()
                .filter(n -> {
                    String t = nodeType(n);
                    return "cdn".equals(t) || "loadBalancer".equals(t) || "api".equals(t);
                })
                .findFirst()
                .orElse(runnableNodes.get(0));
    }

    static String toDnsName(String raw, String fallback) {
        if (raw == null) raw = "";
        String cleaned = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (cleaned.length() > 40) {
            cleaned = cleaned.substring(0, 40).replaceAll("-$", "");
        }
        if (cleaned.isEmpty()) {
            cleaned = fallback != null && !fallback.isBlank() ? fallback.toLowerCase(Locale.ROOT) : "svc";
        }
        return Character.isLetter(cleaned.charAt(0)) ? cleaned : "n-" + cleaned;
    }

    private String upstreamName(String svcName) {
        return svcName.replace('-', '_') + "_upstream";
    }

    private String nodeType(NodeDTO node) {
        if (node.getData() != null && node.getData().get("type") != null) {
            String t = String.valueOf(node.getData().get("type"));
            return switch (t) {
                case "client", "api", "database", "redis", "queue", "kafka", "loadBalancer", "cdn" -> t;
                default -> "api";
            };
        }
        return "api";
    }

    private String instanceSize(NodeDTO node) {
        if (node.getData() != null && node.getData().get("instanceSize") != null) {
            String raw = String.valueOf(node.getData().get("instanceSize"));
            if ("medium".equals(raw) || "large".equals(raw)) return raw;
        }
        return "small";
    }

    private int processingTimeMs(NodeDTO node) {
        if (node.getData() != null && node.getData().get("processingTime") != null) {
            try {
                int val = (int) Math.round(Double.parseDouble(String.valueOf(node.getData().get("processingTime"))));
                return Math.max(0, Math.min(2000, val));
            } catch (NumberFormatException ignored) { }
        }
        return 20;
    }

    private String randomPassword() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
