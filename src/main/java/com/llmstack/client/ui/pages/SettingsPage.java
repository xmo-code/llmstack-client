package com.llmstack.client.ui.pages;

import com.llmstack.client.LLMStackApp;
import com.llmstack.client.core.ClientSettings;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.ToastHost;
import com.llmstack.client.ui.Ui;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * 设置页：常规 / 后端路径 / 网络 / 关于。
 */
public class SettingsPage extends ScrollPane {
    private final MainWindow win;

    private final VBox root = new VBox(16);

    private final ComboBox<String> langCombo = new ComboBox<>();
    private final ComboBox<String> themeCombo = new ComboBox<>();
    private final CheckBox autoStart = new CheckBox("打开客户端时自动启动后端服务");

    private final TextField pythonField = new TextField();
    private final TextField workdirField = new TextField();

    private final TextField portField = new TextField();
    private final TextField timeoutField = new TextField();
    private final ComboBox<String> proxyCombo = new ComboBox<>();
    private final TextField proxyField = new TextField();

    private boolean updating = false;

    private static final String[] THEME_LABELS = {"浅色", "深色", "跟随系统"};
    private static final String[] THEME_MODES = {"light", "dark", "auto"};

    public SettingsPage(MainWindow win) {
        this.win = win;

        setFitToWidth(true);
        getStyleClass().add("page-scroll");
        root.setPadding(new Insets(16));
        root.setSpacing(16);
        root.setMaxWidth(900);

        HBox header = new HBox(12, Ui.label("设置", "page-title"));
        header.setAlignment(Pos.CENTER_LEFT);
        header.setMaxWidth(Double.MAX_VALUE);

        root.getChildren().addAll(
                header,
                card("常规", generalRows()),
                card("后端路径", pathsRows()),
                card("网络", networkRows()),
                card("关于", aboutRows())
        );
        setContent(root);

        bind();
        onShown();
    }

    private VBox card(String title, Node... rows) {
        HBox head = new HBox(Ui.label(title, "card-title"));
        head.setAlignment(Pos.CENTER_LEFT);
        head.getStyleClass().add("card-head");
        head.setPadding(new Insets(12, 16, 12, 16));

        VBox body = new VBox(2);
        body.getStyleClass().add("card-body");
        body.setPadding(new Insets(10, 16, 12, 16));
        body.getChildren().addAll(rows);

        VBox card = new VBox(head, body);
        card.getStyleClass().add("card");
        return card;
    }

    private GridPane formRow(String label, Node... controls) {
        Label l = Ui.label(label, "form-label");
        HBox ctrl = new HBox(10, controls);
        ctrl.setAlignment(Pos.CENTER_LEFT);

        GridPane g = new GridPane();
        ColumnConstraints c1 = new ColumnConstraints(200);
        ColumnConstraints c2 = new ColumnConstraints();
        c2.setHgrow(Priority.ALWAYS);
        g.getColumnConstraints().addAll(c1, c2);
        g.add(l, 0, 0);
        g.add(ctrl, 1, 0);
        g.getStyleClass().add("form-row");
        g.setPadding(new Insets(5, 0, 5, 0));
        return g;
    }

    private Node[] generalRows() {
        langCombo.getItems().setAll("简体中文");
        langCombo.setValue("简体中文");
        langCombo.setPrefWidth(200);

        themeCombo.getItems().setAll(THEME_LABELS);
        themeCombo.setPrefWidth(200);

        return new Node[]{
                formRow("语言", langCombo),
                formRow("主题", themeCombo),
                formRow("启动行为", autoStart)
        };
    }

    private Node[] pathsRows() {
        pythonField.setEditable(false);
        pythonField.setMaxWidth(420);
        pythonField.setPrefWidth(420);

        workdirField.setEditable(false);
        workdirField.setMaxWidth(420);
        workdirField.setPrefWidth(420);

        Button openDir = Ui.button("打开目录", null, "btn-secondary", "btn-sm");
        openDir.setOnAction(e -> Ui.openFolder(win.ctx.workDir));

        Label backendPath = Ui.label(win.ctx.backendDir.toString(), "mono-sub");

        return new Node[]{
                formRow("Python 解释器", pythonField, Ui.label("自动检测，优先嵌入式 Python", "small-muted")),
                formRow("工作目录", workdirField, openDir),
                formRow("后端代码", backendPath)
        };
    }

    private Node[] networkRows() {
        portField.setPrefWidth(120);
        portField.setMaxWidth(120);
        timeoutField.setPrefWidth(120);
        timeoutField.setMaxWidth(120);

        proxyCombo.getItems().setAll("不使用代理", "HTTP 代理");
        proxyCombo.setPrefWidth(160);
        proxyCombo.setValue("不使用代理");
        proxyField.setPrefWidth(220);
        proxyField.setMaxWidth(220);
        proxyField.setPromptText("host:port");

        return new Node[]{
                formRow("网关端口", portField, Ui.label("修改后需重启网关", "small-muted")),
                formRow("请求超时 (秒)", timeoutField),
                formRow("代理", proxyCombo, proxyField)
        };
    }

    private Node[] aboutRows() {
        VBox about = new VBox(4);
        about.getChildren().addAll(
                Ui.label("LLMStack Client v" + LLMStackApp.VERSION, "card-title"),
                Ui.label("内网大模型多智能体工作台 · 桌面客户端", "small-muted"),
                Ui.label("Java 21 + JavaFX 21 + Python 3.12 · jpackage 一体化分发", "small-muted")
        );

        Button openLogs = Ui.button("打开日志目录", null, "btn-secondary", "btn-sm");
        openLogs.setOnAction(e -> Ui.openFolder(win.ctx.workDir.resolve("logs")));
        Button openCfg = Ui.button("打开配置文件", null, "btn-secondary", "btn-sm");
        openCfg.setOnAction(e -> Ui.openFile(win.ctx.configManager.path()));

        HBox buttons = new HBox(8, openLogs, openCfg);
        buttons.setAlignment(Pos.CENTER_LEFT);
        buttons.setPadding(new Insets(8, 0, 0, 0));

        about.getChildren().add(buttons);
        return new Node[]{about};
    }

