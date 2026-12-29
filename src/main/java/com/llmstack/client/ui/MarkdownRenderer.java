package com.llmstack.client.ui;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 Markdown 渲染器（聊天消息用）：
 * 支持围栏代码块、行内代码、加粗、标题（1-3 级）、无序列表与段落。
 */
public final class MarkdownRenderer {
    private MarkdownRenderer() {
    }

    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.*)$");
    private static final Pattern LIST = Pattern.compile("^\\s*[-*]\\s+(.*)$");

    public static Node render(String md) {
        VBox root = new VBox(6);
        root.getStyleClass().add("md");

        String[] lines = (md == null ? "" : md).split("\n", -1);

        StringBuilder para = new StringBuilder();
        List<String> listItems = new ArrayList<>();
        StringBuilder code = new StringBuilder();
        boolean inCode = false;

        for (String line : lines) {
            if (inCode) {
                if (line.trim().startsWith("```")) {
                    root.getChildren().add(codeBlock(code.toString()));
                    code.setLength(0);
                    inCode = false;
                } else {
                    code.append(line).append('\n');
                }
                continue;
            }

            String trimmed = line.trim();

            if (trimmed.startsWith("```")) {
                flushPara(root, para);
                flushList(root, listItems);
                inCode = true;
                continue;
            }

            if (trimmed.isEmpty()) {
                flushPara(root, para);
                flushList(root, listItems);
                continue;
            }

            Matcher h = HEADING.matcher(trimmed);
            if (h.matches()) {
                flushPara(root, para);
                flushList(root, listItems);
                Label hl = new Label(h.group(2));
                int level = h.group(1).length();
                hl.getStyleClass().add("md-h" + level);
                hl.setWrapText(true);
                hl.setMaxWidth(Double.MAX_VALUE);
                root.getChildren().add(hl);
                continue;
            }

            Matcher li = LIST.matcher(line);
            if (li.matches()) {
                flushPara(root, para);
                listItems.add(li.group(1));
                continue;
            }

            flushList(root, listItems);
            if (para.length() > 0) {
                para.append('\n');
            }
            para.append(line);
        }

        if (inCode) {
            root.getChildren().add(codeBlock(code.toString()));
        }
        flushPara(root, para);
        flushList(root, listItems);

        if (root.getChildren().isEmpty()) {
            root.getChildren().add(new Label(""));
        }
        return root;
    }

    private static void flushPara(VBox root, StringBuilder para) {
        if (para.length() == 0) {
            return;
        }
        String text = para.toString().trim();
        para.setLength(0);
        if (text.isEmpty()) {
            return;
        }
        TextFlow flow = new TextFlow();
        flow.setLineSpacing(4);
        flow.getStyleClass().add("md-para");
        inline(flow, text);
        root.getChildren().add(flow);
    }

    private static void flushList(VBox root, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        TextFlow flow = new TextFlow();
        flow.setLineSpacing(4);
        flow.getStyleClass().add("md-list");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                flow.getChildren().add(new Text("\n"));
            }
            Text bullet = new Text("• ");
            bullet.getStyleClass().add("md-bullet");
            flow.getChildren().add(bullet);
            inline(flow, items.get(i));
        }
        items.clear();
        root.getChildren().add(flow);
    }

    private static void inline(TextFlow flow, String text) {
        int i = 0;
        while (i < text.length()) {
            int boldStart = text.indexOf("**", i);
            int codeStart = text.indexOf("`", i);
            if (boldStart < 0 && codeStart < 0) {
                addText(flow, text.substring(i), false);
                break;
            }
            boolean isBold = boldStart >= 0 && (codeStart < 0 || boldStart < codeStart);
            int next = isBold ? boldStart : codeStart;
            if (next > i) {
                addText(flow, text.substring(i, next), false);
            }
            if (isBold) {
                int end = text.indexOf("**", next + 2);
                if (end < 0) {
                    addText(flow, text.substring(next), false);
                    break;
                }
                addText(flow, text.substring(next + 2, end), true);
                i = end + 2;
            } else {
                int end = text.indexOf("`", next + 1);
                if (end < 0) {
                    addText(flow, text.substring(next), false);
                    break;
                }
                Label code = new Label(text.substring(next + 1, end));
                code.getStyleClass().add("md-inline-code");
                flow.getChildren().add(code);
                i = end + 1;
            }
        }
    }

    private static void addText(TextFlow flow, String s, boolean bold) {
        if (s == null || s.isEmpty()) {
            return;
        }
        Text t = new Text(s);
        t.getStyleClass().add("md-text");
        if (bold) {
            t.getStyleClass().add("md-bold");
        }
        flow.getChildren().add(t);
    }

    private static Node codeBlock(String code) {
        Label l = new Label(code.stripTrailing());
        l.getStyleClass().add("code-text");
        l.setWrapText(true);
        l.setMaxWidth(Double.MAX_VALUE);
        VBox box = new VBox(l);
        box.getStyleClass().add("code-block");
        return box;
    }
}
