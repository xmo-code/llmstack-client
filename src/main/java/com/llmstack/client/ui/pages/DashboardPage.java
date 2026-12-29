package com.llmstack.client.ui.pages;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.backend.ProcessManager;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.Ui;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 仪表盘：服务状态卡片 + 网关 /stats 实时统计表。
 */
public class DashboardPage extends ScrollPane {
    private final MainWindow win;
    private final ProcessManager pm;
    private final VBox root = new VBox(16);
    private final FlowPane cards = new FlowPane();
    private final Map<String, ServiceCard> cardMap = new LinkedHashMap<>();
    private final Label updated = Ui.label("—", "updated");
    private final VBox tableBody = new VBox();
    private final VBox tableWrap = new VBox();
    private final DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final String[] HEADERS = {"模型", "请求数", "TTFT p50", "TTFT p95", "平均耗时", "吞吐", "错误数"};
    private static final double[] PCT = {18, 13, 14, 14, 14, 14, 13};

    public DashboardPage(MainWindow win) {
        this.win = win;
        this.pm = win.ctx.processManager;

        setFitToWidth(true);
        getStyleClass().add("page-scroll");
        root.setPadding(new Insets(16));
        root.setSpacing(16);

        // ---- header
        Label title = Ui.label("服务状态概览", "page-title");
        Label sub = Ui.label("后端服务由客户端托管，随应用启动 / 退出", "page-sub");
        Button refresh = Ui.button("刷新", null, "btn-secondary", "btn-sm");
        refresh.setOnAction(e -> refreshAll());
        HBox header = new HBox(12, title, sub, Ui.spacer(), updated, refresh);
        header.setAlignment(Pos.CENTER_LEFT);

        // ---- 服务卡片
        cards.setHgap(16);
        cards.setVgap(16);
        for (ProcessManager.Service s : pm.services()) {
            ServiceCard card = new ServiceCard(s);
            cardMap.put(s.id, card);
            cards.getChildren().add(card);
        }

        // ---- 统计卡片
        Label stTitle = Ui.label("网关实时统计", "card-title");
        Label stPath = Ui.label("/stats", "mono-sub");
        Label stHint = Ui.label("SQLite 记录，近 5 秒刷新", "small-muted");
        HBox stHead = new HBox(10, stTitle, stPath, Ui.spacer(), stHint);
        stHead.setAlignment(Pos.CENTER_LEFT);
        stHead.getStyleClass().add("card-head");

        GridPane head = newGrid();
        head.getStyleClass().add("table-head");
        for (int i = 0; i < HEADERS.length; i++) {
            Label l = Ui.label(HEADERS[i], "th");
            l.setMaxWidth(Double.MAX_VALUE);
            if (i > 0) {
                l.setAlignment(Pos.CENTER_RIGHT);
            }
            head.add(l, i, 0);
        }

        tableWrap.getStyleClass().add("table-wrap");
        tableWrap.getChildren().addAll(head, tableBody);

        HBox statsBody = new HBox(tableWrap);
        HBox.setHgrow(tableWrap, Priority.ALWAYS);
        statsBody.setPadding(new Insets(12));
        VBox statsCard = new VBox(stHead, statsBody);
        statsCard.getStyleClass().add("card");

        root.getChildren().addAll(header, cards, statsCard);
        setContent(root);

        // 定时刷新统计
        Timeline tl = new Timeline(new KeyFrame(Duration.seconds(5), e -> fetchStats()));
        tl.setCycleCount(Animation.INDEFINITE);
        tl.play();

        refreshServices();
        fetchStats();
    }

