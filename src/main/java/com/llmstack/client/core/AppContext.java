package com.llmstack.client.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.llmstack.client.api.GatewayClient;
import com.llmstack.client.backend.ProcessManager;
import com.llmstack.client.config.ConfigManager;
import com.llmstack.client.eval.EvalService;
import com.llmstack.client.kb.KnowledgeService;
import com.llmstack.client.util.Json;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 应用上下文：路径、配置、进程管理、网关客户端、知识库服务。
 * 不依赖 JavaFX，便于单独做后端冒烟测试。
 */
public final class AppContext {
    public final Path workDir;
    public final Path backendRoot;
    public final Path backendDir;
    public final Path bridgeScript;
    public final Path pythonExe; // 可能为 null
    public final ClientSettings settings;
    public final SettingsStore settingsStore;
    public final ConfigManager configManager;
    public final ProcessManager processManager;
    public final KnowledgeService knowledge;
    public final EvalService eval;

    private final ScheduledExecutorService scheduler;
    private volatile GatewayClient gatewayClient;

    /** 四个本地模拟模型的默认参数，与 llmstack 的 mock_llm.py 对齐 */
    public static final Map<String, String> MOCK_MODELS = new LinkedHashMap<>();
    public static final Map<String, String> MOCK_URLS = new LinkedHashMap<>();
    public static final Map<String, Integer> MOCK_PORTS = new LinkedHashMap<>();

    static {
        MOCK_MODELS.put("fast", "qwen2.5-turbo");
        MOCK_MODELS.put("coder", "deepseek-coder");
        MOCK_MODELS.put("reasoner", "qwen3-r1");
        MOCK_MODELS.put("longctx", "glm-4-long");
        MOCK_PORTS.put("fast", 9001);
        MOCK_PORTS.put("coder", 9002);
        MOCK_PORTS.put("reasoner", 9003);
        MOCK_PORTS.put("longctx", 9004);
        MOCK_URLS.put("fast", "http://127.0.0.1:9001/v1");
        MOCK_URLS.put("coder", "http://127.0.0.1:9002/v1");
        MOCK_URLS.put("reasoner", "http://127.0.0.1:9003/v1");
        MOCK_URLS.put("longctx", "http://127.0.0.1:9004/v1");
    }

    private AppContext(Path workDir, Path backendRoot, Path backendDir, Path bridgeScript, Path pythonExe,
                       ClientSettings settings, SettingsStore settingsStore, ConfigManager configManager,
                       ProcessManager processManager, KnowledgeService knowledge, EvalService eval,
                       ScheduledExecutorService scheduler) {
        this.workDir = workDir;
        this.backendRoot = backendRoot;
        this.backendDir = backendDir;
        this.bridgeScript = bridgeScript;
        this.pythonExe = pythonExe;
        this.settings = settings;
        this.settingsStore = settingsStore;
        this.configManager = configManager;
        this.processManager = processManager;
        this.knowledge = knowledge;
        this.eval = eval;
        this.scheduler = scheduler;
    }

