package com.llmstack.client.ui;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * 右下角 Toast 通知宿主。
 */
public class ToastHost extends VBox {
    public enum Kind { SUCCESS, ERROR, WARNING, INFO }

    public ToastHost() {
        setSpacing(8);
        setAlignment(Pos.BOTTOM_RIGHT);
        setPickOnBounds(false);
        setFillWidth(false);
    }

    public void show(String message, Kind kind) {
        String css = kind.name().toLowerCase();
        String icon = switch (kind) {
            case SUCCESS -> "check";
            case ERROR -> "x-circle";
            case WARNING -> "alert";
            case INFO -> "info";
        };

        HBox toast = new HBox(8);
        toast.setAlignment(Pos.CENTER_LEFT);
        toast.getStyleClass().addAll("toast", css);

        StackPane ic = Icons.node(icon, 16);
        ic.getStyleClass().add("toast-icon-" + css);

        Label text = new Label(message);
        text.setWrapText(true);
        text.setMaxWidth(380);
        text.getStyleClass().add("toast-text");

        toast.getChildren().addAll(ic, text);
        getChildren().add(toast);

        FadeTransition in = new FadeTransition(Duration.millis(200), toast);
        in.setFromValue(0);
        in.setToValue(1);
        in.play();

        PauseTransition wait = new PauseTransition(Duration.millis(2600));
        wait.setOnFinished(e -> {
            FadeTransition out = new FadeTransition(Duration.millis(200), toast);
            out.setToValue(0);
            out.setOnFinished(x -> getChildren().remove(toast));
            out.play();
        });
        wait.play();
    }
}
