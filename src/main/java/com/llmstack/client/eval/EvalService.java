package com.llmstack.client.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 调用 llmstack/bench/eval.py 做模型评测：逐行读取 JSON 事件流。
 */
public class EvalService {
    private final Path python;
    private final Path backendDir;

    public EvalService(Path python, Path backendDir) {
        this.python = python;
        this.backendDir = backendDir;
    }

    public EvalHandle start(String url, String key, List<String> models, List<String> dimensions,
                            boolean quick, int timeoutSec, int maxTokens, String reportPath,
                            Consumer<JsonNode> onEvent,
                            Consumer<Throwable> onError,
                            Consumer<Integer> onExit) {
        if (python == null) {
            onError.accept(new IOException("未找到 Python 解释器"));
            return null;
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(python.toString());
        cmd.add("-X");
        cmd.add("utf8");
        cmd.add(backendDir.resolve("bench").resolve("eval.py").toString());
        cmd.add("--url");
        cmd.add(url);
        cmd.add("--key");
        cmd.add(key == null ? "" : key);
        cmd.add("--models");
        cmd.add(String.join(",", models));
        cmd.add("--dimensions");
        cmd.add(String.join(",", dimensions));
        cmd.add("--mode");
        cmd.add(quick ? "quick" : "standard");
        cmd.add("--timeout");
        cmd.add(String.valueOf(timeoutSec));
        cmd.add("--max-tokens");
        cmd.add(String.valueOf(maxTokens));
        if (reportPath != null && !reportPath.isBlank()) {
            cmd.add("--out");
            cmd.add(reportPath);
        }

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        pb.environment().put("PYTHONUTF8", "1");

        final Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            onError.accept(e);
            return null;
        }

        Thread.ofVirtual().name("eval-stream").start(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String s = line.trim();
                    if (!s.startsWith("{")) {
                        continue;
                    }
                    JsonNode j;
                    try {
                        j = Json.MAPPER.readTree(s);
                    } catch (Exception e) {
                        continue;
                    }
                    onEvent.accept(j);
                }
                int code = p.waitFor();
                if (onExit != null) {
                    onExit.accept(code);
                }
            } catch (Throwable t) {
                onError.accept(t);
            }
        });

        return new EvalHandle(p);
    }

    public static final class EvalHandle {
        private final Process process;

        EvalHandle(Process process) {
            this.process = process;
        }

        public void cancel() {
            process.destroy();
        }
    }
}
