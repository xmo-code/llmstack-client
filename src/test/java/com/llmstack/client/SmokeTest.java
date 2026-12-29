package com.llmstack.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.llmstack.client.api.GatewayClient;
import com.llmstack.client.backend.ProcessManager;
import com.llmstack.client.core.AppContext;
import com.llmstack.client.kb.KnowledgeService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 后端冒烟测试（不依赖 JavaFX）：
 * 启动 4 个模拟模型 + 网关 → 健康检查 → 流式对话 → /stats → 知识库检索/摄取 → 全部停止。
 */
public class SmokeTest {
    public static void main(String[] args) throws Exception {
        Path workDir = Path.of(System.getProperty("user.dir"), "run-test").toAbsolutePath();
        System.setProperty("llmstack.workDir", workDir.toString());

        AppContext ctx = AppContext.bootstrap();
        System.out.println("[test] workDir  = " + ctx.workDir);
        System.out.println("[test] backend  = " + ctx.backendDir);
        System.out.println("[test] python   = " + ctx.pythonExe);
        System.out.println("[test] bridge   = " + Files.exists(ctx.bridgeScript));

        boolean ok = true;

        try {
            ctx.processManager.startAll();

            long deadline = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < deadline) {
                boolean allRunning = ctx.processManager.services().stream()
                        .allMatch(s -> s.status == ProcessManager.Status.RUNNING);
                if (allRunning) {
                    break;
                }
                Thread.sleep(500);
            }

            for (ProcessManager.Service s : ctx.processManager.services()) {
                System.out.printf("[test] service %-14s %-8s port=%d pid=%d detail=%s%n",
                        s.id, s.status, s.port, s.pid, s.detail);
                if (s.status != ProcessManager.Status.RUNNING) {
                    ok = false;
                }
            }

            GatewayClient gw = ctx.gatewayClient();
            Boolean health = gw.health().get(5, TimeUnit.SECONDS);
            System.out.println("[test] gateway health = " + health);
            ok &= Boolean.TRUE.equals(health);

            // ---- 流式对话
            List<GatewayClient.ChatMessage> messages = new ArrayList<>();
            messages.add(new GatewayClient.ChatMessage("user", "写个函数"));

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> content = new AtomicReference<>("");
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicBoolean gotToken = new AtomicBoolean(false);

            gw.streamChat("corp/auto", messages, 0.3, 32,
                    tok -> gotToken.set(true),
                    result -> {
                        content.set(result.content());
                        done.countDown();
                    },
                    err -> {
                        error.set(err);
                        done.countDown();
                    });

            boolean finished = done.await(30, TimeUnit.SECONDS);
            System.out.println("[test] stream finished=" + finished
                    + " tokens=" + gotToken.get()
                    + " contentLen=" + content.get().length()
                    + " error=" + error.get());
            System.out.println("[test] content = " + content.get().substring(0, Math.min(80, content.get().length())));
            ok &= finished && gotToken.get() && error.get() == null && !content.get().isEmpty();

            // ---- /stats（网关在 [DONE] 后才落库，留一点时间）
            JsonNode stats = null;
            for (int i = 0; i < 10; i++) {
                Thread.sleep(300);
                stats = gw.stats().get(5, TimeUnit.SECONDS);
                if (stats.path("models").size() > 0) {
                    break;
                }
            }
            System.out.println("[test] stats = " + stats);
            ok &= stats != null && stats.path("models").size() > 0;

            // ---- 知识库
            if (ctx.pythonExe != null) {
                Path docs = ctx.workDir.resolve("docs");
                Files.createDirectories(docs);
                Files.writeString(docs.resolve("部署手册.md"),
                        "# 内网模型网关部署手册\n\n## 启动步骤\n1. 修改 config/models.json 填入上游地址\n2. 启动网关\n\n## 常见问题\n- 上游连接超时：检查端口与防火墙\n");
                Files.writeString(docs.resolve("架构设计.md"),
                        "# 多智能体架构设计\n\n本方案采用 router + 专职子代理模式：router 总调度，coder 编码，architect 推理。\n");

                KnowledgeService kb = ctx.knowledge;
                KnowledgeService.Stats before = kb.stats().get(30, TimeUnit.SECONDS);
                System.out.println("[test] kb stats before = " + before);

                CountDownLatch ingestDone = new CountDownLatch(1);
                AtomicReference<JsonNode> doneEvent = new AtomicReference<>();
                AtomicReference<Throwable> ingestErr = new AtomicReference<>();
                kb.ingest(docs.toString(), "*", 20,
                        j -> {
                            if ("done".equals(j.path("type").asText())) {
                                doneEvent.set(j);
                                ingestDone.countDown();
                            }
                        },
                        e -> {
                            ingestErr.set(e);
                            ingestDone.countDown();
                        });
                boolean ingested = ingestDone.await(30, TimeUnit.SECONDS);
                System.out.println("[test] ingest done=" + ingested + " event=" + doneEvent.get()
                        + " err=" + ingestErr.get());
                ok &= ingested && doneEvent.get() != null;

                List<KnowledgeService.Hit> hits = kb.search("网关连不上怎么办", 3).get(30, TimeUnit.SECONDS);
                System.out.println("[test] kb hits = " + hits.size());
                for (KnowledgeService.Hit h : hits) {
                    System.out.println("[test]   hit " + h.title() + " score=" + h.score()
                            + " text=" + h.text().substring(0, Math.min(40, h.text().length())));
                }
                ok &= !hits.isEmpty();
            } else {
                System.out.println("[test] python not found, skip kb tests");
                ok = false;
            }

        } finally {
            ctx.processManager.stopAll();
            Thread.sleep(600);
            ctx.shutdown();
        }

        System.out.println(ok ? "[test] RESULT: PASS" : "[test] RESULT: FAIL");
        System.exit(ok ? 0 : 1);
    }
}