    private GridPane newGrid() {
        GridPane g = new GridPane();
        for (double p : PCT) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(p);
            g.getColumnConstraints().add(cc);
        }
        return g;
    }

    public void refreshAll() {
        refreshServices();
        fetchStats();
    }

    public void refreshServices() {
        for (Map.Entry<String, ServiceCard> e : cardMap.entrySet()) {
            ProcessManager.Service s = pm.get(e.getKey());
            if (s != null) {
                e.getValue().update(s);
            }
        }
    }

    private void fetchStats() {
        ProcessManager.Service gw = pm.get("gateway");
        if (gw == null || gw.status != ProcessManager.Status.RUNNING) {
            placeholder("网关未运行，暂无统计数据");
            return;
        }
        win.ctx.gatewayClient().stats().whenComplete((json, err) -> Platform.runLater(() -> {
            if (err != null) {
                placeholder("获取统计失败");
                return;
            }
            JsonNode models = json.path("models");
            if (models.isMissingNode() || models.isEmpty()) {
                placeholder("暂无统计数据（发起对话后出现）");
                return;
            }
            tableBody.getChildren().clear();
            Iterator<Map.Entry<String, JsonNode>> it = models.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode v = e.getValue();
                addRow(new String[]{
                        e.getKey(),
                        num(v, "n", "%d"),
                        num(v, "ttft_p50_ms", "%.1f ms"),
                        num(v, "ttft_p95_ms", "%.1f ms"),
                        num(v, "total_avg_ms", "%.0f ms"),
                        num(v, "tok_s", "%.1f tok/s"),
                        num(v, "errors", "%d")
                });
            }
            updated.setText("更新于 " + LocalTime.now().format(tf));
        }));
    }

    private String num(JsonNode v, String field, String fmt) {
        JsonNode n = v.get(field);
        if (n == null || n.isNull()) {
            return "—";
        }
        if (fmt.contains("%d")) {
            return String.format(fmt, n.asLong());
        }
        return String.format(fmt, n.asDouble());
    }

    private void addRow(String[] vals) {
        GridPane g = newGrid();
        g.getStyleClass().add("grid-row");
        for (int i = 0; i < vals.length; i++) {
            Label l = Ui.label(vals[i], i == 0 ? "td" : "td-num");
            if (i == 0) {
                l.getStyleClass().add("td-mono");
            }
            l.setMaxWidth(Double.MAX_VALUE);
            if (i > 0) {
                l.setAlignment(Pos.CENTER_RIGHT);
            }
            g.add(l, i, 0);
        }
        tableBody.getChildren().add(g);
    }

    private void placeholder(String text) {
        tableBody.getChildren().clear();
        Label l = Ui.label(text, "table-empty");
        l.setMaxWidth(Double.MAX_VALUE);
        l.setAlignment(Pos.CENTER);
        tableBody.getChildren().add(l);
    }

    // ------------------------------------------------------------------ 服务卡片

    private class ServiceCard extends VBox {
        private final ProcessManager.Service svc;
        private final Region dot = new Region();
        private final Label name;
        private final Label port;
        private final Label model;
        private final Label pid;
        private final Label badge;
        private final Label hint;
        private final Button action;

        ServiceCard(ProcessManager.Service s) {
            this.svc = s;
            getStyleClass().add("service-card");
            setPrefWidth(230);
            setMinWidth(230);
            setMaxWidth(230);
            setMinHeight(140);
            setPrefHeight(140);
            setSpacing(6);
            setPadding(new Insets(14, 16, 14, 16));

            dot.getStyleClass().add("dot");
            name = Ui.label(s.name, "card-title");
            action = new Button("启动");
            action.getStyleClass().add("sc-action");
            action.setFocusTraversable(false);
            action.setOnAction(e -> {
                ProcessManager.Service cur = pm.get(s.id);
                if (cur == null) {
                    return;
                }
                if (cur.status == ProcessManager.Status.RUNNING || cur.status == ProcessManager.Status.STARTING) {
                    pm.stop(s.id);
                } else {
                    pm.start(s.id);
                }
            });
            HBox topRow = new HBox(8, dot, name, Ui.spacer(), action);
            topRow.setAlignment(Pos.CENTER_LEFT);

            port = Ui.label("", "card-meta");
            model = Ui.label("", "card-meta");
            pid = Ui.label("", "card-meta");
            port.setMinWidth(Region.USE_PREF_SIZE);
            model.setMinWidth(Region.USE_PREF_SIZE);
            pid.setMinWidth(Region.USE_PREF_SIZE);
            FlowPane metaRow = new FlowPane(10, 2, port, model, pid);
            metaRow.setPrefWrapLength(198);

            badge = Ui.label("", "badge");
            hint = Ui.label("", "card-hint");
            HBox foot = new HBox(8, badge, hint);
            foot.setAlignment(Pos.CENTER_LEFT);

            getChildren().addAll(topRow, metaRow, foot);
            update(s);
        }

        void update(ProcessManager.Service s) {
            dot.getStyleClass().removeAll("running", "starting", "error");
            badge.getStyleClass().removeAll("running", "starting", "error");

            String cls = switch (s.status) {
                case RUNNING -> "running";
                case STARTING -> "starting";
                case ERROR -> "error";
                default -> "";
            };
            if (!cls.isEmpty()) {
                dot.getStyleClass().add(cls);
                badge.getStyleClass().add(cls);
            }
            badge.setText(MainWindow.statusText(s.status));

            switch (s.status) {
                case RUNNING, STARTING -> action.setText("停止");
                case ERROR -> action.setText("重试");
                default -> action.setText("启动");
            }
            action.setDisable(false);

            port.setText("端口 " + s.port);
            if (s.model != null) {
                model.setText(s.model);
                model.setVisible(true);
                model.setManaged(true);
            } else {
                model.setVisible(false);
                model.setManaged(false);
            }
            pid.setText(s.pid > 0 ? "PID " + s.pid : "PID -");

            hint.setText(s.status == ProcessManager.Status.RUNNING
                    ? "健康检查通过"
                    : (s.detail == null ? "" : s.detail));
            hint.getStyleClass().remove("hint-error");
            if (s.status == ProcessManager.Status.ERROR) {
                hint.getStyleClass().add("hint-error");
            }
        }
    }
}
