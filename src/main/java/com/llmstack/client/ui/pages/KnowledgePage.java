package com.llmstack.client.ui.pages;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.kb.KnowledgeService;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.ToastHost;
import com.llmstack.client.ui.Ui;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 知识库：文档摄取（进度条）、索引概况、检索测试。
 */
public class KnowledgePage extends ScrollPane {
    private final MainWindow win;

    private final VBox root = new VBox(16);

    private final TextField rootField = new TextField();
    private final TextField globField = new TextField();
    private final TextField maxMbField = new TextField();
    private final Button startBtn = Ui.button("开始摄取", "download", "btn-primary", "btn-sm");
    private final Button stopBtn = Ui.button("停止", null, "btn-secondary", "btn-sm");
    private final ProgressBar bar = new ProgressBar(0);
    private final Label pct = Ui.label("0 / 0 文档", "updated");

    private final Label docsVal = Ui.label("—", "kb-stat-value");
    private final Label chunksVal = Ui.label("—", "kb-stat-value");
    private final Label sizeVal = Ui.label("—", "kb-stat-value");

    private final TextField queryField = new TextField();
    private final ComboBox<Integer> topK = new ComboBox<>();
    private final VBox results = new VBox(8);

    private KnowledgeService.IngestHandle ingestHandle;
    private boolean ingesting = false;
    private int total = 0;
    private int processed = 0;

    public KnowledgePage(MainWindow win) {
        this.win = win;

        setFitToWidth(true);
        getStyleClass().add("page-scroll");
        root.setPadding(new Insets(16));
        root.setSpacing(16);

        HBox header = new HBox(12,
                Ui.label("知识库", "page-title"),
                Ui.label("md / txt / py / docx 摄取 → 中文 bigram + TF-IDF 索引", "page-sub"));
        header.setAlignment(Pos.CENTER_LEFT);

        root.getChildren().addAll(
                header,
                card("文档摄取", "kb/ingest.py", ingestBody()),
                card("索引概况", null, statsBody()),
                card("检索测试", "kb/search.py", searchBody())
        );
        setContent(root);

        rootField.setText(win.ctx.workDir.resolve("docs").toString());
        globField.setText("*");
        maxMbField.setText("20");

        refreshStats();
    }

    // ------------------------------------------------------------------ 卡片骨架

    private VBox card(String title, String subtitle, Node body) {
        Label t = Ui.label(title, "card-title");
        HBox head = new HBox(10, t);
        head.setAlignment(Pos.CENTER_LEFT);
        if (subtitle != null) {
            head.getChildren().add(Ui.label(subtitle, "mono-sub"));
        }
        head.getStyleClass().add("card-head");

        VBox b = new VBox(body);
        b.getStyleClass().add("card-body");
        b.setPadding(new Insets(16));

        VBox card = new VBox(head, b);
        card.getStyleClass().add("card");
        return card;
    }

    private HBox formField(String label, TextField field) {
        Label l = Ui.label(label, "form-label");
        field.setMaxWidth(Double.MAX_VALUE);
        VBox box = new VBox(5, l, field);
        HBox.setHgrow(box, Priority.ALWAYS);
        box.setMaxWidth(Double.MAX_VALUE);
        HBox h = new HBox(box);
        HBox.setHgrow(h, Priority.ALWAYS);
        return h;
    }

