package com.llmstack.client.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 通过 kb_bridge.py 调用 llmstack 知识库（stats / search / ingest）。
 */
public class KnowledgeService {
    public record Stats(int docs, int chunks, long sizeBytes) {
    }

    public record Hit(int id, String title, String source, double score, String text) {
    }

    private final Path python;
    private final Path bridge;
    private final Path backendDir;
    private final Path dbPath;
    private final ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicReference<Stats> lastStats = new AtomicReference<>();

    public KnowledgeService(Path python, Path bridge, Path backendDir, Path dbPath) {
        this.python = python;
        this.bridge = bridge;
        this.backendDir = backendDir;
        this.dbPath = dbPath;
    }

    public Path dbPath() {
        return dbPath;
    }

    public Stats cachedStats() {
        return lastStats.get();
    }

    public void close() {
        exec.shutdownNow();
    }

    private List<String> baseCmd() {
        List<String> cmd = new ArrayList<>();
        cmd.add(python.toString());
        cmd.add("-X");
        cmd.add("utf8");
        cmd.add(bridge.toString());
        cmd.add("--backend");
        cmd.add(backendDir.toString());
        return cmd;
    }

    private static void applyEnv(ProcessBuilder pb) {
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        pb.environment().put("PYTHONUTF8", "1");
    }

    private String runForJson(List<String> cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        applyEnv(pb);
        Process p = pb.start();

        CompletableFuture<String> outFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, exec);

        boolean done = p.waitFor(60, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            throw new IOException("bridge 执行超时");
        }
        String out = outFuture.get(5, TimeUnit.SECONDS);

        for (String line : out.split("\\R")) {
            String s = line.trim();
            if (!(s.startsWith("{") || s.startsWith("["))) {
                continue;
            }
            try {
                JsonNode j = Json.MAPPER.readTree(s);
                if (j.isObject() && j.has("error")) {
                    throw new IOException(j.get("error").asText());
                }
                return s;
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().contains("error")) {
                    throw e;
                }
            }
        }
        throw new IOException("bridge 无有效输出: " + truncate(out, 300));
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public CompletableFuture<Stats> stats() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (python == null) {
                    throw new IOException("未找到 Python 解释器");
                }
                List<String> cmd = baseCmd();
                cmd.add("stats");
                cmd.add("--db");
                cmd.add(dbPath.toString());
                JsonNode j = Json.MAPPER.readTree(runForJson(cmd));
                Stats s = new Stats(j.path("docs").asInt(), j.path("chunks").asInt(),
                        j.path("size_bytes").asLong());
                lastStats.set(s);
                return s;
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, exec);
    }

    public CompletableFuture<List<Hit>> search(String query, int top) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (python == null) {
                    throw new IOException("未找到 Python 解释器");
                }
                List<String> cmd = baseCmd();
                cmd.add("search");
                cmd.add("--db");
                cmd.add(dbPath.toString());
                cmd.add("--query");
                cmd.add(query);
                cmd.add("--top");
                cmd.add(String.valueOf(top));
                JsonNode arr = Json.MAPPER.readTree(runForJson(cmd));
                List<Hit> hits = new ArrayList<>();
                if (arr.isArray()) {
                    for (JsonNode h : arr) {
                        hits.add(new Hit(
                                h.path("id").asInt(),
                                h.path("title").asText(""),
                                h.path("source").asText(""),
                                h.path("score").asDouble(),
                                h.path("text").asText("")));
                    }
                }
                return hits;
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, exec);
    }

    public IngestHandle ingest(String root, String glob, double maxMb,
                               Consumer<JsonNode> onEvent, Consumer<Throwable> onError) {
        if (python == null) {
            onError.accept(new IOException("未找到 Python 解释器"));
            return null;
        }
        List<String> cmd = baseCmd();
        cmd.add("ingest");
        cmd.add("--db");
        cmd.add(dbPath.toString());
        cmd.add("--root");
        cmd.add(root);
        cmd.add("--glob");
        cmd.add(glob);
        cmd.add("--max-mb");
        cmd.add(String.valueOf(maxMb));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        applyEnv(pb);

        final Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            onError.accept(e);
            return null;
        }

        Thread.ofVirtual().name("kb-ingest").start(() -> {
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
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
                    if (j.has("error")) {
                        onError.accept(new IOException(j.get("error").asText()));
                    }
                    onEvent.accept(j);
                }
                p.waitFor();
            } catch (Throwable t) {
                onError.accept(t);
            }
        });

        return new IngestHandle(p);
    }

    public static final class IngestHandle {
        private final Process process;

        IngestHandle(Process process) {
            this.process = process;
        }

        public void cancel() {
            process.destroy();
        }
    }
}
