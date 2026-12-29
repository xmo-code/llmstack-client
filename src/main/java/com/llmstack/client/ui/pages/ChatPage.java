package com.llmstack.client.ui.pages;

import com.llmstack.client.api.GatewayClient;
import com.llmstack.client.api.GatewayClient.ChatHandle;
import com.llmstack.client.api.GatewayClient.ChatMessage;
import com.llmstack.client.config.ModelsConfig;
import com.llmstack.client.ui.MainWindow;
import com.llmstack.client.ui.MarkdownRenderer;
import com.llmstack.client.ui.Ui;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 聊天页：模型选择 + 消息流（Markdown 渲染）+ SSE 流式输出 + 停止/清空。
 */
public class ChatPage extends BorderPane {
    private final MainWindow win;
    private final ComboBox<String> modelCombo = new ComboBox<>();
    private final VBox messagesBox = new VBox(14);
    private final ScrollPane scroll = new ScrollPane();
    private final TextArea input = new TextArea();
    private final Button sendBtn = Ui.button("发送", null, "btn-primary", "btn-sm");
    private final Button stopBtn = Ui.button("停止", null, "btn-secondary", "btn-sm");
    private final Label gwHint = Ui.label("", "small-muted");

    private final List<ChatMessage> history = new ArrayList<>();
    private final AtomicBoolean renderPending = new AtomicBoolean(false);
    private final DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm:ss");

    private AssistantView currentAssistant;
    private ChatHandle handle;
    private boolean streaming = false;
    private long generation = 0;

