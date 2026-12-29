package com.llmstack.client.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.awt.Desktop;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 轻量 UI 帮助方法。
 */
public final class Ui {
    private Ui() {
    }

    public static Label label(String text, String... classes) {
        Label l = new Label(text);
        for (String c : classes) {
            if (c != null && !c.isBlank()) {
                l.getStyleClass().add(c);
            }
        }
        return l;
    }

    /** 可伸缩的弹性空白 */
    public static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        r.setMinWidth(0);
        return r;
    }

    public static Region vspacer() {
        Region r = new Region();
        VBox.setVgrow(r, Priority.ALWAYS);
        return r;
    }

    public static Button button(String text, String icon, String... classes) {
        Button b = new Button(text);
        if (icon != null) {
            b.setGraphic(Icons.node(icon, 15));
        }
        for (String c : classes) {
            if (c != null && !c.isBlank()) {
                b.getStyleClass().add(c);
            }
        }
        b.setFocusTraversable(false);
        return b;
    }

    public static Button iconButton(String icon, String... classes) {
        Button b = new Button();
        b.setGraphic(Icons.node(icon, 16));
        b.getStyleClass().add("btn-icon");
        for (String c : classes) {
            if (c != null && !c.isBlank()) {
                b.getStyleClass().add(c);
            }
        }
        b.setFocusTraversable(false);
        return b;
    }

    public static HBox row(double spacing, Node... children) {
        HBox h = new HBox(spacing, children);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    public static String message(Throwable t) {
        Throwable cur = t;
        while (cur instanceof CompletionException || cur instanceof ExecutionException) {
            if (cur.getCause() == null) {
                break;
            }
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return (m == null || m.isBlank()) ? cur.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------ 文件系统打开

    public static void openFolder(Path dir) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
                new ProcessBuilder("explorer.exe", dir.toString()).start();
            }
        } catch (Exception ignored) {
        }
    }

    public static void openFile(Path file) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file.toFile());
                return;
            }
        } catch (Exception ignored) {
        }
        openFolder(file.getParent());
    }
}
