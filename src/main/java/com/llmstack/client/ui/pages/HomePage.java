package com.llmstack.client.ui.pages;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.llmstack.client.config.ModelsConfig;
import com.llmstack.client.eval.EvalService;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.ToastHost;
import com.llmstack.client.ui.Ui;
import com.llmstack.client.util.Json;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台：核心三步单页。
 * ① 填一个上游 API + key，拉取/手填模型名多选；
 * ② 一键评测，表格看各维度分数；
 * ③ 按评测结果自动规划路由（fast/coder/reasoner/longctx），应用并重启网关，
 *    或导出 opencode 配置。opencode 连 corp/auto 即自动路由。
 */
public class HomePage extends ScrollPane {
    private final MainWindow win;

    private final TextField urlField = new TextField();
    private final PasswordField keyField = new PasswordField();
    private final TextField manualField = new TextField();
    private final FlowPane modelChips = new FlowPane(8, 8);
    private final Map<String, CheckBox> modelChecks = new LinkedHashMap<>();

    private final Button evalBtn = new Button("一键评测全部");
    private final ProgressBar evalBar = new ProgressBar(0);
    private final Label evalStatus = Ui.label("尚未评测", "small-muted");
    private final VBox evalTable = new VBox(4);
    private EvalService.EvalHandle evalHandle;
    private int evalTotal = 0;

    private final VBox routeCards = new VBox(8);
    /** 角色 -> 选中的上游模型名（评测后由 recommendations 填充，可手动改）。 */
    private final Map<String, String> roleModel = new LinkedHashMap<>();
    private final Map<String, String> roleReason = new LinkedHashMap<>();

    private static final String[] ROLE_KEYS = {"fast", "coder", "reasoner", "longctx"};
    private static final String[] ROLE_NAMES = {"路由闲聊 corp/fast", "主力编码 corp/coder",
            "架构推理 corp/reasoner", "长上下文 corp/longctx"};
    private static final String[] DIMS = {"logic", "math", "code", "instruction", "chinese", "longctx"};
    private static final String[] DIM_NAMES = {"逻辑", "数学", "代码", "指令", "中文", "长上下文"};

    public HomePage(MainWindow win) {
        this.win = win;
        setFitToWidth(true);
        getStyleClass().add("page-scroll");

        VBox root = new VBox(16);
        root.setPadding(new Insets(20));
        root.getChildren().addAll(stepUpstream(), stepEval(), stepRoute());
        setContent(root);

        prefillFromConfig();
        renderRouteCards();
    }

    // ------------------------------------------------------------------ ① 上游

    private VBox stepUpstream() {
        urlField.setPromptText("https://api.example.com/v1");
        keyField.setPromptText("sk-…");
        manualField.setPromptText("手动添加模型名，回车确认");
        HBox.setHgrow(urlField, Priority.ALWAYS);
        HBox.setHgrow(keyField, Priority.ALWAYS);

        Button fetch = new Button("拉取模型");
        fetch.getStyleClass().add("btn-primary");
        fetch.setOnAction(e -> fetchModels(fetch));
        manualField.setOnAction(e -> {
            String name = manualField.getText().trim();
            if (!name.isEmpty()) {
                addModelChip(name, true);
                manualField.clear();
            }
        });

        HBox row = new HBox(10, urlField, keyField, fetch);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox manual = new HBox(10, manualField);
        HBox.setHgrow(manualField, Priority.ALWAYS);

        return card("① 上游 API", "填一个 OpenAI 兼容接口和 key，拉取模型后勾选要用的。",
                row, modelChips, manual);
    }

    private void prefillFromConfig() {
        ModelsConfig cfg = win.ctx.configManager.get();
        // 优先用已保存的单上游信息：取第一个上游的地址/key，模型名全部列出并勾选
        for (ModelsConfig.Upstream up : cfg.upstreams.values()) {
            if (urlField.getText().isBlank() && !up.base_urls.isEmpty()) {
                urlField.setText(up.base_urls.get(0));
                keyField.setText(up.api_key);
            }
            if (!up.model.isBlank()) {
                addModelChip(up.model, true);
            }
        }
    }

