package com.llmstack.client.ui;

import com.llmstack.client.LLMStackApp;
import com.llmstack.client.backend.ProcessManager;
import com.llmstack.client.core.AppContext;
import com.llmstack.client.ui.pages.ChatPage;
import com.llmstack.client.ui.pages.DashboardPage;
import com.llmstack.client.ui.pages.EvalPage;
import com.llmstack.client.ui.pages.KnowledgePage;
import com.llmstack.client.ui.pages.SettingsPage;
import com.llmstack.client.ui.pages.HomePage;
import com.llmstack.client.ui.pages.ModelsPage;
import com.llmstack.client.ui.pages.RoutePage;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 主窗口：顶栏 + Tab 栏 + 内容区 + 状态栏 + Toast 浮层。
 */
public class MainWindow {
    public final AppContext ctx;

    private final StackPane root = new StackPane();
    private final BorderPane app = new BorderPane();
    private final VBox top = new VBox();
    private final HBox topbar = new HBox();
    private final HBox tabbar = new HBox();
    private final StackPane content = new StackPane();
    private final HBox statusbar = new HBox();
    private final ToastHost toastHost = new ToastHost();

    private final Map<String, Region> pages = new LinkedHashMap<>();
    private final Map<String, Button> tabs = new LinkedHashMap<>();
    private final List<Runnable> themeListeners = new ArrayList<>();

    private Region globalDot;
    private Label globalText;
    private Label sbGateway;
    private Label sbModels;
    private Label sbKb;
    private Label sbTheme;

    private Scene scene;

    private HomePage homePage;
    private RoutePage routePage;
    private DashboardPage dashboardPage;
    private ModelsPage modelsPage;
    private KnowledgePage knowledgePage;
    private EvalPage evalPage;
    private ChatPage chatPage;
    private SettingsPage settingsPage;

