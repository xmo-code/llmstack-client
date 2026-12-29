package com.llmstack.client.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.llmstack.client.config.ConfigManager;
import com.llmstack.client.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 托管后端进程：模型网关 + 4 个本地模拟模型。
 * 纯 Java（不依赖 JavaFX），状态变化通过 Runnable 监听通知调用方。
 */
public class ProcessManager {
    public enum Status { STOPPED, STARTING, RUNNING, STOPPING, ERROR }

    public enum Kind { GATEWAY, MOCK }

    public static final class Service {
        public final String id;
        public final String name;
        public final Kind kind;
        public final String model;     // MOCK 对应的模型名；GATEWAY 为 null
        public final double latency;
        public final double speed;
        public volatile int port;
        public volatile Status status = Status.STOPPED;
        public volatile long pid = -1;
        public volatile String detail = "";
        public volatile boolean healthy = false;
        volatile long startedAt = 0;

        volatile Process process;
        volatile boolean stopping = false;
        // 停止原因（如健康检查超时）：退出回调优先保留它，不被"进程退出 code="覆盖
        volatile String stopReason = "";

        Service(String id, String name, Kind kind, String model, double latency, double speed, int port) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.model = model;
            this.latency = latency;
            this.speed = speed;
            this.port = port;
        }
    }

    private final Path workDir;
    private final Path backendDir;
    private final Path pythonExe;
    private final ConfigManager configManager;

    private final Map<String, Service> services = new LinkedHashMap<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final HttpClient http;
    private final ScheduledExecutorService scheduler;

    public ProcessManager(Path workDir, Path backendDir, Path pythonExe, ConfigManager configManager) {
        this.workDir = workDir;
        this.backendDir = backendDir;
        this.pythonExe = pythonExe;
        this.configManager = configManager;

        Service gw = new Service("gateway", "模型网关", Kind.GATEWAY, null, 0, 0,
                configManager.get().listen.port);
        services.put(gw.id, gw);

        services.put("mock-fast", new Service("mock-fast", "Fast 快速模型", Kind.MOCK,
                "qwen2.5-turbo", 0.1, 80, 9001));
        services.put("mock-coder", new Service("mock-coder", "Coder 代码模型", Kind.MOCK,
                "deepseek-coder", 0.4, 40, 9002));
        services.put("mock-reasoner", new Service("mock-reasoner", "Reasoner 推理模型", Kind.MOCK,
                "qwen3-r1", 0.8, 25, 9003));
        services.put("mock-longctx", new Service("mock-longctx", "LongCtx 长上下文", Kind.MOCK,
                "glm-4-long", 0.3, 50, 9004));

        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "llmstack-proc-monitor");
            t.setDaemon(true);
            return t;
        });
        this.scheduler.scheduleWithFixedDelay(this::pollHealth, 0, 800, TimeUnit.MILLISECONDS);
    }

    public Collection<Service> services() {
        return services.values();
    }

    public Service get(String id) {
        return services.get(id);
    }

    public void syncFromConfig() {
        Service gw = services.get("gateway");
        if (gw != null) {
            gw.port = configManager.get().listen.port;
            fire();
        }
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    private void fire() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 启动 / 停止

    public void startAll() {
        List<Service> order = new ArrayList<>();
        for (Service s : services.values()) {
            if (s.kind == Kind.MOCK) {
                order.add(s);
            }
        }
        for (Service s : services.values()) {
            if (s.kind == Kind.GATEWAY) {
                order.add(s);
            }
        }
        for (Service s : order) {
            start(s.id);
        }
    }

    public void stopAll() {
        for (Service s : services.values()) {
            stop(s.id);
        }
    }

    public void start(String id) {
        Service s = services.get(id);
        if (s == null) {
            return;
        }
        // 整个启动临界区加锁：连点 / startAll 与单点并发不会拉起两个进程
        synchronized (this) {
            if (s.status == Status.RUNNING || s.status == Status.STARTING
                    || s.status == Status.STOPPING) {
                return;
            }
            if (pythonExe == null) {
                s.status = Status.ERROR;
                s.detail = "未找到 Python 解释器";
                fire();
                return;
            }
            try {
                List<String> cmd = buildCommand(s);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(workDir.toFile());
                pb.redirectErrorStream(true);
                Path log = workDir.resolve("logs").resolve(s.id + ".log");
                Files.createDirectories(log.getParent());
                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
                Map<String, String> env = pb.environment();
                env.put("PYTHONIOENCODING", "utf-8");
                env.put("PYTHONUTF8", "1");
                env.put("PYTHONUNBUFFERED", "1");

                Process p = pb.start();
                s.process = p;
                s.pid = p.pid();
                s.status = Status.STARTING;
                s.detail = "";
                s.healthy = false;
                s.stopping = false;
                s.stopReason = "";
                s.startedAt = System.currentTimeMillis();

                p.onExit().thenAccept(proc -> {
                    synchronized (this) {
                        if (s.process != proc) {
                            return;
                        }
                        s.process = null;
                        s.pid = -1;
                        s.healthy = false;
                        if (!s.stopReason.isEmpty()) {
                            // 健康检查超时等主动销毁：保留原因，不被退出码覆盖
                            s.status = Status.ERROR;
                            s.detail = s.stopReason;
                        } else if (!s.stopping) {
                            s.status = Status.ERROR;
                            s.detail = "进程退出 code=" + proc.exitValue();
                        } else {
                            s.status = Status.STOPPED;
                            s.detail = "";
                        }
                        s.stopping = false;
                        s.stopReason = "";
                    }
                    fire();
                });

                fire();
            } catch (Exception e) {
                s.status = Status.ERROR;
                s.detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                fire();
            }
        }
    }

    public void stop(String id) {
        Service s = services.get(id);
        if (s == null) {
            return;
        }
        Process p;
        synchronized (this) {
            p = s.process;
            if (p == null || !p.isAlive()) {
                s.process = null;
                s.stopping = false;
                s.status = Status.STOPPED;
                s.pid = -1;
                s.healthy = false;
                s.detail = "";
                fire();
                return;
            }
            // STOPPING：进程真正退出前禁止 start，避免撞端口；退出回调切到 STOPPED
            s.stopping = true;
            s.stopReason = "";
            s.status = Status.STOPPING;
            s.healthy = false;
            s.detail = "";
        }
        fire();
        p.destroy();
        Thread.ofVirtual().name("proc-stop-" + id).start(() -> {
            try {
                if (!p.waitFor(3, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        });
    }

    public void shutdown() {
        stopAll();
        scheduler.shutdownNow();
    }

    // ------------------------------------------------------------------ 内部

    private List<String> buildCommand(Service s) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(pythonExe.toString());
        cmd.add("-u");
        if (s.kind == Kind.GATEWAY) {
            Path runtime = writeRuntimeConfig();
            cmd.add(backendDir.resolve("gateway").resolve("gateway.py").toString());
            cmd.add("--config");
            cmd.add(runtime.toString());
        } else {
            cmd.add(backendDir.resolve("bench").resolve("mock_llm.py").toString());
            cmd.add("--name");
            cmd.add(s.model);
            cmd.add("--latency");
            cmd.add(String.valueOf(s.latency));
            cmd.add("--speed");
            cmd.add(String.valueOf(s.speed));
            cmd.add("--port");
            cmd.add(String.valueOf(s.port));
        }
        return cmd;
    }

    /**
     * 生成网关运行配置：复制 models.json，并把 stats_db 改为工作目录绝对路径。
     */
    private Path writeRuntimeConfig() throws IOException {
        Path src = configManager.path();
        ObjectNode root;
        if (Files.exists(src)) {
            JsonNode n = Json.MAPPER.readTree(src.toFile());
            if (n instanceof ObjectNode on) {
                root = on.deepCopy();
            } else {
                throw new IOException("models.json 格式错误");
            }
        } else {
            root = Json.MAPPER.valueToTree(configManager.get());
        }
        root.put("stats_db", workDir.resolve("stats.db").toString());
        Path out = workDir.resolve("config").resolve("runtime.json");
        Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), root);
        return out;
    }

    private void pollHealth() {
        for (Service s : services.values()) {
            Process p = s.process;
            if (s.status != Status.STARTING || p == null || !p.isAlive()) {
                continue;
            }
            // 防止进程存活但端口一直不可用而长期停留在"启动中"
            if (System.currentTimeMillis() - s.startedAt > 20000) {
                synchronized (this) {
                    if (s.status == Status.STARTING && s.process == p) {
                        s.status = Status.ERROR;
                        s.detail = "健康检查超时";
                        // 销毁前先记停止原因，退出回调保留这个提示
                        s.stopReason = "健康检查超时";
                        s.healthy = false;
                    } else {
                        continue;
                    }
                }
                p.destroy();
                fire();
                continue;
            }
            String path = s.kind == Kind.GATEWAY ? "/health" : "/v1/models";
            try {
                HttpRequest req = HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + s.port + path))
                        .timeout(Duration.ofMillis(600))
                        .GET()
                        .build();
                http.sendAsync(req, HttpResponse.BodyHandlers.discarding())
                        .orTimeout(900, TimeUnit.MILLISECONDS)
                        .whenComplete((resp, err) -> {
                            if (err == null && resp != null && resp.statusCode() == 200) {
                                boolean changed = false;
                                synchronized (this) {
                                    if (s.status == Status.STARTING && s.process == p && p.isAlive()) {
                                        s.status = Status.RUNNING;
                                        s.healthy = true;
                                        s.detail = "";
                                        changed = true;
                                    }
                                }
                                if (changed) {
                                    fire();
                                }
                            }
                        });
            } catch (Exception ignored) {
            }
        }
    }
}