    public static AppContext bootstrap() throws Exception {
        Path workDir = resolveWorkDir();
        Files.createDirectories(workDir);
        for (String d : List.of("config", "kb", "logs", "docs")) {
            Files.createDirectories(workDir.resolve(d));
        }

        ResourceExtractor.extractBackend(com.llmstack.client.Launcher.class, workDir);

        Path backendRoot = workDir.resolve("backend");
        Path backendDir = backendRoot.resolve("llmstack");
        Path bridge = backendRoot.resolve("bridge").resolve("kb_bridge.py");
        Path appHome = resolveAppHome();
        Path python = PythonLocator.locate(appHome, workDir);

        SettingsStore store = new SettingsStore(workDir.resolve("config").resolve("client.json"));
        ClientSettings settings = store.load();

        Path configPath = workDir.resolve("config").resolve("models.json");
        if (!Files.exists(configPath)) {
            seedConfig(backendDir.resolve("config").resolve("models.json"), configPath);
        }
        ConfigManager cm = new ConfigManager(configPath);

        KnowledgeService knowledge = new KnowledgeService(python, bridge, backendDir,
                workDir.resolve("kb").resolve("kb.db"));
        EvalService eval = new EvalService(python, backendDir);
        ProcessManager pm = new ProcessManager(workDir, backendDir, python, cm);

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "llmstack-scheduler");
            t.setDaemon(true);
            return t;
        });

        AppContext ctx = new AppContext(workDir, backendRoot, backendDir, bridge, python,
                settings, store, cm, pm, knowledge, eval, scheduler);
        ctx.refreshGatewayClient();
        return ctx;
    }

    public GatewayClient gatewayClient() {
        return gatewayClient;
    }

    public void refreshGatewayClient() {
        int port = configManager.get().listen.port;
        if (port < 1 || port > 65535) {
            port = 8080;
        }
        String base = "http://127.0.0.1:" + port;
        InetSocketAddress proxy = null;
        if ("http".equalsIgnoreCase(settings.proxyType)) {
            proxy = parseHostPort(settings.proxyAddress);
        }
        gatewayClient = new GatewayClient(base, configManager.get().api_key, proxy);
    }

    private static InetSocketAddress parseHostPort(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        int idx = t.lastIndexOf(':');
        if (idx <= 0 || idx == t.length() - 1) {
            return null;
        }
        try {
            String host = t.substring(0, idx).trim();
            int port = Integer.parseInt(t.substring(idx + 1).trim());
            return new InetSocketAddress(host, port);
        } catch (Exception e) {
            return null;
        }
    }

    public void shutdown() {
        try {
            processManager.shutdown();
        } catch (Exception ignored) {
        }
        try {
            knowledge.close();
        } catch (Exception ignored) {
        }
        scheduler.shutdownNow();
    }

    // ------------------------------------------------------------------ 路径

    public static Path resolveWorkDir() {
        String p = firstNonBlank(System.getProperty("llmstack.workDir"), System.getenv("LLMSTACK_WORKDIR"));
        if (p != null) {
            return Path.of(p).toAbsolutePath();
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                return Path.of(appData, "LLMStack");
            }
            return Path.of(System.getProperty("user.home"), "LLMStack");
        }
        if (os.contains("mac")) {
            return Path.of(System.getProperty("user.home"), "Library", "Application Support", "LLMStack");
        }
        return Path.of(System.getProperty("user.home"), ".local", "share", "LLMStack");
    }

    public static Path resolveAppHome() {
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            Path exe = Path.of(appPath);
            if (exe.getParent() != null) {
                return exe.getParent();
            }
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        if (b != null && !b.isBlank()) {
            return b;
        }
        return null;
    }

    // ------------------------------------------------------------------ 配置种子

    /**
     * 首次运行时从随包默认配置生成 models.json。
     * 默认配置里的上游是 LLM_HOST_* 占位主机，这里改写为本地模拟模型地址，
     * 这样"启动所有"后即可端到端工作；用户可在"模型管理"里改成真实内网上游。
     */
    private static void seedConfig(Path seedFile, Path targetFile) throws IOException {
        if (!Files.exists(seedFile)) {
            // 没有种子时写一个最小可用默认配置
            ObjectNode root = Json.MAPPER.createObjectNode();
            root.putObject("listen").put("host", "127.0.0.1").put("port", 8080);
            root.put("api_key", "");
            ObjectNode ups = root.putObject("upstreams");
            for (var e : MOCK_MODELS.entrySet()) {
                ObjectNode up = ups.putObject(e.getKey());
                up.putArray("base_urls").add(MOCK_URLS.get(e.getKey()));
                up.put("api_key", "local");
                up.put("model", e.getValue());
            }
            ObjectNode aliases = root.putObject("aliases");
            for (String k : MOCK_MODELS.keySet()) {
                aliases.put(k, k);
            }
            aliases.put("auto", "auto");
            root.putArray("rules");
            root.put("default_alias", "fast");
            root.putObject("timeouts").put("connect", 5).put("read", 600);
            root.put("stats_db", "stats.db");
            Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(targetFile.toFile(), root);
            return;
        }

        JsonNode node = Json.MAPPER.readTree(seedFile.toFile());
        ObjectNode root;
        if (node instanceof ObjectNode on) {
            root = on.deepCopy();
        } else {
            throw new IOException("默认 models.json 格式异常");
        }

        // 种子配置默认只绑本机，避免空 api_key 时内网裸奔
        if (root.get("listen") instanceof ObjectNode listen) {
            listen.put("host", "127.0.0.1");
        }
        JsonNode upsNode = root.get("upstreams");
        if (upsNode instanceof ObjectNode ups) {
            for (var e : MOCK_MODELS.entrySet()) {
                String name = e.getKey();
                JsonNode upNode = ups.get(name);
                if (upNode instanceof ObjectNode up) {
                    ArrayNode arr = up.putArray("base_urls");
                    arr.add(MOCK_URLS.get(name));
                    up.put("api_key", "local");
                    up.put("model", e.getValue());
                }
            }
        }

        Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(targetFile.toFile(), root);
    }
}
