package com.llmstack.client.ui.pages;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.backend.ProcessManager;
import com.llmstack.client.eval.EvalService;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.ToastHost;
import com.llmstack.client.ui.Ui;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型评测：同一套题对比候选模型的 任务适配 / 智商基线 / 速度，并给出 4 个角色的选型建议。
 */
public class EvalPage extends ScrollPane {
    private static final String[][] DIMS = {
            {"logic", "逻辑推理"},
            {"math", "数学"},
            {"code", "代码"},
            {"instruction", "指令 / JSON"},
            {"chinese", "中文理解"},
            {"longctx", "长上下文"}
    };
    private static final String[] ROLE_KEYS = {"router", "coder", "reasoner", "longctx"};
    private static final String[] ROLE_NAMES = {"路由 / 闲聊", "主力编码", "架构 / 推理", "长上下文 / 文档"};
    private static final String[] COLUMNS = {"模型", "综合", "逻辑", "数学", "代码", "指令/JSON", "中文", "长上下文", "TTFT", "吞吐", "错误"};
    private static final double[] PCT = {16, 8, 8, 8, 8, 10, 8, 10, 8, 8, 8};

    private final MainWindow win;
    private final VBox root = new VBox(16);

    private final FlowPane modelChecks = new FlowPane(14, 6);
    private final Map<String, CheckBox> modelBoxes = new LinkedHashMap<>();
    private final FlowPane dimChecks = new FlowPane(14, 6);
    private final Map<String, CheckBox> dimBoxes = new LinkedHashMap<>();
    private final ComboBox<String> modeCombo = new ComboBox<>();
    private final TextField timeoutField = new TextField("90");
    private final TextField maxTokensField = new TextField("512");

    private final Button startBtn = Ui.button("开始评测", "flask", "btn-primary", "btn-sm");
    private final Button stopBtn = Ui.button("停止", null, "btn-secondary", "btn-sm");
    private final Button openReportBtn = Ui.button("打开报告目录", null, "btn-secondary", "btn-sm");

    private final ProgressBar bar = new ProgressBar(0);
    private final Label progressLabel = Ui.label("尚未开始", "updated");
    private final Label gwHint = Ui.label("", "small-muted");

    private final VBox summaryWrap = new VBox();
    private final VBox recWrap = new VBox(6);
    private final ComboBox<String> detailCombo = new ComboBox<>();
    private final VBox detailBox = new VBox(4);

    private final Map<String, List<JsonNode>> details = new LinkedHashMap<>();

    private EvalService.EvalHandle handle;
    private boolean running = false;
    private int total = 0;
    private String lastReportPath = null;