    private void addModelChip(String name, boolean checked) {
        if (modelChecks.containsKey(name)) {
            modelChecks.get(name).setSelected(checked);
            return;
        }
        CheckBox cb = new CheckBox(name);
        cb.setSelected(checked);
        cb.getStyleClass().add("model-chip");
        modelChecks.put(name, cb);
        modelChips.getChildren().add(cb);
    }

    private List<String> selectedModels() {
        List<String> out = new ArrayList<>();
        modelChecks.forEach((name, cb) -> {
            if (cb.isSelected()) out.add(name);
        });
        return out;
    }

    private void fetchModels(Button fetch) {
        String base = urlField.getText().trim().replaceAll("/+$", "");
        if (base.isEmpty()) {
            win.toast("先填上游 API 地址", ToastHost.Kind.ERROR);
            return;
        }
        fetch.setDisable(true);
        fetch.setText("拉取中…");
        Thread.ofVirtual().name("fetch-models").start(() -> {
            try {
                HttpClient http = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10)).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/models"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bearer " + keyField.getText().trim())
                        .GET().build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    throw new IllegalStateException("上游返回 " + resp.statusCode());
                }
                JsonNode data = Json.MAPPER.readTree(resp.body()).path("data");
                List<String> names = new ArrayList<>();
                if (data.isArray()) {
                    for (JsonNode m : data) {
                        String id = m.path("id").asText("");
                        if (!id.isBlank()) names.add(id);
                    }
                }
                Platform.runLater(() -> {
                    names.forEach(n -> addModelChip(n, true));
                    win.toast("拉到 " + names.size() + " 个模型", ToastHost.Kind.SUCCESS);
                });
            } catch (Exception e) {
                Platform.runLater(() -> win.toast("拉取失败: " + e.getMessage(), ToastHost.Kind.ERROR));
            } finally {
                Platform.runLater(() -> {
                    fetch.setDisable(false);
                    fetch.setText("拉取模型");
                });
            }
        });
    }

    /** 把勾选模型写成上游（每个模型一个 upstream）并保存配置；返回模型名列表。 */
    private List<String> applyUpstreams() {
        List<String> models = selectedModels();
        String base = urlField.getText().trim().replaceAll("/+$", "");
        String key = keyField.getText().trim();
        ModelsConfig cfg = win.ctx.configManager.get();
        cfg.upstreams.clear();
        for (String m : models) {
            ModelsConfig.Upstream up = new ModelsConfig.Upstream();
            up.base_urls = new ArrayList<>(List.of(base));
            up.api_key = key;
            up.model = m;
            cfg.upstreams.put(m, up);
        }
        // 别名先指向角色规划（没有规划时全部指第一个模型），auto 固定保留
        cfg.aliases.clear();
        for (String role : ROLE_KEYS) {
            String target = roleModel.getOrDefault(role, models.isEmpty() ? "" : models.get(0));
            if (!target.isBlank()) cfg.aliases.put(role, target);
        }
        cfg.aliases.put("auto", "auto");
        cfg.default_alias = "fast";
        cfg.rules = defaultRules();
        win.ctx.configManager.save();
        return models;
    }

    private List<ModelsConfig.RouteRule> defaultRules() {
        List<ModelsConfig.RouteRule> rules = new ArrayList<>();
        rules.add(rule("reasoner", "架构", "设计方案", "原理", "为什么", "证明", "推导", "疑难"));
        rules.add(rule("coder", "代码", "函数", "bug", "修复", "重构", "实现", "报错", "接口",
                "python", "java", "sql", "rust", "go "));
        rules.add(rule("longctx", "文档", "总结", "长文", "报告", "阅读"));
        return rules;
    }

    private ModelsConfig.RouteRule rule(String alias, String... patterns) {
        ModelsConfig.RouteRule r = new ModelsConfig.RouteRule();
        r.alias = alias;
        r.patterns = new ArrayList<>(List.of(patterns));
        return r;
    }

    // ------------------------------------------------------------------ ② 评测

    private VBox stepEval() {
        evalBtn.getStyleClass().add("btn-primary");
        evalBtn.setOnAction(e -> startEval());
        evalBar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(evalBar, Priority.ALWAYS);
        HBox row = new HBox(10, evalBtn, evalBar, evalStatus);
        row.setAlignment(Pos.CENTER_LEFT);
        evalTable.getChildren().add(Ui.label("评测后这里出分数表", "small-muted"));
        return card("② 自动评测", "同一套题跑全部勾选模型，看谁适合干什么。评测直连上游，不用先开网关。",
                row, evalTable);
    }

    private void startEval() {
        List<String> models = selectedModels();
        if (models.isEmpty()) {
            win.toast("先勾选至少一个模型", ToastHost.Kind.ERROR);
            return;
        }
        String base = urlField.getText().trim().replaceAll("/+$", "");
        evalBtn.setDisable(true);
        evalBar.setProgress(0);
        evalStatus.setText("评测中…");
        String report = win.ctx.workDir.resolve("eval")
                .resolve("eval-" + System.currentTimeMillis() + ".md").toString();
        evalHandle = win.ctx.eval.start(base, keyField.getText().trim(), models,
                List.of(DIMS), true, 90, 512, report,
                j -> Platform.runLater(() -> onEvalEvent(j)),
                err -> Platform.runLater(() -> {
                    evalStatus.setText("评测失败: " + err.getMessage());
                    evalBtn.setDisable(false);
                }),
                code -> Platform.runLater(() -> evalBtn.setDisable(false)));
    }

    private void onEvalEvent(JsonNode j) {
        switch (j.path("type").asText("")) {
            case "plan" -> evalTotal = j.path("questions").asInt(0);
            case "progress" -> {
                int done = j.path("done").asInt(0);
                if (evalTotal > 0) evalBar.setProgress(done / (double) evalTotal);
                evalStatus.setText(done + " / " + evalTotal + " · " + j.path("model").asText(""));
            }
            case "summary" -> {
                evalBar.setProgress(1);
                evalStatus.setText("评测完成");
                renderEvalTable(j);
                applyRecommendations(j);
            }
            case "error" -> evalStatus.setText("评测失败: " + j.path("message").asText(""));
            default -> {
            }
        }
    }

    private void renderEvalTable(JsonNode summary) {
        GridPane grid = new GridPane();
        grid.setHgap(18);
        grid.setVgap(6);
        String[] heads = new String[DIM_NAMES.length + 3];
        heads[0] = "模型";
        System.arraycopy(DIM_NAMES, 0, heads, 1, DIM_NAMES.length);
        heads[heads.length - 2] = "TTFT";
        heads[heads.length - 1] = "综合";
        for (int i = 0; i < heads.length; i++) {
            grid.add(Ui.label(heads[i], "th"), i, 0);
        }
        int row = 1;
        for (JsonNode m : summary.path("models")) {
            grid.add(Ui.label(m.path("model").asText(""), "td-mono"), 0, row);
            for (int i = 0; i < DIMS.length; i++) {
                JsonNode v = m.path("dimensions").path(DIMS[i]).path("score");
                grid.add(Ui.label(v.isNumber() ? String.format("%.0f", v.asDouble()) : "—", "td-num"),
                        i + 1, row);
            }
            JsonNode ttft = m.path("avg_ttft_ms");
            grid.add(Ui.label(ttft.isNumber() ? String.format("%.0fms", ttft.asDouble()) : "—", "td-num"),
                    DIMS.length + 1, row);
            grid.add(Ui.label(String.format("%.1f", m.path("overall").asDouble(0)), "td-num"),
                    DIMS.length + 2, row);
            row++;
        }
        evalTable.getChildren().setAll(grid);
    }

    /** eval.py 的 recommendations 键是 router/coder/reasoner/longctx，映射到角色别名。 */
    private void applyRecommendations(JsonNode summary) {
        JsonNode recs = summary.path("recommendations");
        Map<String, String> keyMap = Map.of(
                "fast", "router", "coder", "coder", "reasoner", "reasoner", "longctx", "longctx");
        for (String role : ROLE_KEYS) {
            JsonNode r = recs.path(keyMap.get(role));
            String model = r.path("model").asText("");
            if (!model.isBlank()) {
                roleModel.put(role, model);
                roleReason.put(role, r.path("reason").asText(""));
            }
        }
        renderRouteCards();
        win.toast("已按评测结果规划路由，确认后点「应用路由」", ToastHost.Kind.SUCCESS);
    }

    // ------------------------------------------------------------------ ③ 路由

    private VBox stepRoute() {
        Button apply = new Button("应用路由并重启网关");
        apply.getStyleClass().add("btn-primary");
        apply.setOnAction(e -> {
            if (selectedModels().isEmpty()) {
                win.toast("先勾选模型", ToastHost.Kind.ERROR);
                return;
            }
            applyUpstreams();
            win.ctx.refreshGatewayClient();
            win.ctx.processManager.stop("gateway");
            // 等 STOPPING 走完再启动，避免撞端口
            Thread.ofVirtual().start(() -> {
                for (int i = 0; i < 50; i++) {
                    var gw = win.ctx.processManager.get("gateway");
                    if (gw == null || gw.status == com.llmstack.client.backend.ProcessManager.Status.STOPPED
                            || gw.status == com.llmstack.client.backend.ProcessManager.Status.ERROR) {
                        break;
                    }
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                win.ctx.processManager.start("gateway");
            });
            win.toast("路由已应用，网关重启中。opencode 连 corp/auto 即可", ToastHost.Kind.SUCCESS);
        });
        Button export = new Button("导出 opencode 配置");
        export.setOnAction(e -> exportOpencode());
        HBox row = new HBox(10, apply, export);
        return card("③ 自动路由", "opencode 里选 corp/auto，网关按长度/工具调用/关键词自动分发；"
                + "也可以直接选 corp/coder 等别名。", routeCards, row);
    }

    private void renderRouteCards() {
        routeCards.getChildren().clear();
        FlowPane flow = new FlowPane(12, 12);
        List<String> models = selectedModels();
        for (int i = 0; i < ROLE_KEYS.length; i++) {
            String role = ROLE_KEYS[i];
            String model = roleModel.getOrDefault(role,
                    models.isEmpty() ? "（待评测）" : models.get(0));
            VBox c = new VBox(4,
                    Ui.label(ROLE_NAMES[i], "small-muted"),
                    Ui.label(model, "route-model"),
                    Ui.label(roleReason.getOrDefault(role, ""), "small-muted"));
            c.getStyleClass().add("route-card");
            c.setMinWidth(200);
            flow.getChildren().add(c);
        }
        routeCards.getChildren().add(flow);
    }

    private void exportOpencode() {
        FileChooser fc = new FileChooser();
        fc.setTitle("导出 opencode 配置");
        fc.setInitialFileName("opencode.json");
        File f = fc.showSaveDialog(getScene().getWindow());
        if (f == null) return;
        try {
            int port = win.ctx.configManager.get().listen.port;
            ObjectNode root = Json.MAPPER.createObjectNode();
            root.put("$schema", "https://opencode.ai/config.json");
            root.put("model", "corp/auto");
            ObjectNode corp = root.putObject("provider").putObject("corp");
            corp.put("npm", "@ai-sdk/openai-compatible");
            corp.put("name", "LLMStack 网关");
            corp.putObject("options")
                    .put("baseURL", "http://127.0.0.1:" + port + "/v1")
                    .put("apiKey", "{env:CORP_API_KEY}");
            ObjectNode models = corp.putObject("models");
            for (int i = 0; i < ROLE_KEYS.length; i++) {
                models.putObject(ROLE_KEYS[i]).put("name",
                        ROLE_NAMES[i] + " → " + roleModel.getOrDefault(ROLE_KEYS[i], ""));
            }
            models.putObject("auto").put("name", "自动路由");
            Files.writeString(f.toPath(),
                    Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root));
            win.toast("已导出 " + f.getName(), ToastHost.Kind.SUCCESS);
        } catch (Exception e) {
            win.toast("导出失败: " + e.getMessage(), ToastHost.Kind.ERROR);
        }
    }

    // ------------------------------------------------------------------ 通用

    private VBox card(String title, String sub, javafx.scene.Node... body) {
        VBox box = new VBox(12);
        box.getStyleClass().add("card");
        box.setPadding(new Insets(18));
        box.getChildren().addAll(Ui.label(title, "card-title"), Ui.label(sub, "small-muted"));
        box.getChildren().addAll(body);
        return box;
    }

    public void onShown() {
        renderRouteCards();
    }
}
