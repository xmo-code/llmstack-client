package com.llmstack.client.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.llmstack.client.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 网关 HTTP/SSE 客户端。
 * baseUrl 形如 http://127.0.0.1:8080（不含 /v1），请求路径显式写全。
 */
public class GatewayClient {
    private final HttpClient http;
    private final String baseUrl;
    private final String apiKey;

    public GatewayClient(String baseUrl, String apiKey, InetSocketAddress httpProxy) {
        String b = baseUrl;
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        this.baseUrl = b;
        this.apiKey = apiKey == null ? "" : apiKey;

        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5));
        if (httpProxy != null) {
            builder.proxy(ProxySelector.of(httpProxy));
        }
        this.http = builder.build();
    }

    public String baseUrl() {
        return baseUrl;
    }

    private HttpRequest.Builder request(String path, boolean json) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path));
        if (json) {
            b.header("Content-Type", "application/json");
        }
        if (!apiKey.isEmpty()) {
            b.header("Authorization", "Bearer " + apiKey);
        }
        return b;
    }

    public CompletableFuture<JsonNode> getJson(String path, Duration timeout) {
        HttpRequest req = request(path, false).GET().timeout(timeout).build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(resp -> {
                    if (resp.statusCode() != 200) {
                        throw new RuntimeException("HTTP " + resp.statusCode());
                    }
                    try {
                        return Json.MAPPER.readTree(resp.body());
                    } catch (IOException e) {
                        throw new RuntimeException("响应解析失败: " + e.getMessage(), e);
                    }
                });
    }

    public CompletableFuture<Boolean> health() {
        return getJson("/health", Duration.ofSeconds(3))
                .thenApply(j -> j.path("ok").asBoolean(false));
    }

    public CompletableFuture<JsonNode> stats() {
        return getJson("/stats", Duration.ofSeconds(8));
    }

    public CompletableFuture<JsonNode> listModels() {
        return getJson("/v1/models", Duration.ofSeconds(8));
    }

    /**
     * 流式对话。回调在后台线程触发，调用方自行切回 UI 线程。
     */
    public ChatHandle streamChat(String model, List<ChatMessage> messages, double temperature, int maxTokens,
                                 Consumer<String> onToken,
                                 Consumer<ChatResult> onDone,
                                 Consumer<Throwable> onError) {
        ChatHandle handle = new ChatHandle();

        ObjectNode body = Json.MAPPER.createObjectNode();
        body.put("model", model);
        ArrayNode arr = body.putArray("messages");
        for (ChatMessage m : messages) {
            ObjectNode mn = arr.addObject();
            mn.put("role", m.role());
            mn.put("content", m.content());
        }
        body.put("stream", true);
        body.put("temperature", temperature);
        body.put("max_tokens", maxTokens);

        final String json;
        try {
            json = Json.MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            onError.accept(e);
            return handle;
        }

        HttpRequest req = request("/v1/chat/completions", true)
                .header("Accept", "text/event-stream")
                .timeout(Duration.ofMinutes(10))
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();

        Thread.ofVirtual().name("chat-stream").start(() -> {
            InputStream in = null;
            try {
                HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                in = resp.body();
                handle.setInputStream(in);

                if (resp.statusCode() != 200) {
                    String errBody;
                    try {
                        errBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    } catch (Exception e2) {
                        errBody = "";
                    }
                    if (!handle.cancelled.get()) {
                        onError.accept(new IOException("HTTP " + resp.statusCode() + ": " + errBody));
                    }
                    return;
                }

                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                StringBuilder content = new StringBuilder();
                int promptTokens = 0;
                int completionTokens = 0;
                String finishReason = null;

                String line;
                while (!handle.cancelled.get() && (line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if (data.isEmpty()) {
                        continue;
                    }
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    JsonNode obj = Json.MAPPER.readTree(data);
                    JsonNode error = obj.get("error");
                    if (error != null && !error.isNull()) {
                        throw new IOException("gateway error: " + error);
                    }
                    JsonNode choices = obj.path("choices");
                    if (choices.isArray()) {
                        for (JsonNode ch : choices) {
                            JsonNode delta = ch.path("delta");
                            if (delta.has("content") && !delta.get("content").isNull()) {
                                String tok = delta.get("content").asText("");
                                if (!tok.isEmpty()) {
                                    content.append(tok);
                                    onToken.accept(tok);
                                }
                            }
                            JsonNode fr = ch.get("finish_reason");
                            if (fr != null && !fr.isNull()) {
                                finishReason = fr.asText();
                            }
                        }
                    }
                    JsonNode usage = obj.get("usage");
                    if (usage != null && !usage.isNull()) {
                        promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                        completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                    }
                }

                if (!handle.cancelled.get()) {
                    onDone.accept(new ChatResult(content.toString(), finishReason,
                            promptTokens, completionTokens));
                }
            } catch (Throwable t) {
                if (!handle.cancelled.get()) {
                    onError.accept(t);
                }
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        });

        return handle;
    }

    public record ChatMessage(String role, String content) {
    }

    public record ChatResult(String content, String finishReason, int promptTokens, int completionTokens) {
    }

    public static final class ChatHandle {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile InputStream in;

        void setInputStream(InputStream in) {
            this.in = in;
            if (cancelled.get()) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }

        public void cancel() {
            cancelled.set(true);
            InputStream s = in;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }
    }
}