    public EvalPage(MainWindow win) {
        this.win = win;

        setFitToWidth(true);
        getStyleClass().add("page-scroll");
        root.setPadding(new Insets(16));
        root.setSpacing(16);

        for (String[] d : DIMS) {
            CheckBox cb = new CheckBox(d[1]);
            cb.setSelected(true);
            dimBoxes.put(d[0], cb);
            dimChecks.getChildren().add(cb);
        }
        dimChecks.setHgap(14);
        dimChecks.setVgap(6);
        modelChecks.setHgap(14);
        modelChecks.setVgap(6);

        modeCombo.getItems().setAll("快速（每维度少量题）", "标准（全部题）");
        modeCombo.setValue("快速（每维度少量题）");
        modeCombo.setPrefWidth(190);

        timeoutField.setPrefWidth(76);
        timeoutField.setMaxWidth(76);
        maxTokensField.setPrefWidth(76);
        maxTokensField.setMaxWidth(76);

        startBtn.setOnAction(e -> startEval());
        stopBtn.setDisable(true);
        stopBtn.setOnAction(e -> stopEval());
        openReportBtn.setOnAction(e -> Ui.openFolder(win.ctx.workDir.resolve("eval")));

        bar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(bar, Priority.ALWAYS);
        bar.setPrefHeight(8);
        bar.setMinHeight(8);
        bar.setMaxHeight(8);

        // ---- header
        Label title = Ui.label("模型评测", "page-title");
        Label sub = Ui.label("同一套题，对比候选模型：任务适配 + 智商基线 + 速度", "page-sub");
        HBox header = new HBox(12, title, sub, Ui.spacer(), openReportBtn);
        header.setAlignment(Pos.CENTER_LEFT);

        // ---- 设置卡片
        VBox cfgBody = new VBox(10);
        cfgBody.getStyleClass().add("card-body");
        cfgBody.setPadding(new Insets(16));
        cfgBody.getChildren().addAll(
                Ui.label("待测模型（走当前网关 corp/<别名>）", "form-label"),
                modelChecks,
                Ui.label("评测维度", "form-label"),
                dimChecks,
                hbox(8,
                        Ui.label("模式", "form-label"), modeCombo,
                        Ui.label("单题超时(秒)", "form-label"), timeoutField,
                        Ui.label("max_tokens", "form-label"), maxTokensField),
                wrapNote("同一套题、同一参数（temperature=0），分数仅用于同一批模型之间的相对比较。代码题会在本机临时目录执行模型生成的代码（超时 6 秒），请在内网可信环境使用。"),
                hbox(8, startBtn, stopBtn, Ui.spacer(), gwHint)
        );
        VBox cfgCard = cardShell("评测设置", null, cfgBody);

        // ---- 进度卡片
        VBox progBody = new VBox(8);
        progBody.getStyleClass().add("card-body");
        progBody.setPadding(new Insets(16));
        HBox progRow = new HBox(12, bar, progressLabel);
        progRow.setAlignment(Pos.CENTER_LEFT);
        progBody.getChildren().add(progRow);
        VBox progCard = cardShell("评测进度", null, progBody);

        // ---- 结果卡片
        summaryWrap.getChildren().add(Ui.label("尚未开始评测", "small-muted"));
        VBox resBody = new VBox(8);
        resBody.getStyleClass().add("card-body");
        resBody.setPadding(new Insets(16));
        resBody.getChildren().add(summaryWrap);
        VBox resCard = cardShell("结果总览", "同一批模型横向对比", resBody);

        // ---- 推荐卡片
        recWrap.getChildren().add(Ui.label("完成评测后给出 4 个角色的推荐模型与依据", "small-muted"));
        VBox recBody = new VBox(8);
        recBody.getStyleClass().add("card-body");
        recBody.setPadding(new Insets(16));
        recBody.getChildren().add(recWrap);
        VBox recCard = cardShell("角色推荐", "路由 / 编码 / 推理 / 长上下文", recBody);

        // ---- 明细卡片
        detailCombo.setPrefWidth(220);
        detailCombo.setOnAction(e -> {
            String m = detailCombo.getValue();
            if (m != null) {
                renderDetail(m);
            }
        });
        HBox detHead = new HBox(10,
                Ui.label("答题明细", "card-title"),
                Ui.label("每题回答与判分", "mono-sub"),
                Ui.spacer(), detailCombo);
        detHead.setAlignment(Pos.CENTER_LEFT);
        detHead.getStyleClass().add("card-head");
        detailBox.getChildren().add(Ui.label("评测开始后可选模型查看每题结果", "small-muted"));
        VBox detBody = new VBox(6);
        detBody.getStyleClass().add("card-body");
        detBody.setPadding(new Insets(16));
        detBody.getChildren().add(detailBox);
        VBox detCard = new VBox(detHead, detBody);
        detCard.getStyleClass().add("card");

        root.getChildren().addAll(header, cfgCard, progCard, resCard, recCard, detCard);
        setContent(root);

        refreshModels();
        updateGwHint();
    }

    // ------------------------------------------------------------------ 小工具

    private static HBox hbox(double spacing, Node... nodes) {
        HBox h = new HBox(spacing, nodes);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private static Label wrapNote(String text) {
        Label l = Ui.label(text, "small-muted");
        l.setWrapText(true);
        l.setMaxWidth(Double.MAX_VALUE);
        return l;
    }

    private static VBox cardShell(String title, String subtitle, VBox body) {
        HBox head = new HBox(10, Ui.label(title, "card-title"));
        if (subtitle != null) {
            head.getChildren().add(Ui.label(subtitle, "mono-sub"));
        }
        head.setAlignment(Pos.CENTER_LEFT);
        head.getStyleClass().add("card-head");
        VBox card = new VBox(head, body);
        card.getStyleClass().add("card");
        return card;
    }

    private static GridPane grid(double... pct) {
        GridPane g = new GridPane();
        for (double p : pct) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(p);
            g.getColumnConstraints().add(cc);
        }
        return g;
    }

