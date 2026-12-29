package com.llmstack.client.ui.pages;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.Ui;
import com.llmstack.client.util.Json;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 实时路由：订阅网关 /events SSE，左边看流程（opencode → 路由器 → 各模型，
 * 生成中的模型高亮），右边请求流逐条显示路由到哪、为什么、TTFT/耗时。
 */
public class RoutePage extends ScrollPane {
    private final MainWindow win;
    private final VBox flowBox = new VBox(10);
    private final VBox streamBox = new VBox(10);
    private final Label connLabel = Ui.label("未连接网关事件流", "small-muted");
    /** alias -> 模型卡片，生成中加 .active 高亮。 */
    private final Map<String, VBox> modelCards = new LinkedHashMap<>();
    private final Map<String, Label> modelState = new LinkedHashMap<>();
    /** start 事件 seq -> 请求流条目，done 时更新同一条。 */
    private final Map<Long, VBox> entries = new LinkedHashMap<>();
    private volatile boolean subscribed = false;

    private static final String[] ROLES = {"fast", "coder", "reasoner", "longctx"};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    public RoutePage(MainWindow win) {
        this.win = win;
        setFitToWidth(true);
        getStyleClass().add("page-scroll");

        VBox left = new VBox(12);
        left.getStyleClass().add("card");
        left.setPadding(new Insets(18));
        left.getChildren().addAll(Ui.label("实时路由", "card-title"), connLabel, flowBox);
        HBox.setHgrow(left, Priority.ALWAYS);

        VBox right = new VBox(12);
        right.getStyleClass().add("card");
        right.setPadding(new Insets(18));
        right.setMinWidth(340);
        right.setPrefWidth(380);
        ScrollPane streamScroll = new ScrollPane(streamBox);
        streamScroll.setFitToWidth(true);
        streamScroll.getStyleClass().add("page-scroll");
        streamScroll.setPrefHeight(520);
        right.getChildren().addAll(Ui.label("请求流", "card-title"), streamScroll);

        HBox root = new HBox(16, left, right);
        root.setPadding(new Insets(20));
        setContent(root);
        renderFlow(null);
    }

    private void renderFlow(String activeAlias) {
        flowBox.getChildren().clear();
        modelCards.clear();
        modelState.clear();

        VBox src = nodeCard("opencode", "corp/auto", "route-src");
        Label arrow1 = Ui.label("───▶", "route-arrow");
        VBox router = nodeCard("路由器", "长度 · 工具调用 · 关键词", "route-router");
        Label arrow2 = Ui.label("───▶", "route-arrow");

        FlowPane models = new FlowPane(10, 10);
        var cfg = win.ctx.configManager.get();
        for (String role : ROLES) {
            String target = cfg.aliases.getOrDefault(role, "");
            var up = cfg.upstreams.get(target);
            String modelName = up != null && !up.model.isBlank() ? up.model : target;
            Label state = Ui.label("空闲", "small-muted");
            VBox c = new VBox(3,
                    Ui.label(modelName.isBlank() ? "（未配置）" : modelName, "route-model"),
                    Ui.label("corp/" + role, "small-muted"),
                    state);
            c.getStyleClass().add("route-card");
            if (role.equals(activeAlias)) {
                c.getStyleClass().add("active");
                state.setText("● 生成中");
            }
            c.setMinWidth(170);
            modelCards.put(role, c);
            modelState.put(role, state);
            models.getChildren().add(c);
        }

        HBox flow = new HBox(12, src, arrow1, router, arrow2, models);
        flow.setAlignment(Pos.CENTER_LEFT);
        flowBox.getChildren().addAll(flow,
                Ui.label("规则：超长消息 → longctx；含工具调用 → coder；"
                        + "命中关键词按规则表；其余 → fast。", "small-muted"));
    }

