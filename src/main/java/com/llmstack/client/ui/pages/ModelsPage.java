package com.llmstack.client.ui.pages;

import com.llmstack.client.config.ModelsConfig;
import com.llmstack.client.ui.Icons;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.ToastHost;
import com.llmstack.client.ui.Ui;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 模型管理：上游模型服务 / 别名映射 / 自动路由规则 的可视化编辑。
 */
public class ModelsPage extends ScrollPane {
    private final MainWindow win;
    private final VBox root = new VBox(12);

    private final VBox upRows = new VBox();
    private final VBox aliasRows = new VBox();
    private final VBox ruleRows = new VBox();

    private final Label upCount = Ui.label("0", "acc-count");
    private final Label aliasCount = Ui.label("0", "acc-count");
    private final Label ruleCount = Ui.label("0", "acc-count");

    private final List<UpRow> ups = new ArrayList<>();
    private final List<AliasRow> aliases = new ArrayList<>();
    private final List<RuleRow> rules = new ArrayList<>();

    public ModelsPage(MainWindow win) {
        this.win = win;

        setFitToWidth(true);
        getStyleClass().add("page-scroll");
        root.setPadding(new Insets(16));
        root.setSpacing(12);

        Label title = Ui.label("模型管理", "page-title");
        Label sub = Ui.label("编辑 config/models.json，保存后可重启网关生效", "page-sub");
        Button reload = Ui.button("重新加载", null, "btn-secondary", "btn-sm");
        reload.setOnAction(e -> reloadFromConfig());
        Button save = Ui.button("保存配置", "save", "btn-primary", "btn-sm");
        save.setOnAction(e -> saveToConfig());
        HBox header = new HBox(12, title, sub, Ui.spacer(), reload, save);
        header.setAlignment(Pos.CENTER_LEFT);

        root.getChildren().addAll(
                header,
                accItem("上游模型服务", upCount, upstreamBody(), true),
                accItem("别名映射", aliasCount, aliasBody(), false),
                accItem("自动路由规则", ruleCount, ruleBody(), false)
        );
        setContent(root);

        reloadFromConfig();
    }

    // ------------------------------------------------------------------ 折叠面板

    private VBox accItem(String title, Label count, Node body, boolean open) {
        VBox item = new VBox();
        item.getStyleClass().add("acc-item");
        if (open) {
            item.getStyleClass().add("open");
        }

        StackPane chev = Icons.node("chevron", 15);
        chev.setRotate(open ? 90 : 0);
        Label t = Ui.label(title, "acc-title");

        HBox head = new HBox(10, chev, t, Ui.spacer(), count);
        head.getStyleClass().add("acc-head");
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(11, 14, 11, 14));

        body.setVisible(open);
        body.setManaged(open);

        head.setOnMouseClicked(e -> {
            boolean now = !body.isVisible();
            body.setVisible(now);
            body.setManaged(now);
            chev.setRotate(now ? 90 : 0);
            item.getStyleClass().remove("open");
            if (now) {
                item.getStyleClass().add("open");
            }
        });