    private static int parseInt(String s, int def, int min, int max) {
        try {
            int v = Integer.parseInt((s == null ? "" : s).trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }

    private static String fmtNum(JsonNode n, String fmt) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return "—";
        }
        if (fmt.contains("%d")) {
            return String.format(fmt, n.asLong());
        }
        return String.format(fmt, n.asDouble());
    }

    // ------------------------------------------------------------------ 刷新模型列表

    public void onShown() {
        refreshModels();
        updateGwHint();
    }

    private void updateGwHint() {
        gwHint.setText("网关 " + win.ctx.gatewayClient().baseUrl() + "/v1");
    }

    private void refreshModels() {
        Map<String, Boolean> prev = new LinkedHashMap<>();
        modelBoxes.forEach((k, cb) -> prev.put(k, cb.isSelected()));
        modelBoxes.clear();
        modelChecks.getChildren().clear();
        for (String alias : win.ctx.configManager.get().aliases.keySet()) {
            if ("auto".equals(alias)) {
                continue;
            }
            CheckBox cb = new CheckBox("corp/" + alias);
            cb.setSelected(prev.getOrDefault("corp/" + alias, true));
            modelBoxes.put("corp/" + alias, cb);
            modelChecks.getChildren().add(cb);
        }
        if (modelBoxes.isEmpty()) {
            modelChecks.getChildren().add(Ui.label("请先在「模型管理」中配置别名与上游", "small-muted"));
        }
    }

    // ------------------------------------------------------------------ 开始 / 停止

    private void startEval() {
        if (running) {
            return;
        }
        List<String> models = new ArrayList<>();
        for (var e : modelBoxes.entrySet()) {
            if (e.getValue().isSelected()) {
                models.add(e.getKey());
            }
        }
        if (models.isEmpty()) {
            win.toast("请至少选择一个待测模型", ToastHost.Kind.WARNING);
            return;
        }
        List<String> dims = new ArrayList<>();
        for (var e : dimBoxes.entrySet()) {
            if (e.getValue().isSelected()) {
                dims.add(e.getKey());
            }
        }
        if (dims.isEmpty()) {
            win.toast("请至少选择一个评测维度", ToastHost.Kind.WARNING);
            return;
        }
        ProcessManager.Service gw = win.ctx.processManager.get("gateway");
        if (gw == null || gw.status != ProcessManager.Status.RUNNING) {
            win.toast("网关未运行，请先启动网关", ToastHost.Kind.WARNING);
            return;
        }
        if (win.ctx.pythonExe == null) {
            win.toast("未找到 Python 解释器", ToastHost.Kind.ERROR);
            return;
        }

        int timeout = parseInt(timeoutField.getText(), 90, 5, 900);
        int maxTokens = parseInt(maxTokensField.getText(), 512, 16, 8192);
        timeoutField.setText(String.valueOf(timeout));
        maxTokensField.setText(String.valueOf(maxTokens));
        boolean quick = modeCombo.getSelectionModel().getSelectedIndex() == 0;

        try {
            Path dir = win.ctx.workDir.resolve("eval");
            Files.createDirectories(dir);
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            lastReportPath = dir.resolve("eval-" + ts + ".md").toString();
        } catch (Exception e) {
            win.toast("无法创建报告目录: " + e.getMessage(), ToastHost.Kind.ERROR);
            return;
        }

        total = 0;
        bar.setProgress(0);
        progressLabel.setText("准备中…");
        details.clear();
        detailCombo.getItems().clear();
        detailCombo.setValue(null);
        detailBox.getChildren().setAll(Ui.label("评测进行中…", "small-muted"));
        summaryWrap.getChildren().setAll(Ui.label("评测进行中…", "small-muted"));
        recWrap.getChildren().setAll(Ui.label("评测进行中…", "small-muted"));

        running = true;
        startBtn.setDisable(true);
        stopBtn.setDisable(false);
        openReportBtn.setDisable(true);

        String url = win.ctx.gatewayClient().baseUrl() + "/v1";
        String key = win.ctx.configManager.get().api_key == null ? "" : win.ctx.configManager.get().api_key;

        handle = win.ctx.eval.start(url, key, models, dims, quick, timeout, maxTokens, lastReportPath,
                j -> Platform.runLater(() -> onEvent(j)),
                err -> Platform.runLater(() -> {
                    if (!running) {
                        return;
                    }
                    win.toast("评测失败: " + Ui.message(err), ToastHost.Kind.ERROR);
                    finishRun();
                }),
                code -> Platform.runLater(() -> {
                    if (!running) {
                        return;
                    }
                    if (code != null && code != 0) {
                        win.toast("评测进程异常退出 code=" + code, ToastHost.Kind.ERROR);
                    }
                    finishRun();
                }));

        if (handle == null) {
            finishRun();
        }
    }