    private Node ingestBody() {
        VBox box = new VBox(12);

        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(0);
        for (int i = 0; i < 3; i++) {
            javafx.scene.layout.ColumnConstraints cc = new javafx.scene.layout.ColumnConstraints();
            cc.setPercentWidth(33.33);
            cc.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(cc);
        }
        rootField.setPromptText("/path/to/docs");
        rootField.getStyleClass().add("input");
        globField.setPromptText("* 或 *.md");
        globField.getStyleClass().add("input");
        maxMbField.setPromptText("20");
        maxMbField.getStyleClass().add("input");
        grid.add(formField("根目录", rootField), 0, 0);
        grid.add(formField("匹配模式", globField), 1, 0);
        grid.add(formField("单文件上限 (MB)", maxMbField), 2, 0);

        stopBtn.setDisable(true);
        startBtn.setOnAction(e -> startIngest());
        stopBtn.setOnAction(e -> stopIngest());

        bar.setProgress(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.setPrefHeight(8);
        bar.setMinHeight(8);
        bar.setMaxHeight(8);
        bar.getStyleClass().add("kb-progress");
        HBox.setHgrow(bar, Priority.ALWAYS);

        pct.setMinWidth(110);
        pct.setAlignment(Pos.CENTER_RIGHT);

        HBox ingestRow = new HBox(10, startBtn, stopBtn, bar, pct);
        ingestRow.setAlignment(Pos.CENTER_LEFT);

        box.getChildren().addAll(grid, ingestRow);
        return box;
    }

    private Node statsBody() {
        VBox docsBox = statBox("文档", docsVal, null);
        VBox chunksBox = statBox("片段", chunksVal, null);
        VBox sizeBox = statBox("数据库大小", sizeVal, "MB");
        VBox indexBox = statBox("索引", Ui.label("TF-IDF", "kb-stat-index"), null);

        HBox row = new HBox(24, docsBox, chunksBox, sizeBox, indexBox);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private VBox statBox(String key, Label value, String unit) {
        VBox b = new VBox(2);
        b.getChildren().add(Ui.label(key, "kb-stat-key"));
        HBox v = new HBox(3);
        v.setAlignment(Pos.BASELINE_LEFT);
        v.getChildren().add(value);
        if (unit != null) {
            Label u = Ui.label(unit, "kb-stat-unit");
            v.getChildren().add(u);
        }
        b.getChildren().add(v);
        return b;
    }

    private Node searchBody() {
        VBox box = new VBox(12);

        queryField.setPromptText("输入查询，例如：网关连不上怎么办");
        queryField.setMaxWidth(Double.MAX_VALUE);
        queryField.getStyleClass().add("input");
        HBox.setHgrow(queryField, Priority.ALWAYS);

        topK.getItems().setAll(3, 5, 8);
        topK.setValue(5);
        topK.setPrefWidth(96);
        topK.setMinWidth(96);
        topK.setMaxWidth(96);

        Button searchBtn = Ui.button("搜索", null, "btn-primary", "btn-sm");
        searchBtn.setOnAction(e -> doSearch(topK.getValue() == null ? 5 : topK.getValue()));
        queryField.setOnAction(e -> doSearch(topK.getValue() == null ? 5 : topK.getValue()));

        HBox row = new HBox(8, queryField, topK, searchBtn);
        row.setAlignment(Pos.CENTER_LEFT);

        results.getStyleClass().add("result-list");
        Label empty = Ui.label("输入查询词后回车或点击「搜索」", "result-empty");
        empty.setMaxWidth(Double.MAX_VALUE);
        empty.setAlignment(Pos.CENTER);
        results.getChildren().add(empty);

        box.getChildren().addAll(row, results);
        return box;
    }

    // ------------------------------------------------------------------ 统计

    public void refreshStats() {
        if (win.ctx.pythonExe == null) {
            docsVal.setText("—");
            chunksVal.setText("—");
            sizeVal.setText("—");
            return;
        }
        win.ctx.knowledge.stats().whenComplete((s, err) -> Platform.runLater(() -> {
            if (err != null || s == null) {
                docsVal.setText("—");
                chunksVal.setText("—");
                sizeVal.setText("—");
                return;
            }
            docsVal.setText(String.valueOf(s.docs()));
            chunksVal.setText(String.valueOf(s.chunks()));
            sizeVal.setText(String.format("%.2f", s.sizeBytes() / 1048576.0));
            win.refreshStatusbar();
        }));
    }

    // ------------------------------------------------------------------ 摄取

    private void startIngest() {
        if (ingesting) {
            return;
        }
        String rootPath = rootField.getText() == null ? "" : rootField.getText().trim();
        if (rootPath.isEmpty() || !Files.isDirectory(Path.of(rootPath))) {
            win.toast("目录不存在: " + rootPath, ToastHost.Kind.WARNING);
            return;
        }
        double maxMb;
        try {
            maxMb = Double.parseDouble(maxMbField.getText().trim());
        } catch (Exception e) {
            maxMb = 20;
        }
        String glob = globField.getText() == null ? "" : globField.getText().trim();
        if (glob.isEmpty()) {
            glob = "*";
        }
        if (win.ctx.pythonExe == null) {
            win.toast("未找到 Python 解释器", ToastHost.Kind.ERROR);
            return;
        }

        ingesting = true;
        total = 0;
        processed = 0;
        bar.setProgress(0);
        pct.setText("0 / 0 文档");
        startBtn.setDisable(true);
        stopBtn.setDisable(false);

        ingestHandle = win.ctx.knowledge.ingest(rootPath, glob, maxMb,
                j -> Platform.runLater(() -> onIngestEvent(j)),
                err -> Platform.runLater(() -> onIngestError(err)));

        if (ingestHandle == null) {
            finishIngest();
        }
    }

    private void stopIngest() {
        if (!ingesting) {
            return;
        }
        if (ingestHandle != null) {
            ingestHandle.cancel();
            ingestHandle = null;
        }
        ingesting = false;
        startBtn.setDisable(false);
        stopBtn.setDisable(true);
        win.toast("已停止摄取", ToastHost.Kind.WARNING);
        refreshStats();
    }

    private void onIngestEvent(JsonNode j) {
        String type = j.path("type").asText("");
        switch (type) {
            case "total" -> {
                total = j.path("count").asInt();
                pct.setText("0 / " + total + " 文档");
            }
            case "file", "skip" -> {
                processed++;
                double p = total > 0 ? Math.min(1.0, processed / (double) total) : 0;
                bar.setProgress(p);
                pct.setText(processed + " / " + total + " 文档");
            }
            case "done" -> {
                bar.setProgress(1.0);
                int ok = j.path("ok").asInt();
                int skipped = j.path("skipped").asInt();
                int docs = j.path("docs").asInt();
                int chunks = j.path("chunks").asInt();
                docsVal.setText(String.valueOf(docs));
                chunksVal.setText(String.valueOf(chunks));
                win.toast("摄取完成：" + ok + " 个文档，跳过 " + skipped + " 个",
                        ToastHost.Kind.SUCCESS);
                finishIngest();
            }
            default -> {
            }
        }
    }

    private void onIngestError(Throwable err) {
        if (!ingesting) {
            return;
        }
        win.toast("摄取失败: " + Ui.message(err), ToastHost.Kind.ERROR);
        finishIngest();
    }

    private void finishIngest() {
        ingesting = false;
        ingestHandle = null;
        startBtn.setDisable(false);
        stopBtn.setDisable(true);
        refreshStats();
    }

    // ------------------------------------------------------------------ 检索

    private void doSearch(int k) {
        String q = queryField.getText() == null ? "" : queryField.getText().trim();
        if (q.isEmpty()) {
            win.toast("请输入查询内容", ToastHost.Kind.WARNING);
            return;
        }
        if (win.ctx.pythonExe == null) {
            win.toast("未找到 Python 解释器", ToastHost.Kind.ERROR);
            return;
        }
        win.ctx.knowledge.search(q, k).whenComplete((hits, err) -> Platform.runLater(() -> {
            results.getChildren().clear();
            if (err != null) {
                win.toast("检索失败: " + Ui.message(err), ToastHost.Kind.ERROR);
                Label l = Ui.label("检索失败", "result-empty");
                l.setMaxWidth(Double.MAX_VALUE);
                l.setAlignment(Pos.CENTER);
                results.getChildren().add(l);
                return;
            }
            if (hits == null || hits.isEmpty()) {
                Label l = Ui.label("没有命中结果，换个关键词试试", "result-empty");
                l.setMaxWidth(Double.MAX_VALUE);
                l.setAlignment(Pos.CENTER);
                results.getChildren().add(l);
                return;
            }
            int idx = 1;
            for (KnowledgeService.Hit h : hits) {
                results.getChildren().add(resultItem(idx++, h));
            }
        }));
    }

    private Node resultItem(int idx, KnowledgeService.Hit h) {
        Label score = Ui.label(String.format("#%d %.3f", idx, h.score()), "result-score");
        Label title = Ui.label(h.title() == null ? "" : h.title(), "result-title");
        Label src = Ui.label(h.source() == null ? "" : h.source(), "result-src");
        HBox head = new HBox(8, score, title, Ui.spacer(), src);
        head.setAlignment(Pos.CENTER_LEFT);

        String raw = h.text() == null ? "" : h.text();
        if (raw.length() > 260) {
            raw = raw.substring(0, 260) + "…";
        }
        Label text = Ui.label(raw, "result-text");
        text.setWrapText(true);
        text.setMaxWidth(Double.MAX_VALUE);

        VBox item = new VBox(4, head, text);
        item.getStyleClass().add("result-item");
        return item;
    }
}