    public ChatPage(MainWindow win) {
        this.win = win;
        setPadding(new Insets(16));

        // ---- toolbar
        Label modelLabel = Ui.label("模型", "small-muted");
        modelCombo.setPrefWidth(230);
        modelCombo.setMaxWidth(230);
        Button clearBtn = Ui.button("清空对话", null, "btn-secondary", "btn-sm");
        clearBtn.setOnAction(e -> clear());

        gwHint.setText("网关 " + win.ctx.gatewayClient().baseUrl() + "/v1 · SSE 流式");
        HBox toolbar = new HBox(8, modelLabel, modelCombo, Ui.spacer(), gwHint, clearBtn);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("chat-toolbar");
        setTop(toolbar);

        // ---- messages
        messagesBox.setPadding(new Insets(4, 2, 8, 2));
        messagesBox.setFillWidth(true);
        scroll.setContent(messagesBox);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("chat-scroll");
        setCenter(scroll);
        BorderPane.setMargin(scroll, new Insets(8, 0, 8, 0));

        // ---- input
        input.setPrefRowCount(2);
        input.setWrapText(true);
        input.setMaxHeight(140);
        input.setPromptText("输入消息…（Enter 发送，Shift+Enter 换行）");
        input.getStyleClass().add("textarea");
        input.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER && !e.isShiftDown()) {
                e.consume();
                send();
            }
        });
        HBox inputRow = new HBox(input);
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setMaxWidth(Double.MAX_VALUE);

        stopBtn.setDisable(true);
        sendBtn.setOnAction(e -> send());
        stopBtn.setOnAction(e -> stop());

        Label hint = Ui.label("Enter 发送 · Shift+Enter 换行", "small-muted");
        HBox actions = new HBox(8, hint, Ui.spacer(), stopBtn, sendBtn);
        actions.setAlignment(Pos.CENTER_LEFT);

        VBox inputArea = new VBox(8, inputRow, actions);
        inputArea.getStyleClass().add("chat-input-area");
        setBottom(inputArea);

        refreshModels();
        addWelcome();
    }

    public void refreshModels() {
        ModelsConfig c = win.ctx.configManager.get();
        String prev = modelCombo.getValue();
        List<String> items = new ArrayList<>();
        items.add("corp/auto");
        for (String a : c.aliases.keySet()) {
            if (!"auto".equals(a)) {
                items.add("corp/" + a);
            }
        }
        modelCombo.getItems().setAll(items);
        if (prev != null && items.contains(prev)) {
            modelCombo.setValue(prev);
        } else {
            modelCombo.setValue("corp/auto");
        }
    }

    public void onShown() {
        refreshModels();
        gwHint.setText("网关 " + win.ctx.gatewayClient().baseUrl() + "/v1 · SSE 流式");
        scrollBottom();
    }

    private void addWelcome() {
        AssistantView v = new AssistantView(
                "你好！我是 LLMStack 助手。\n\n当前连接的是内网模型网关，回复由上游模型生成。\n\n你可以试试：\n- 问「网关连不上怎么办」\n- 让我写一段 Python 代码\n- 讨论「架构设计」",
                false);
        messagesBox.getChildren().add(v.row);
    }

    // ------------------------------------------------------------------ 发送 / 停止

    private void send() {
        if (streaming) {
            return;
        }
        String text = input.getText() == null ? "" : input.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        input.clear();

        appendUser(text);
        history.add(new ChatMessage("user", text));

        final long gen = ++generation;
        streaming = true;
        sendBtn.setDisable(true);
        stopBtn.setDisable(false);

        AssistantView av = new AssistantView("", true);
        currentAssistant = av;
        messagesBox.getChildren().add(av.row);
        scrollBottom();

        String model = modelCombo.getValue() == null ? "corp/auto" : modelCombo.getValue();
        List<ChatMessage> msgs = new ArrayList<>(history);

        try {
            handle = win.ctx.gatewayClient().streamChat(model, msgs, 0.3, 2048,
                    tok -> Platform.runLater(() -> {
                        if (gen != generation) {
                            return;
                        }
                        AssistantView cur = currentAssistant;
                        if (cur != null) {
                            cur.append(tok);
                        }
                    }),
                    result -> Platform.runLater(() -> {
                        if (gen != generation) {
                            return;
                        }
                        AssistantView cur = currentAssistant;
                        if (cur != null) {
                            cur.streaming = false;
                            cur.renderBubble();
                            history.add(new ChatMessage("assistant", cur.raw.toString()));
                        }
                        finishStreaming();
                    }),
                    err -> Platform.runLater(() -> {
                        if (gen != generation) {
                            return;
                        }
                        AssistantView cur = currentAssistant;
                        if (cur != null && cur.raw.length() == 0) {
                            messagesBox.getChildren().remove(cur.row);
                            currentAssistant = null;
                        } else if (cur != null) {
                            cur.streaming = false;
                            cur.renderBubble();
                            if (cur.raw.length() > 0) {
                                history.add(new ChatMessage("assistant", cur.raw.toString()));
                            }
                        }
                        addSystem("请求失败: " + Ui.message(err));
                        finishStreaming();
                    }));
        } catch (Exception e) {
            addSystem("请求失败: " + Ui.message(e));
            finishStreaming();
        }
    }

    private void stop() {
        if (!streaming) {
            return;
        }
        generation++;
        if (handle != null) {
            handle.cancel();
            handle = null;
        }
        streaming = false;
        sendBtn.setDisable(false);
        stopBtn.setDisable(true);

        AssistantView a = currentAssistant;
        if (a != null) {
            a.streaming = false;
            a.renderBubble();
            if (a.raw.length() > 0) {
                history.add(new ChatMessage("assistant", a.raw.toString()));
            }
            currentAssistant = null;
        }
        addSystem("已停止生成");
    }

    private void finishStreaming() {
        streaming = false;
        sendBtn.setDisable(false);
        stopBtn.setDisable(true);
        handle = null;
        currentAssistant = null;
        scrollBottom();
    }

    private void clear() {
        if (streaming) {
            stop();
        }
        messagesBox.getChildren().clear();
        history.clear();
        currentAssistant = null;
        addSystem("对话已清空");
    }

    // ------------------------------------------------------------------ 消息节点

    private void appendUser(String text) {
        StackPane av = avatar("我", "avatar-user");
        HBox meta = new HBox(6,
                Ui.label(now(), "msg-time"),
                Ui.label("用户", "msg-who"),
                av);
        meta.setAlignment(Pos.CENTER_RIGHT);

        Label content = new Label(text);
        content.setWrapText(true);
        content.setMaxWidth(Double.MAX_VALUE);
        content.getStyleClass().add("bubble-user-text");

        VBox bubble = new VBox(content);
        bubble.getStyleClass().add("bubble-user");
        bubble.maxWidthProperty().bind(scroll.widthProperty().multiply(0.72));

        VBox col = new VBox(5, meta, bubble);
        col.setAlignment(Pos.TOP_RIGHT);
        HBox row = new HBox(col);
        row.setAlignment(Pos.TOP_RIGHT);
        messagesBox.getChildren().add(row);
        scrollBottom();
    }

    private void addSystem(String text) {
        Label l = Ui.label(text, "bubble-system");
        HBox row = new HBox(l);
        row.setAlignment(Pos.CENTER);
        messagesBox.getChildren().add(row);
        scrollBottom();
    }

    private StackPane avatar(String txt, String cls) {
        Label l = new Label(txt);
        l.getStyleClass().add("avatar-text");
        StackPane p = new StackPane(l);
        p.getStyleClass().addAll("avatar", cls);
        p.setMinSize(22, 22);
        p.setPrefSize(22, 22);
        p.setMaxSize(22, 22);
        return p;
    }

    private String now() {
        return LocalTime.now().format(tf);
    }

    private void scrollBottom() {
        Platform.runLater(() -> scroll.setVvalue(1.0));
    }

    private void scheduleRender() {
        if (!renderPending.compareAndSet(false, true)) {
            return;
        }
        Platform.runLater(() -> {
            renderPending.set(false);
            AssistantView cur = currentAssistant;
            if (cur != null) {
                cur.renderBubble();
            }
            scrollBottom();
        });
    }

    /**
     * 助手消息视图：raw 累积原文，bubble 内按 Markdown 渲染。
     */
    private final class AssistantView {
        final HBox row;
        final VBox bubble;
        final StringBuilder raw = new StringBuilder();
        volatile boolean streaming = false;

        AssistantView(String initial, boolean streaming) {
            this.streaming = streaming;
            raw.append(initial == null ? "" : initial);

            StackPane av = avatar("AI", "avatar-ai");
            HBox meta = new HBox(6, av, Ui.label("助手", "msg-who"), Ui.label(now(), "msg-time"));
            meta.setAlignment(Pos.CENTER_LEFT);

            bubble = new VBox(4);
            bubble.getStyleClass().add("bubble-assistant");
            bubble.maxWidthProperty().bind(scroll.widthProperty().multiply(0.72));
            renderBubble();

            VBox col = new VBox(5, meta, bubble);
            row = new HBox(col);
            row.setAlignment(Pos.TOP_LEFT);
        }

        void append(String tok) {
            raw.append(tok);
            scheduleRender();
        }

        void renderBubble() {
            bubble.getChildren().setAll(MarkdownRenderer.render(raw.toString()));
            if (streaming) {
                Label cursor = Ui.label("▌", "stream-cursor");
                HBox line = new HBox(cursor);
                line.setAlignment(Pos.CENTER_LEFT);
                bubble.getChildren().add(line);
            }
        }
    }
}