    // ------------------------------------------------------------------ 事件绑定

    private void bind() {
        themeCombo.valueProperty().addListener((o, ov, nv) -> {
            if (updating || nv == null) {
                return;
            }
            int idx = -1;
            for (int i = 0; i < THEME_LABELS.length; i++) {
                if (THEME_LABELS[i].equals(nv)) {
                    idx = i;
                    break;
                }
            }
            if (idx >= 0) {
                win.setThemeMode(THEME_MODES[idx]);
            }
        });

        win.addThemeListener(() -> {
            updating = true;
            themeCombo.setValue(themeLabel(win.ctx.settings.theme));
            updating = false;
        });

        autoStart.selectedProperty().addListener((o, ov, nv) -> {
            if (updating) {
                return;
            }
            win.ctx.settings.autoStart = nv;
            saveSettings();
        });

        // 端口
        saveOnBlur(portField, () -> {
            if (updating) {
                return;
            }
            String txt = portField.getText() == null ? "" : portField.getText().trim();
            int oldPort = win.ctx.configManager.get().listen.port;
            if (txt.equals(String.valueOf(oldPort))) {
                return;
            }
            try {
                int p = Integer.parseInt(txt);
                if (p < 1 || p > 65535) {
                    throw new NumberFormatException();
                }
                win.ctx.configManager.get().listen.port = p;
                win.ctx.configManager.save();
                win.ctx.processManager.syncFromConfig();
                win.ctx.refreshGatewayClient();
                win.refreshStatusbar();
                win.toast("端口已保存，重启网关后生效", ToastHost.Kind.SUCCESS);
            } catch (Exception e) {
                portField.setText(String.valueOf(oldPort));
                win.toast("端口无效", ToastHost.Kind.ERROR);
            }
        });

        // 超时
        saveOnBlur(timeoutField, () -> {
            if (updating) {
                return;
            }
            String txt = timeoutField.getText() == null ? "" : timeoutField.getText().trim();
            int oldRead = win.ctx.configManager.get().timeouts.read;
            if (txt.equals(String.valueOf(oldRead))) {
                return;
            }
            try {
                int v = Integer.parseInt(txt);
                if (v < 1) {
                    throw new NumberFormatException();
                }
                win.ctx.configManager.get().timeouts.read = v;
                win.ctx.configManager.save();
                win.toast("请求超时已保存，重启网关后生效", ToastHost.Kind.SUCCESS);
            } catch (Exception e) {
                timeoutField.setText(String.valueOf(oldRead));
                win.toast("超时值无效", ToastHost.Kind.ERROR);
            }
        });

        // 代理
        proxyCombo.valueProperty().addListener((o, ov, nv) -> {
            if (updating || nv == null) {
                return;
            }
            proxyField.setDisable(!"HTTP 代理".equals(nv));
            applyProxy();
        });
        saveOnBlur(proxyField, () -> {
            if (updating) {
                return;
            }
            applyProxy();
        });
    }

    private void applyProxy() {
        ClientSettings s = win.ctx.settings;
        String newType = "HTTP 代理".equals(proxyCombo.getValue()) ? "http" : "none";
        String newAddr = proxyField.getText() == null ? "" : proxyField.getText().trim();
        String oldAddr = s.proxyAddress == null ? "" : s.proxyAddress;
        if (newType.equals(s.proxyType) && newAddr.equals(oldAddr)) {
            return;
        }
        s.proxyType = newType;
        s.proxyAddress = newAddr;
        saveSettings();
        win.ctx.refreshGatewayClient();
        win.toast("代理设置已保存", ToastHost.Kind.SUCCESS);
    }

    private void saveSettings() {
        win.ctx.settingsStore.save(win.ctx.settings);
    }

    private static void saveOnBlur(TextField field, Runnable action) {
        field.setOnAction(e -> action.run());
        field.focusedProperty().addListener((o, ov, nv) -> {
            if (!nv) {
                action.run();
            }
        });
    }

    private String themeLabel(String mode) {
        if ("dark".equals(mode)) {
            return THEME_LABELS[1];
        }
        if ("auto".equals(mode)) {
            return THEME_LABELS[2];
        }
        return THEME_LABELS[0];
    }

    public void onShown() {
        updating = true;
        themeCombo.setValue(themeLabel(win.ctx.settings.theme));
        autoStart.setSelected(win.ctx.settings.autoStart);
        pythonField.setText(win.ctx.pythonExe == null ? "未找到 Python 解释器" : win.ctx.pythonExe.toString());
        workdirField.setText(win.ctx.workDir.toString());
        portField.setText(String.valueOf(win.ctx.configManager.get().listen.port));
        timeoutField.setText(String.valueOf(win.ctx.configManager.get().timeouts.read));
        boolean httpProxy = "http".equalsIgnoreCase(win.ctx.settings.proxyType);
        proxyCombo.setValue(httpProxy ? "HTTP 代理" : "不使用代理");
        proxyField.setText(win.ctx.settings.proxyAddress == null ? "" : win.ctx.settings.proxyAddress);
        proxyField.setDisable(!httpProxy);
        updating = false;
    }
}