        item.getChildren().addAll(head, body);
        return item;
    }

    private VBox bodyBox() {
        VBox b = new VBox(10);
        b.getStyleClass().add("acc-body");
        b.setPadding(new Insets(12, 14, 14, 14));
        return b;
    }

    private VBox upstreamBody() {
        VBox body = bodyBox();
        Button add = Ui.button("+ 添加上游", null, "btn-secondary", "btn-sm");
        add.setOnAction(e -> {
            ups.add(new UpRow("new_upstream", new ModelsConfig.Upstream()));
            renderUps();
        });
        HBox toolbar = new HBox(8, add, Ui.label("每个上游对应一个真实模型服务；多个 Base URL 会自动轮询", "small-muted"));
        toolbar.setAlignment(Pos.CENTER_LEFT);

        VBox table = new VBox();
        table.getStyleClass().add("table-wrap");
        GridPane head = grid(12, 33, 20, 25, 10);
        head.getStyleClass().add("table-head");
        String[] headers = {"名称", "Base URLs（逗号分隔）", "API Key", "模型名", ""};
        for (int i = 0; i < headers.length; i++) {
            Label l = Ui.label(headers[i], "th");
            l.setMaxWidth(Double.MAX_VALUE);
            head.add(l, i, 0);
        }
        table.getChildren().addAll(head, upRows);

        body.getChildren().addAll(toolbar, table);
        return body;
    }

    private VBox aliasBody() {
        VBox body = bodyBox();
        Button add = Ui.button("+ 添加映射", null, "btn-secondary", "btn-sm");
        add.setOnAction(e -> {
            aliases.add(new AliasRow("", ""));
            renderAliases();
        });
        HBox toolbar = new HBox(8, add, Ui.label("模型名 corp/<别名> 对应到目标上游", "small-muted"));
        toolbar.setAlignment(Pos.CENTER_LEFT);

        VBox table = new VBox();
        table.getStyleClass().add("table-wrap");
        GridPane head = grid(30, 60, 10);
        head.getStyleClass().add("table-head");
        String[] headers = {"别名", "目标上游", ""};
        for (int i = 0; i < headers.length; i++) {
            Label l = Ui.label(headers[i], "th");
            l.setMaxWidth(Double.MAX_VALUE);
            head.add(l, i, 0);
        }
        table.getChildren().addAll(head, aliasRows);

        body.getChildren().addAll(toolbar, table);
        body.setMaxWidth(640);
        return body;
    }

    private VBox ruleBody() {
        VBox body = bodyBox();
        Button add = Ui.button("+ 添加规则", null, "btn-secondary", "btn-sm");
        add.setOnAction(e -> {
            rules.add(new RuleRow("", ""));
            renderRules();
        });
        HBox toolbar = new HBox(8, add, Ui.label("corp/auto 按关键词顺序匹配；命中即选对应别名", "small-muted"));
        toolbar.setAlignment(Pos.CENTER_LEFT);

        VBox table = new VBox();
        table.getStyleClass().add("table-wrap");
        GridPane head = grid(20, 70, 10);
        head.getStyleClass().add("table-head");
        String[] headers = {"目标别名", "匹配关键词（逗号分隔）", ""};
        for (int i = 0; i < headers.length; i++) {
            Label l = Ui.label(headers[i], "th");
            l.setMaxWidth(Double.MAX_VALUE);
            head.add(l, i, 0);
        }
        table.getChildren().addAll(head, ruleRows);

        body.getChildren().addAll(toolbar, table);
        return body;
    }

    // ------------------------------------------------------------------ 渲染行

    private void renderUps() {
        upRows.getChildren().clear();
        for (UpRow r : ups) {
            GridPane g = grid(12, 33, 20, 25, 10);
            g.getStyleClass().add("grid-row");

            TextField fName = cell(r.name, v -> r.name = v);
            TextField fUrls = cell(r.urls, v -> r.urls = v);
            fUrls.getStyleClass().add("td-mono");
            TextField fKey = cell(r.apiKey, v -> r.apiKey = v);
            TextField fModel = cell(r.model, v -> r.model = v);

            Button del = Ui.iconButton("x", "btn-ghost", "btn-sm");
            del.setOnAction(e -> {
                ups.remove(r);
                renderUps();
            });

            g.add(fName, 0, 0);
            g.add(fUrls, 1, 0);
            g.add(fKey, 2, 0);
            g.add(fModel, 3, 0);
            HBox delBox = new HBox(del);
            delBox.setAlignment(Pos.CENTER_RIGHT);
            g.add(delBox, 4, 0);
            upRows.getChildren().add(g);
        }
        upCount.setText(String.valueOf(ups.size()));
    }

    private void renderAliases() {
        aliasRows.getChildren().clear();
        for (AliasRow r : aliases) {
            GridPane g = grid(30, 60, 10);
            g.getStyleClass().add("grid-row");

            TextField fAlias = cell(r.alias, v -> r.alias = v);
            fAlias.getStyleClass().add("td-mono");
            TextField fTarget = cell(r.target, v -> r.target = v);
            fTarget.getStyleClass().add("td-mono");

            Button del = Ui.iconButton("x", "btn-ghost", "btn-sm");
            del.setOnAction(e -> {
                aliases.remove(r);
                renderAliases();
            });

            g.add(fAlias, 0, 0);
            g.add(fTarget, 1, 0);
            HBox delBox = new HBox(del);
            delBox.setAlignment(Pos.CENTER_RIGHT);
            g.add(delBox, 2, 0);
            aliasRows.getChildren().add(g);
        }
        aliasCount.setText(String.valueOf(aliases.size()));
    }

    private void renderRules() {
        ruleRows.getChildren().clear();
        for (RuleRow r : rules) {
            GridPane g = grid(20, 70, 10);
            g.getStyleClass().add("grid-row");

            TextField fAlias = cell(r.alias, v -> r.alias = v);
            fAlias.getStyleClass().add("td-mono");
            TextField fPatterns = cell(r.patterns, v -> r.patterns = v);

            Button del = Ui.iconButton("x", "btn-ghost", "btn-sm");
            del.setOnAction(e -> {
                rules.remove(r);
                renderRules();
            });

            g.add(fAlias, 0, 0);
            g.add(fPatterns, 1, 0);
            HBox delBox = new HBox(del);
            delBox.setAlignment(Pos.CENTER_RIGHT);
            g.add(delBox, 2, 0);
            ruleRows.getChildren().add(g);
        }
        ruleCount.setText(String.valueOf(rules.size()));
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

    private static TextField cell(String value, Consumer<String> onChange) {
        TextField tf = new TextField(value == null ? "" : value);
        tf.getStyleClass().add("input-cell");
        tf.setMaxWidth(Double.MAX_VALUE);
        GridPane.setHgrow(tf, Priority.ALWAYS);
        tf.textProperty().addListener((o, ov, nv) -> onChange.accept(nv));
        return tf;
    }

    // ------------------------------------------------------------------ 配置读写

    public void reloadFromConfig() {
        ModelsConfig c = win.ctx.configManager.get();
        ups.clear();
        for (Map.Entry<String, ModelsConfig.Upstream> e : c.upstreams.entrySet()) {
            ups.add(new UpRow(e.getKey(), e.getValue()));
        }
        aliases.clear();
        for (Map.Entry<String, String> e : c.aliases.entrySet()) {
            aliases.add(new AliasRow(e.getKey(), e.getValue()));
        }
        rules.clear();
        for (ModelsConfig.RouteRule r : c.rules) {
            rules.add(new RuleRow(r.alias, String.join(", ", r.patterns)));
        }
        renderUps();
        renderAliases();
        renderRules();
    }

    /**
     * 校验路由配置能否解析：别名目标必须是已存在的上游；
     * 规则别名、默认别名必须是已存在的别名或上游名。
     * 返回 null 表示有效，否则返回第一条错误说明。
     */
    private static String validateRoutes(Map<String, ModelsConfig.Upstream> ups,
                                         Map<String, String> aliases,
                                         List<ModelsConfig.RouteRule> rules,
                                         String defaultAlias) {
        if (ups.isEmpty()) {
            return "至少保留一个上游";
        }
        for (Map.Entry<String, String> e : aliases.entrySet()) {
            if (e.getValue() == null || e.getValue().isBlank()) {
                return "别名「" + e.getKey() + "」没有填目标上游";
            }
            if (!ups.containsKey(e.getValue())) {
                return "别名「" + e.getKey() + "」指向不存在的上游「" + e.getValue() + "」";
            }
        }
        for (ModelsConfig.RouteRule r : rules) {
            if (!aliases.containsKey(r.alias) && !ups.containsKey(r.alias)) {
                return "规则别名「" + r.alias + "」不存在（不是已定义的别名或上游）";
            }
        }
        if (defaultAlias == null || defaultAlias.isBlank()
                || (!aliases.containsKey(defaultAlias) && !ups.containsKey(defaultAlias))) {
            return "默认别名「" + defaultAlias + "」不存在（不是已定义的别名或上游）";
        }
        return null;
    }

    private void saveToConfig() {
        ModelsConfig c = win.ctx.configManager.get();

        Map<String, ModelsConfig.Upstream> newUps = new LinkedHashMap<>();
        for (UpRow r : ups) {
            if (r.name == null || r.name.isBlank()) {
                continue;
            }
            ModelsConfig.Upstream u = new ModelsConfig.Upstream();
            for (String s : (r.urls == null ? "" : r.urls).split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    u.base_urls.add(t);
                }
            }
            u.api_key = r.apiKey == null ? "" : r.apiKey.trim();
            u.model = r.model == null ? "" : r.model.trim();
            newUps.put(r.name.trim(), u);
        }

        Map<String, String> newAliases = new LinkedHashMap<>();
        for (AliasRow r : aliases) {
            if (r.alias == null || r.alias.isBlank()) {
                continue;
            }
            newAliases.put(r.alias.trim(), r.target == null ? "" : r.target.trim());
        }

        List<ModelsConfig.RouteRule> newRules = new ArrayList<>();
        for (RuleRow r : rules) {
            if (r.alias == null || r.alias.isBlank()) {
                continue;
            }
            ModelsConfig.RouteRule rr = new ModelsConfig.RouteRule();
            rr.alias = r.alias.trim();
            for (String s : (r.patterns == null ? "" : r.patterns).split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    rr.patterns.add(t);
                }
            }
            newRules.add(rr);
        }

        // 保存前校验：别名目标、规则别名、默认别名都必须能解析到有效上游，
        // 否则网关请求会 502；校验不过不改内存配置、不落盘
        String invalid = validateRoutes(newUps, newAliases, newRules, c.default_alias);
        if (invalid != null) {
            win.toast("配置无效，未保存：" + invalid, ToastHost.Kind.ERROR);
            return;
        }

        c.upstreams.clear();
        c.upstreams.putAll(newUps);
        c.aliases.clear();
        c.aliases.putAll(newAliases);
        c.rules.clear();
        c.rules.addAll(newRules);

        try {
            win.ctx.configManager.save();
            win.ctx.processManager.syncFromConfig();
            win.refreshStatusbar();
            win.toast("配置已保存，重启网关后生效", ToastHost.Kind.SUCCESS);
        } catch (Exception e) {
            win.toast("保存失败: " + Ui.message(e), ToastHost.Kind.ERROR);
        }
    }

    // ------------------------------------------------------------------ 行数据

    private static final class UpRow {
        String name;
        String urls;
        String apiKey;
        String model;

        UpRow(String name, ModelsConfig.Upstream u) {
            this.name = name;
            this.urls = u.base_urls == null ? "" : String.join(", ", u.base_urls);
            this.apiKey = u.api_key == null ? "" : u.api_key;
            this.model = u.model == null ? "" : u.model;
        }
    }

    private static final class AliasRow {
        String alias;
        String target;

        AliasRow(String alias, String target) {
            this.alias = alias;
            this.target = target;
        }
    }

    private static final class RuleRow {
        String alias;
        String patterns;

        RuleRow(String alias, String patterns) {
            this.alias = alias;
            this.patterns = patterns;
        }
    }
}