    private void stopEval() {
        if (!running) {
            return;
        }
        if (handle != null) {
            handle.cancel();
            handle = null;
        }
        running = false;
        startBtn.setDisable(false);
        stopBtn.setDisable(true);
        openReportBtn.setDisable(false);
        progressLabel.setText("已停止（未生成汇总报告）");
        win.toast("已停止评测", ToastHost.Kind.WARNING);
    }

    private void finishRun() {
        running = false;
        handle = null;
        startBtn.setDisable(false);
        stopBtn.setDisable(true);
        openReportBtn.setDisable(false);
    }

    // ------------------------------------------------------------------ 事件

    private void onEvent(JsonNode j) {
        String type = j.path("type").asText("");
        switch (type) {
            case "plan" -> {
                total = j.path("questions").asInt(0);
                bar.setProgress(0);
                progressLabel.setText("0 / " + total + " · 准备中");
            }
            case "start" -> progressLabel.setText(doneCount() + " / " + total
                    + " · 正在测试 " + j.path("model").asText("") + " · " + j.path("id").asText(""));
            case "item" -> {
                String model = j.path("model").asText("");
                details.computeIfAbsent(model, k -> new ArrayList<>()).add(j);
                if (!detailCombo.getItems().contains(model)) {
                    detailCombo.getItems().add(model);
                    if (detailCombo.getValue() == null) {
                        detailCombo.setValue(model);
                    }
                }
                if (model.equals(detailCombo.getValue())) {
                    renderDetail(model);
                }
            }
            case "progress" -> {
                int done = j.path("done").asInt(0);
                bar.setProgress(total > 0 ? Math.min(1.0, done / (double) total) : 0);
                progressLabel.setText(done + " / " + total + " · "
                        + j.path("model").asText("") + " · " + j.path("id").asText(""));
            }
            case "summary" -> {
                renderSummary(j);
                bar.setProgress(1.0);
                progressLabel.setText(total + " / " + total + " · 已完成");
                win.toast("评测完成，报告已保存：" + lastReportPath, ToastHost.Kind.SUCCESS);
                finishRun();
            }
            case "error" -> {
                win.toast("评测失败: " + j.path("message").asText(""), ToastHost.Kind.ERROR);
                finishRun();
            }
            default -> {
            }
        }
    }

    private int doneCount() {
        int n = 0;
        for (List<JsonNode> list : details.values()) {
            n += list.size();
        }
        return n;
    }

    // ------------------------------------------------------------------ 渲染结果

