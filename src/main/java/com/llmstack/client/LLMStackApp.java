package com.llmstack.client;

import com.llmstack.client.core.AppContext;
import com.llmstack.client.ui.MainWindow;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.stage.Stage;

/**
 * LLMStack Client 启动入口。
 * 启动流程：初始化后端上下文（解压资源 / 定位 Python / 加载配置）
 * → 构建主窗口 → 按设置启动后端服务。
 */
public class LLMStackApp extends Application {
    public static final String VERSION = "1.0.0";

    private AppContext ctx;
    private MainWindow win;

    @Override
    public void start(Stage stage) {
        try {
            ctx = AppContext.bootstrap();
        } catch (Throwable t) {
            t.printStackTrace();
            Alert alert = new Alert(Alert.AlertType.ERROR);
            alert.setTitle("LLMStack Client");
            alert.setHeaderText("启动初始化失败");
            alert.setContentText(String.valueOf(t.getMessage()));
            alert.showAndWait();
            Platform.exit();
            return;
        }

        win = new MainWindow(ctx);
        Scene scene = new Scene(win.getRoot(), 1280, 800);
        win.bindScene(scene);

        stage.setTitle("LLMStack Client v" + VERSION);
        stage.setScene(scene);
        stage.setMinWidth(1024);
        stage.setMinHeight(700);
        stage.setWidth(1280);
        stage.setHeight(800);
        stage.show();

        stage.setOnCloseRequest(e -> {
            if (ctx != null) {
                ctx.shutdown();
            }
            Platform.exit();
        });

        if (ctx.settings.autoStart) {
            ctx.processManager.startAll();
        }
    }

    @Override
    public void stop() {
        if (ctx != null) {
            ctx.shutdown();
        }
    }
}
