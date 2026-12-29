package com.llmstack.client;

import javafx.application.Application;

/**
 * 非 Application 主类，允许 JavaFX 以 classpath 方式（非模块化）启动。
 */
public final class Launcher {
    private Launcher() {
    }

    public static void main(String[] args) {
        Application.launch(LLMStackApp.class, args);
    }
}