    private void renderSummary(JsonNode j) {
        summaryWrap.getChildren().clear();

        GridPane head = grid(PCT);
        head.getStyleClass().add("table-head");
        for (int i = 0; i < COLUMNS.length; i++) {
            Label l = Ui.label(COLUMNS[i], "th");
            l.setMaxWidth(Double.MAX_VALUE);
            if (i > 0) {
                l.setAlignment(Pos.CENTER_RIGHT);
            }
            head.add(l, i, 0);
        }
        VBox body = new VBox();
        String[] dims = {"logic", "math", "code", "instruction", "chinese", "longctx"};
        JsonNode models = j.path("models");
        if (models.isArray()) {
            for (JsonNode m : models) {
                GridPane row = grid(PCT);
                row.getStyleClass().add("grid-row");
                addCell(row, 0, m.path("model").asText(""), false);
                addCell(row, 1, fmtNum(m.path("overall"), "%.1f"), true);
                int col = 2;
                for (String d : dims) {
                    JsonNode v = m.path("dimensions").path(d).path("score");
                    String txt = (v.isMissingNode() || v.isNull()) ? "—" : String.format("%.1f", v.asDouble());
                    addCell(row, col++, txt, true);
                }
                addCell(row, 8, fmtNum(m.path("avg_ttft_ms"), "%.0f ms"), true);
                addCell(row, 9, fmtNum(m.path("tok_s"), "%.1f"), true);
                addCell(row, 10, m.path("errors").asInt(0) + "", true);
                body.getChildren().add(row);
            }
        }
        VBox table = new VBox(head, body);
        table.getStyleClass().add("table-wrap");
        summaryWrap.getChildren().add(table);

        recWrap.getChildren().clear();
        JsonNode recs = j.path("recommendations");
        for (int i = 0; i < ROLE_KEYS.length; i++) {
            JsonNode r = recs.path(ROLE_KEYS[i]);
            Label role = Ui.label(ROLE_NAMES[i], "rec-role");
            role.setMinWidth(120);
            Label model = Ui.label(r.path("model").asText("—"), "rec-model");
            model.setMinWidth(170);
            Label reason = Ui.label(r.path("reason").asText(""), "small-muted");
            reason.setWrapText(true);
            reason.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(reason, Priority.ALWAYS);
            HBox row = new HBox(10, role, model, reason);
            row.setAlignment(Pos.CENTER_LEFT);
            recWrap.getChildren().add(row);
        }
    }

    private void addCell(GridPane row, int col, String text, boolean numeric) {
        Label l = Ui.label(text, numeric ? "td-num" : "td");
        if (!numeric) {
            l.getStyleClass().add("td-mono");
        }
        l.setMaxWidth(Double.MAX_VALUE);
        if (numeric) {
            l.setAlignment(Pos.CENTER_RIGHT);
        }
        row.add(l, col, 0);
    }

    private void renderDetail(String model) {
        detailBox.getChildren().clear();
        List<JsonNode> items = details.get(model);
        if (items == null || items.isEmpty()) {
            detailBox.getChildren().add(Ui.label("暂无结果", "small-muted"));
            return;
        }
        for (JsonNode it : items) {
            boolean passed = it.path("passed").asBoolean(false);
            Label flag = Ui.label(passed ? "✓" : "✗", passed ? "detail-pass" : "detail-fail");
            flag.setMinWidth(16);
            Label id = Ui.label(it.path("id").asText(""), "td-mono");
            id.setMinWidth(90);
            Label dim = Ui.label(it.path("dimension").asText(""), "small-muted");
            dim.setMinWidth(80);
            String ms = it.hasNonNull("total_ms")
                    ? String.format("%.0f ms", it.path("total_ms").asDouble()) : "—";
            Label time = Ui.label(ms, "small-muted");
            time.setMinWidth(70);

            String ans = it.path("answer").asText("").replace('\n', ' ');
            if (ans.length() > 160) {
                ans = ans.substring(0, 160) + "…";
            }
            Label answer = Ui.label(ans.isEmpty() ? it.path("detail").asText("") : ans, "detail-answer");
            answer.setWrapText(true);
            answer.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(answer, Priority.ALWAYS);
            HBox row = new HBox(8, flag, id, dim, time, answer);
            row.setAlignment(Pos.TOP_LEFT);
            detailBox.getChildren().add(row);
            if (!passed && it.path("detail").asText("").length() > 0) {
                Label d = Ui.label("↳ " + it.path("detail").asText(""), "small-muted");
                d.setWrapText(true);
                detailBox.getChildren().add(d);
            }
        }
    }
}
