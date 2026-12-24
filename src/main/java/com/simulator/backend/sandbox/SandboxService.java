package com.simulator.backend.sandbox;

import com.simulator.backend.exception.ResourceNotFoundException;
import jakarta.annotation.PreDestroy;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;
import java.util.Set;
import java.util.LinkedHashSet;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class SandboxService {

    private static final Logger log = LoggerFactory.getLogger(SandboxService.class);
    private static final int MAX_GLOBAL_ACTIVE_RUNS = 2;
    private static final long SANDBOX_TTL_SECONDS = 120L;
    private static final int MAX_LOGS = 40;
    private static final long SWEEP_INTERVAL_SECONDS = 30L;
    private static final Duration FORGET_AFTER = Duration.ofMinutes(10);
    private static final Pattern RUN_ID = Pattern.compile("sim-[0-9a-f]{10}");

    private final SandboxManifestGenerator generator;
    private final boolean sandboxEnabled;
    private final Map<String, SandboxRun> runs = new ConcurrentHashMap<>();
    private final ExecutorService runnerPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public SandboxService(
            SandboxManifestGenerator generator,
            @Value("${app.sandbox.enabled:false}") boolean sandboxEnabled
    ) {
        this.generator = generator;
        this.sandboxEnabled = sandboxEnabled;
    }

    /**
     * Removes expired containers now and every 30 seconds. The timer of a run is lost when the
     * backend restarts, so this goes by the label on the containers, not by what is in memory.
     */
    @EventListener(ApplicationReadyEvent.class)
    void startSweeping() {
        if (sandboxEnabled) {
            reaper.scheduleWithFixedDelay(this::sweepExpired, 0, SWEEP_INTERVAL_SECONDS, TimeUnit.SECONDS);
        }
    }

    private void sweepExpired() {
        try {
            String label = SandboxManifestGenerator.EXPIRES_LABEL;
            // Backticks, not double quotes: on Windows, Java drops double quotes inside an argument.
            Process process = new ProcessBuilder(
                    "docker", "ps", "-a", "--filter", "label=" + label,
                    "--format", "{{.Label `com.docker.compose.project`}} {{.Label `" + label + "`}}"
            ).redirectErrorStream(true).start();
            List<String> lines;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                lines = reader.lines().toList();
            }
            if (process.waitFor() != 0) {
                throw new IOException("docker ps failed: " + String.join(" ", lines));
            }
            for (String runId : expiredRunIds(lines, Instant.now())) {
                log.info("Removing expired sandbox {}", runId);
                SandboxRun run = runs.get(runId);
                if (run != null) {
                    teardownRun(run, "Auto-stopped after " + SANDBOX_TTL_SECONDS + "s TTL.");
                } else {
                    removeProject(runId);
                }
            }
            Instant cutoff = Instant.now().minus(FORGET_AFTER);
            runs.values().removeIf(run -> run.cleanedUp && run.expiresAt.isBefore(cutoff));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            // An exception would cancel the schedule, and Docker may only be stopped for a moment.
            log.warn("Could not check for expired sandboxes: {}", ex.getMessage());
        }
    }

    /** Removes the containers and network of a run that this backend no longer remembers. */
    private void removeProject(String runId) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("docker", "compose", "-p", runId, "down", "-v", "--remove-orphans")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly();
        }
    }

    /** Reads lines of "project expiry" and returns the runs whose time is up. */
    static Set<String> expiredRunIds(List<String> lines, Instant now) {
        Set<String> expired = new LinkedHashSet<>();
        for (String line : lines) {
            String[] parts = line.trim().split("\\s+");
            boolean valid = parts.length == 2
                    && RUN_ID.matcher(parts[0]).matches()
                    && parts[1].matches("\\d{1,12}");
            if (valid && Long.parseLong(parts[1]) <= now.getEpochSecond()) {
                expired.add(parts[0]);
            }
        }
        return expired;
    }

    public Map<String, Object> checkHealth() {
        if (!sandboxEnabled) {
            return Map.of(
                    "enabled", false,
                    "dockerAvailable", false,
                    "message", "Real Docker sandbox is disabled (set SANDBOX_ENABLED=true for local runs)."
            );
        }
        boolean dockerOk = isDockerAvailable();
        return Map.of(
                "enabled", true,
                "dockerAvailable", dockerOk,
                "message", dockerOk
                        ? "Docker daemon is ready for local sandbox runs."
                        : "Docker daemon is not running. Start Docker Desktop and try again."
        );
    }

    /** Synchronized, so two requests at once cannot both pass the limits below. */
    public synchronized SandboxStatusResponse startRun(String ownerEmail, SandboxRunRequest request) {
        if (!sandboxEnabled) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Real Docker sandbox is disabled on this server (set SANDBOX_ENABLED=true locally)."
            );
        }
        if (!isDockerAvailable()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Docker daemon is not running. Start Docker Desktop and try again."
            );
        }

        long activeGlobal = runs.values().stream().filter(SandboxRun::isActive).count();
        if (activeGlobal >= MAX_GLOBAL_ACTIVE_RUNS) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum active sandbox runs reached. Stop an existing run first."
            );
        }
        boolean userHasActive = runs.values().stream()
                .anyMatch(r -> r.ownerEmail.equals(ownerEmail) && r.isActive());
        if (userHasActive) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "You already have an active sandbox run. Stop it before starting another."
            );
        }

        // The containers of a finished run stay up for a while, for their logs, but not beside a new run.
        runs.values().stream()
                .filter(r -> r.ownerEmail.equals(ownerEmail) && !r.cleanedUp)
                .forEach(r -> teardownRun(r, "Replaced by a new run."));

        int hostPort = findFreePort();
        SandboxBundle bundle = generator.generate(request, hostPort);
        String runId = "sim-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        int totalRequests = request.virtualUsers() * request.requestsPerVu();

        SandboxRun run = new SandboxRun(runId, ownerEmail, hostPort, bundle.entryService(), bundle.services(), totalRequests);
        runs.put(runId, run);
        run.appendLog("Generated pinned Docker Compose bundle for " + bundle.services().size() + " container(s).");

        // Hard TTL teardown so containers never leak.
        reaper.schedule(() -> teardownRun(run, "Auto-stopped after " + SANDBOX_TTL_SECONDS + "s TTL."), SANDBOX_TTL_SECONDS, TimeUnit.SECONDS);

        runnerPool.submit(() -> executeRun(run, bundle, request));
        return run.toResponse();
    }

    public SandboxStatusResponse getStatus(String ownerEmail, String runId) {
        SandboxRun run = getOwnedRun(ownerEmail, runId);
        return run.toResponse();
    }

    /**
     * Read-only snapshot of per-container stdout/stderr tails. Never modifies containers or load execution.
     */
    public Map<String, List<String>> getContainerLogs(String ownerEmail, String runId) {
        SandboxRun run = getOwnedRun(ownerEmail, runId);
        Path workDir = run.workDir;
        if (workDir == null || run.cleanedUp) {
            return Map.copyOf(run.cachedServiceLogs);
        }

        Map<String, List<String>> snapshot = new LinkedHashMap<>();
        for (String service : run.services) {
            List<String> lines = readServiceTail(workDir, run.runId, service, 20);
            if (!lines.isEmpty()) {
                run.cachedServiceLogs.put(service, lines);
                snapshot.put(service, lines);
            } else {
                snapshot.put(service, run.cachedServiceLogs.getOrDefault(service, List.of()));
            }
        }
        return snapshot;
    }

    private List<String> readServiceTail(Path workDir, String projectId, String service, int tailLines) {
        List<String> lines = new ArrayList<>();
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "docker", "compose", "-p", projectId, "-f", "docker-compose.yml",
                    "logs", "--no-color", "--no-log-prefix", "--tail", String.valueOf(tailLines), service
            );
            pb.directory(workDir.toFile());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        lines.add(line);
                    }
                }
            }
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (Exception ignored) { }
        if (lines.size() > tailLines) {
            return lines.subList(lines.size() - tailLines, lines.size());
        }
        return lines;
    }

    public SandboxStatusResponse stopRun(String ownerEmail, String runId) {
        SandboxRun run = getOwnedRun(ownerEmail, runId);
        teardownRun(run, "Stopped by user.");
        return run.toResponse();
    }

    private SandboxRun getOwnedRun(String ownerEmail, String runId) {
        SandboxRun run = runs.get(runId);
        if (run == null) {
            throw new ResourceNotFoundException("Sandbox run not found");
        }
        if (!run.ownerEmail.equals(ownerEmail)) {
            throw new AccessDeniedException("You do not have permission to access this sandbox run");
        }
        return run;
    }

    private void executeRun(SandboxRun run, SandboxBundle bundle, SandboxRunRequest request) {
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("sysdesign-sandbox-" + run.runId + "-");
            run.workDir = workDir;
            Files.writeString(workDir.resolve("docker-compose.yml"), bundle.composeYaml(), StandardCharsets.UTF_8);
            for (Map.Entry<String, String> entry : bundle.nginxConfigs().entrySet()) {
                Files.writeString(workDir.resolve(entry.getKey()), entry.getValue(), StandardCharsets.UTF_8);
            }
            Files.writeString(workDir.resolve("mock-api.js"), bundle.mockApiJs(), StandardCharsets.UTF_8);
            String expiry = SandboxManifestGenerator.EXPIRES_ENV + "=" + run.expiresAt.getEpochSecond() + "\n";
            Files.writeString(workDir.resolve(".env"), bundle.envFile() + expiry, StandardCharsets.UTF_8);

            run.state = "STARTING";
            run.message = "Starting containers via docker compose up -d...";
            run.appendLog(run.message);

            int upExit = runCommand(
                    workDir,
                    run,
                    "docker", "compose", "-p", run.runId, "-f", "docker-compose.yml", "up", "-d", "--wait", "--wait-timeout", "60"
            );
            if (upExit != 0 || run.cancelled) {
                if (!run.cancelled) {
                    run.state = "FAILED";
                    run.message = "docker compose up failed (exit " + upExit + ").";
                    run.appendLog(run.message);
                }
                return;
            }

            run.state = "HEALTH_CHECK";
            run.message = "Waiting for entry container (" + run.entryService + ") on port " + run.hostPort + "...";
            run.appendLog(run.message);

            boolean healthy = waitForEntryHealth(run);
            if (!healthy || run.cancelled) {
                if (!run.cancelled) {
                    run.state = "FAILED";
                    run.message = "Entry container did not become healthy in time.";
                    run.appendLog(run.message);
                }
                return;
            }

            run.state = "LOAD_TESTING";
            run.message = "Running " + request.virtualUsers() + " concurrent VUs x " + request.requestsPerVu() + " requests...";
            run.appendLog(run.message);

            runLoadTest(run, request.virtualUsers(), request.requestsPerVu());

            if (!run.cancelled) {
                run.state = "COMPLETED";
                run.message = "Real Docker load test completed (" + run.completed.get() + " ok, " + run.failed.get() + " failed).";
                run.appendLog(run.message);
            }
        } catch (Exception ex) {
            log.error("Sandbox run {} failed", run.runId, ex);
            if (!run.cancelled) {
                run.state = "FAILED";
                run.message = "Sandbox error: " + ex.getMessage();
                run.appendLog(run.message);
            }
        } finally {
            if (run.cancelled || "FAILED".equals(run.state)) {
                cleanupContainers(run);
            }
        }
    }

    private boolean waitForEntryHealth(SandboxRun run) throws InterruptedException {
        URI healthUri = URI.create("http://127.0.0.1:" + run.hostPort + "/health");
        for (int attempt = 0; attempt < 30; attempt++) {
            if (run.cancelled) return false;
            try {
                HttpRequest req = HttpRequest.newBuilder(healthUri)
                        .timeout(Duration.ofSeconds(2))
                        .GET()
                        .build();
                HttpResponse<Void> res = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
                if (res.statusCode() == 200) {
                    run.appendLog("Entry health check passed (200 OK).");
                    return true;
                }
            } catch (Exception ignored) { }
            Thread.sleep(1000);
        }
        return false;
    }

    private void runLoadTest(SandboxRun run, int vus, int reqsPerVu) throws InterruptedException {
        URI targetUri = URI.create("http://127.0.0.1:" + run.hostPort + "/");
        ExecutorService loadPool = Executors.newFixedThreadPool(vus);
        List<Future<?>> futures = new ArrayList<>();

        for (int vu = 0; vu < vus; vu++) {
            futures.add(loadPool.submit(() -> {
                for (int i = 0; i < reqsPerVu; i++) {
                    if (run.cancelled) return;
                    long startNs = System.nanoTime();
                    try {
                        HttpRequest req = HttpRequest.newBuilder(targetUri)
                                .timeout(Duration.ofSeconds(5))
                                .GET()
                                .build();
                        HttpResponse<Void> res = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
                        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                        run.latenciesMs.add(elapsedMs);
                        String codeKey = String.valueOf(res.statusCode());
                        run.statusCodes.merge(codeKey, 1, Integer::sum);
                        if (res.statusCode() >= 200 && res.statusCode() < 400) {
                            run.completed.incrementAndGet();
                        } else {
                            run.failed.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                        run.latenciesMs.add(elapsedMs);
                        run.statusCodes.merge("ERR", 1, Integer::sum);
                        run.failed.incrementAndGet();
                    }
                }
            }));
        }

        loadPool.shutdown();
        loadPool.awaitTermination(90, TimeUnit.SECONDS);
    }

    private void teardownRun(SandboxRun run, String reason) {
        if (run.cancelled && "STOPPED".equals(run.state)) {
            return;
        }
        run.cancelled = true;
        if (!"COMPLETED".equals(run.state) && !"FAILED".equals(run.state)) {
            run.state = "STOPPED";
        }
        run.message = reason;
        run.appendLog(reason);
        cleanupContainers(run);
    }

    private void cleanupContainers(SandboxRun run) {
        Path workDir = run.workDir;
        if (workDir == null) return;
        synchronized (run) {
            if (run.cleanedUp) return;
            run.cleanedUp = true;
        }
        try {
            runCommand(workDir, run, "docker", "compose", "-p", run.runId, "-f", "docker-compose.yml", "down", "-v", "--remove-orphans");
        } catch (Exception ex) {
            log.warn("Failed to stop sandbox {}", run.runId, ex);
        }
        try (var stream = Files.walk(workDir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
    }

    private int runCommand(Path workDir, SandboxRun run, String... command) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    run.appendLog(line);
                }
            }
        }
        boolean finished = process.waitFor(90, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return -1;
        }
        return process.exitValue();
    }

    private boolean isDockerAvailable() {
        try {
            Process p = new ProcessBuilder("docker", "info", "--format", "{{.ServerVersion}}")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = p.waitFor(4, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception ex) {
            return false;
        }
    }

    private int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to allocate free host port for sandbox", ex);
        }
    }

    @PreDestroy
    public void shutdown() {
        runs.values().forEach(run -> teardownRun(run, "Backend shutting down."));
        runnerPool.shutdownNow();
        reaper.shutdownNow();
    }

    private static final class SandboxRun {
        final String runId;
        final String ownerEmail;
        final int hostPort;
        final String entryService;
        final List<String> services;
        final int totalRequests;
        final Instant startedAt = Instant.now();
        final Instant expiresAt = startedAt.plusSeconds(SANDBOX_TTL_SECONDS);

        volatile String state = "INITIALIZING";
        volatile String message = "Preparing sandbox...";
        volatile boolean cancelled = false;
        volatile boolean cleanedUp = false;
        volatile Path workDir;

        final AtomicInteger completed = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final List<Long> latenciesMs = new CopyOnWriteArrayList<>();
        final Map<String, Integer> statusCodes = new ConcurrentHashMap<>();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final Map<String, List<String>> cachedServiceLogs = new ConcurrentHashMap<>();

        SandboxRun(String runId, String ownerEmail, int hostPort, String entryService, List<String> services, int totalRequests) {
            this.runId = runId;
            this.ownerEmail = ownerEmail;
            this.hostPort = hostPort;
            this.entryService = entryService;
            this.services = services;
            this.totalRequests = totalRequests;
        }

        boolean isActive() {
            return !cleanedUp && ("INITIALIZING".equals(state) || "STARTING".equals(state)
                    || "HEALTH_CHECK".equals(state) || "LOAD_TESTING".equals(state));
        }

        void appendLog(String line) {
            logs.add(line);
            while (logs.size() > MAX_LOGS) {
                logs.remove(0);
            }
        }

        SandboxStatusResponse toResponse() {
            List<Long> sorted = new ArrayList<>(latenciesMs);
            Collections.sort(sorted);
            long min = sorted.isEmpty() ? 0 : sorted.get(0);
            long max = sorted.isEmpty() ? 0 : sorted.get(sorted.size() - 1);
            long avg = sorted.isEmpty() ? 0 : Math.round(sorted.stream().mapToLong(Long::longValue).average().orElse(0));
            long p95 = percentile(sorted, 95);
            long p99 = percentile(sorted, 99);

            return new SandboxStatusResponse(
                    runId,
                    state,
                    message,
                    hostPort,
                    entryService,
                    totalRequests,
                    completed.get(),
                    failed.get(),
                    min,
                    avg,
                    p95,
                    p99,
                    max,
                    Map.copyOf(statusCodes),
                    services,
                    List.copyOf(logs),
                    startedAt,
                    expiresAt
            );
        }

        private static long percentile(List<Long> sorted, int p) {
            if (sorted.isEmpty()) return 0;
            int idx = (int) Math.ceil((p / 100.0) * sorted.size()) - 1;
            return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
        }
    }
}