    public MainWindow(AppContext ctx) {
        this.ctx = ctx;

        buildTopbar();
        buildTabs();
        buildPages();
        buildStatusbar();

        top.getChildren().addAll(topbar, tabbar);
        app.setTop(top);
        app.setCenter(content);
        app.setBottom(statusbar);
        app.getStyleClass().add("app");

        StackPane overlay = new StackPane(toastHost);
        overlay.setPickOnBounds(false);
        StackPane.setAlignment(toastHost, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(toastHost, new Insets(0, 20, 44, 0));

        root.getChildren().addAll(app, overlay);

        showPage("home");

        ctx.processManager.addListener(() -> Platform.runLater(() -> {
            refreshStatusbar();
            if (dashboardPage != null) {
                dashboardPage.refreshServices();
            }
        }));

        Timeline statusTimer = new Timeline(new KeyFrame(Duration.seconds(2), e -> refreshStatusbar()));
        statusTimer.setCycleCount(Animation.INDEFINITE);
        statusTimer.play();

        refreshStatusbar();
    }

    public StackPane getRoot() {
        return root;
    }

    public void bindScene(Scene scene) {
        this.scene = scene;
        applyTheme();
    }

    public void toast(String message, ToastHost.Kind kind) {
        toastHost.show(message, kind);
    }

    // ------------------------------------------------------------------ 顶栏

    private void buildTopbar() {
        topbar.getStyleClass().add("topbar");
        topbar.setAlignment(Pos.CENTER_LEFT);
        topbar.setSpacing(8);
        topbar.setMinHeight(48);
        topbar.setPrefHeight(48);
        topbar.setMaxHeight(48);

        StackPane logo = new StackPane(Icons.node("layers", 16, "icon-on-primary"));
        logo.getStyleClass().add("logo");

        Label name = Ui.label("LLMStack Client", "brand-name");
        Label ver = Ui.label("v" + LLMStackApp.VERSION, "brand-ver");

        Button startAll = Ui.button("启动所有", "play", "btn-primary", "btn-sm");
        startAll.setOnAction(e -> {
            ctx.processManager.startAll();
            toast("正在启动全部后端服务…", ToastHost.Kind.INFO);
        });
        Button stopAll = Ui.button("停止所有", "square", "btn-secondary", "btn-sm");
        stopAll.setOnAction(e -> {
            ctx.processManager.stopAll();
            toast("已停止全部后端服务", ToastHost.Kind.INFO);
        });

        Region divider = new Region();
        divider.getStyleClass().add("divider-v");

        Button refresh = Ui.iconButton("refresh", "btn-ghost");
        refresh.setOnAction(e -> {
            if (dashboardPage != null) {
                dashboardPage.refreshAll();
            }
            refreshStatusbar();
            toast("已刷新状态", ToastHost.Kind.INFO);
        });

        globalDot = new Region();
        globalDot.getStyleClass().add("dot");
        globalText = Ui.label("未运行", "pill-text");
        HBox pill = new HBox(8, globalDot, globalText);
        pill.getStyleClass().add("pill");
        pill.setAlignment(Pos.CENTER_LEFT);

        Button themeBtn = Ui.iconButton("sun", "btn-ghost");
        themeBtn.setOnAction(e -> toggleTheme());

        topbar.getChildren().addAll(
                logo, name, ver, startAll, stopAll, divider, refresh,
                Ui.spacer(), pill, themeBtn);
    }

    // ------------------------------------------------------------------ 标签栏

    private void buildTabs() {
        tabbar.getStyleClass().add("tabbar");
        tabbar.setAlignment(Pos.CENTER_LEFT);
        tabbar.setSpacing(4);

        addTab("home", "工作台", "dashboard");
        addTab("route", "实时路由", "cpu");
        addTab("eval", "模型评测", "flask");
        addTab("knowledge", "知识库", "book");
        addTab("chat", "聊天测试", "chat");
        addTab("settings", "设置", "settings");
    }

    private void addTab(String id, String title, String icon) {
        Button b = new Button(title);
        b.setGraphic(Icons.node(icon, 15));
        b.getStyleClass().add("tab");
        // 保持可聚焦：点击 Tab 后焦点留在按钮上，避免切换到页面时首控件抢焦点并导致滚动跳动
        b.setFocusTraversable(true);
        b.setOnAction(e -> showPage(id));
        tabs.put(id, b);
        tabbar.getChildren().add(b);
    }

    // ------------------------------------------------------------------ 页面

    private void buildPages() {
        homePage = new HomePage(this);
        routePage = new RoutePage(this);
        dashboardPage = new DashboardPage(this);
        modelsPage = new ModelsPage(this);
        knowledgePage = new KnowledgePage(this);
        evalPage = new EvalPage(this);
        chatPage = new ChatPage(this);
        settingsPage = new SettingsPage(this);

        addPage("home", homePage);
        addPage("route", routePage);
        addPage("dashboard", dashboardPage);
        addPage("models", modelsPage);
        addPage("knowledge", knowledgePage);
        addPage("eval", evalPage);
        addPage("chat", chatPage);
        addPage("settings", settingsPage);
    }

    private void addPage(String id, Region page) {
        page.setVisible(false);
        page.setManaged(false);
        pages.put(id, page);
        content.getChildren().add(page);
    }

    public void showPage(String id) {
        pages.forEach((k, p) -> {
            boolean on = k.equals(id);
            p.setVisible(on);
            p.setManaged(on);
        });
        tabs.forEach((k, b) -> {
            b.getStyleClass().remove("active");
            if (k.equals(id)) {
                b.getStyleClass().add("active");
            }
        });
        switch (id) {
            case "home" -> homePage.onShown();
            case "route" -> routePage.onShown();
            case "dashboard" -> dashboardPage.refreshAll();
            case "knowledge" -> knowledgePage.refreshStats();
            case "eval" -> evalPage.onShown();
            case "chat" -> chatPage.onShown();
            case "settings" -> settingsPage.onShown();
            default -> {
            }
        }
        refreshStatusbar();
    }

    // ------------------------------------------------------------------ 状态栏

    private void buildStatusbar() {
        statusbar.getStyleClass().add("statusbar");
        statusbar.setAlignment(Pos.CENTER_LEFT);

        Region dot = new Region();
        dot.getStyleClass().addAll("dot", "running");
        Label ready = Ui.label("就绪", "status-text");
        HBox first = new HBox(5, dot, ready);
        first.getStyleClass().addAll("status-item", "status-item-first");
        first.setAlignment(Pos.CENTER_LEFT);

        sbGateway = Ui.label("网关: 未运行", "status-text");
        sbModels = Ui.label("模型: 0 / 4", "status-text");
        sbKb = Ui.label("知识库: — 文档", "status-text");
        sbTheme = Ui.label("主题: 浅色", "status-text");
        Label ver = Ui.label("v" + LLMStackApp.VERSION, "status-text");

        statusbar.getChildren().addAll(
                first,
                statusItem(sbGateway),
                statusItem(sbModels),
                statusItem(sbKb),
                Ui.spacer(),
                statusItem(sbTheme),
                statusItemLast(ver));
    }

    private HBox statusItem(Node node) {
        HBox h = new HBox(5, node);
        h.getStyleClass().add("status-item");
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private HBox statusItemLast(Node node) {
        HBox h = new HBox(5, node);
        h.getStyleClass().addAll("status-item", "status-item-last");
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    public static String statusText(ProcessManager.Status s) {
        return switch (s) {
            case STOPPED -> "已停止";
            case STARTING -> "启动中";
            case RUNNING -> "运行中";
            case STOPPING -> "停止中";
            case ERROR -> "异常";
        };
    }

    public void refreshStatusbar() {
        ProcessManager pm = ctx.processManager;

        ProcessManager.Service gw = pm.get("gateway");
        String gwText;
        if (gw == null) {
            gwText = "-";
        } else {
            gwText = statusText(gw.status);
            if (gw.status == ProcessManager.Status.RUNNING) {
                gwText += " (" + gw.port + ")";
            }
        }
        sbGateway.setText("网关: " + gwText);

        long mocks = pm.services().stream()
                .filter(s -> s.kind == ProcessManager.Kind.MOCK).count();
        long mockRunning = pm.services().stream()
                .filter(s -> s.kind == ProcessManager.Kind.MOCK
                        && s.status == ProcessManager.Status.RUNNING).count();
        sbModels.setText("模型: " + mockRunning + " / " + mocks);

        KnowledgeServiceStatsView kbStats = currentKbStats();
        sbKb.setText("知识库: " + (kbStats == null ? "—" : kbStats.docs()) + " 文档");

        sbTheme.setText("主题: " + (isDarkResolved() ? "深色" : "浅色"));

        long running = pm.services().stream()
                .filter(s -> s.status == ProcessManager.Status.RUNNING).count();
        long starting = pm.services().stream()
                .filter(s -> s.status == ProcessManager.Status.STARTING).count();
        long total = pm.services().size();

        globalDot.getStyleClass().removeAll("running", "starting", "error");
        if (total > 0 && running == total) {
            globalDot.getStyleClass().add("running");
            globalText.setText("运行中 " + running + "/" + total);
        } else if (starting > 0) {
            globalDot.getStyleClass().add("starting");
            globalText.setText("启动中 " + running + "/" + total);
        } else if (running > 0) {
            globalDot.getStyleClass().add("running");
            globalText.setText("运行中 " + running + "/" + total);
        } else if (pm.services().stream().anyMatch(s -> s.status == ProcessManager.Status.ERROR)) {
            globalDot.getStyleClass().add("error");
            globalText.setText("异常");
        } else {
            globalText.setText("未运行");
        }
    }

    private record KnowledgeServiceStatsView(int docs) {
    }

    private KnowledgeServiceStatsView currentKbStats() {
        var s = ctx.knowledge.cachedStats();
        return s == null ? null : new KnowledgeServiceStatsView(s.docs());
    }

    // ------------------------------------------------------------------ 主题

    public boolean isDarkResolved() {
        String mode = ctx.settings.theme == null ? "light" : ctx.settings.theme;
        return switch (mode) {
            case "dark" -> true;
            case "light" -> false;
            default -> SystemTheme.isDark();
        };
    }

    public void applyTheme() {
        if (scene == null) {
            return;
        }
        String base = Objects.requireNonNull(MainWindow.class.getResource("/css/base.css")).toExternalForm();
        String theme = Objects.requireNonNull(MainWindow.class.getResource(
                isDarkResolved() ? "/css/dark.css" : "/css/light.css")).toExternalForm();
        scene.getStylesheets().setAll(base, theme);
        refreshStatusbar();
        for (Runnable r : themeListeners) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    public void setThemeMode(String mode) {
        ctx.settings.theme = mode;
        ctx.settingsStore.save(ctx.settings);
        applyTheme();
    }

    public void toggleTheme() {
        setThemeMode(isDarkResolved() ? "light" : "dark");
    }

    public void addThemeListener(Runnable r) {
        themeListeners.add(r);
    }
}