    private VBox nodeCard(String title, String sub, String style) {
        VBox c = new VBox(3, Ui.label(title, "route-model"), Ui.label(sub, "small-muted"));
        c.getStyleClass().addAll("route-card", style);
        c.setMinWidth(130);
        c.setAlignment(Pos.CENTER_LEFT);
        return c;
    }

    public void onShown() {
        renderFlow(null);
        subscribe();
    }

    /** 订阅 /events；断开自动重连（网关没起时等它起来）。 */
    private void subscribe() {
        if (subscribed) return;
        subscribed = true;
        Thread.ofVirtual().name("route-events").start(() -> {
            while (subscribed) {
                try {
                    int port = win.ctx.configManager.get().listen.port;
                    String key = win.ctx.configManager.get().api_key;
                    String url = "http://127.0.0.1:" + port + "/events"
                            + (key == null || key.isBlank() ? "" : "?key=" + key);
                    HttpClient http = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(3)).build();
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
                    HttpResponse<java.io.InputStream> resp =
                            http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                    if (resp.statusCode() != 200) {
                        throw new IllegalStateException("events " + resp.statusCode());
                    }
                    Platform.runLater(() -> connLabel.setText("已连接网关事件流 /events"));
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                            resp.body(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (!line.startsWith("data:")) continue;
                            String data = line.substring(5).trim();
                            if (data.isEmpty()) continue;
                            JsonNode ev = Json.MAPPER.readTree(data);
                            Platform.runLater(() -> onEvent(ev));
                        }
                    }
                } catch (Exception e) {
                    Platform.runLater(() -> connLabel.setText("未连接（网关未启动？）自动重试中…"));
                }
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
    }

    private void onEvent(JsonNode ev) {
        String type = ev.path("type").asText("");
        String alias = ev.path("alias").asText("");
        if ("start".equals(type)) {
            renderFlow(alias);
            VBox entry = entryBox(ev, true);
            entries.put(ev.path("seq").asLong(), entry);
            streamBox.getChildren().add(0, entry);
            trimStream();
        } else if ("done".equals(type)) {
            renderFlow(null);
            VBox entry = entries.remove(ev.path("id").asLong());
            VBox done = entryBox(ev, false);
            if (entry != null) {
                int idx = streamBox.getChildren().indexOf(entry);
                if (idx >= 0) streamBox.getChildren().set(idx, done);
                else streamBox.getChildren().add(0, done);
            } else {
                streamBox.getChildren().add(0, done);
            }
            trimStream();
        }
    }

    private VBox entryBox(JsonNode ev, boolean running) {
        String time = TIME.format(Instant.ofEpochMilli((long) (ev.path("ts").asDouble() * 1000)));
        String head = time + "  → " + ev.path("model").asText("")
                + "（corp/" + ev.path("alias").asText("") + "）";
        String summary = ev.path("summary").asText("");
        String reason = ev.path("reason").asText("");
        String meta;
        if (running) {
            meta = "生成中…";
        } else {
            int status = ev.path("status").asInt(0);
            meta = (status == 200 ? "" : "HTTP " + status + " · ")
                    + fmtMs(ev.path("ttft_ms"), "TTFT ")
                    + fmtMs(ev.path("total_ms"), "耗时 ")
                    + (ev.hasNonNull("tok_s") ? ev.path("tok_s").asDouble() + " tok/s" : "")
                    + (ev.path("error").asText("").isBlank() ? "" : " · " + ev.path("error").asText(""));
        }
        VBox box = new VBox(2,
                Ui.label(head, "route-entry-head"),
                Ui.label("“" + summary + "” " + reason, "small-muted"),
                Ui.label(meta, "small-muted"));
        box.getStyleClass().add(running ? "route-entry-running" : "route-entry");
        return box;
    }

    private String fmtMs(JsonNode v, String prefix) {
        return v.isNumber() ? prefix + String.format("%.0fms · ", v.asDouble()) : "";
    }

    private void trimStream() {
        while (streamBox.getChildren().size() > 50) {
            streamBox.getChildren().remove(streamBox.getChildren().size() - 1);
        }
    }
}
