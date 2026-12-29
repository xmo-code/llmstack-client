# LLMStack Client

我自己用的小工具。手里有几个模型接口，写代码时想让 opencode 按任务自动选模型：
写代码的走代码模型，问原理的走推理模型，塞长文档的走长上下文，闲聊走便宜快的。
这个项目就是干这个的：一个本地网关做路由，一个桌面客户端管配置、跑评测、看路由。

## 怎么用

打开客户端，工作台就三步：

1. 填上游 API 地址和 key（OpenAI 兼容接口就行），点「拉取模型」，勾选要用的模型；
2. 点「一键评测全部」，同一套题跑一遍，看每个模型逻辑、数学、代码、指令、中文、长上下文各多少分；
3. 评测完自动按分数规划路由（fast / coder / reasoner / longctx 各选一个），点「应用路由并重启网关」。

然后 opencode 里选 `corp/auto` 就行，网关会按消息长度、是否带工具调用、关键词自动分发。
想看每条消息路由去了哪、为什么、首字延迟多少，切到「实时路由」页，请求流是实时刷的。

也可以不走 auto，直接选 `corp/coder`、`corp/reasoner` 这些别名。

## 接 opencode

工作台第三步有「导出 opencode 配置」，导出的文件放项目根目录或 `~/.config/opencode/`。
网关默认监听 `127.0.0.1:8080`，key 走环境变量 `CORP_API_KEY`，没设网关 key 时随便填。

## 跑起来

需要 JDK 21 和 Python 3.10+。

```bash
mvn javafx:run
```

打包：`package-app.ps1`（Windows，jpackage 打 app-image）。
Python 后端在 `llmstack/`，随客户端一起分发，不用单独装依赖，都是标准库。

只想跑网关的话：

```bash
python3 llmstack/gateway/gateway.py --config llmstack/config/models.json
```

配置在 `models.json`：`upstreams` 是上游（地址、key、真实模型名），
`aliases` 是别名到上游的映射，`rules` 是关键词路由表，
`routing.longctx_tokens` 是长上下文阈值。网关默认只绑 127.0.0.1，
要局域网共享自己改 `listen.host`，记得同时设 `api_key`。

没有真实接口时客户端能起本地模拟模型（mock），先把链路跑通看看。

## 目录

- `src/main/java/com/llmstack/client/` — JavaFX 客户端
  - `ui/pages/HomePage.java` 工作台三步，`RoutePage.java` 实时路由
  - `backend/ProcessManager.java` 托管网关和 mock 进程
- `llmstack/gateway/gateway.py` — 网关，零依赖，`/v1/chat/completions`、`/stats`、`/events`
- `llmstack/bench/` — mock 模型和评测脚本（题库在 `llmstack/config/eval_questions.json`，可以自己加题）
- `llmstack/kb/`、`llmstack/mcp/` — 知识库索引和几个 MCP 服务，客户端里有对应页面

## 备注

评测题量不大，分数只适合横向比较手里这几个模型，别当排行榜看。
路由规则是关键词匹配，简单粗暴，命中不了就走 fast；规则表在配置里能改。
