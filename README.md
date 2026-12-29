# LLMStack Client

内网大模型多智能体工作台（llmstack）的桌面客户端：**Java 21 + JavaFX 21 桌面客户端 + 同目录 Python 后端**，一个进程托管网关与本地模拟模型，可视化编辑配置、管理知识库、发起流式对话。

**本目录是自包含的完整源码**：Java 源码、Python 后端（`llmstack/`）、桥接脚本、样式、构建脚本都在 `llmstack-client/` 内，拷走这一个目录即可。界面设计稿：`design/demo.html`（单文件 HTML 演示，含全部样式与交互）。

## 功能

| 页面 | 功能 |
|---|---|
| 仪表盘 | 5 张服务卡（模型网关 + 4 个本地模拟模型：Fast/Coder/Reasoner/LongCtx），显示端口 / PID / 健康状态，可单个启停；下方 `/stats` 实时统计表（请求数、TTFT p50/p95、平均耗时、吞吐、错误数），5 秒刷新 |
| 模型管理 | 可视化编辑 `models.json`：上游服务（Base URLs / API Key / 模型名）、别名映射、自动路由规则；支持增删行、保存、重新加载 |
| 知识库 | 文档摄取（根目录 / 匹配模式 / 大小上限 / 进度条 / 停止），索引概况（文档、片段、数据库大小），检索测试（Top-K 结果列表） |
| 模型评测 | 同一套题（逻辑 / 数学 / 代码 / 指令JSON / 中文 / 长上下文）对比候选模型的通过率、TTFT、吞吐、错误数；自动给出 4 个角色的推荐模型与依据；可看每题明细并导出 Markdown 报告（详见下文「模型评测（选型）」） |
| 聊天 | 模型选择（`corp/auto` 或各别名）、流式 SSE 输出、Markdown 渲染（代码块 / 列表 / 加粗 / 行内代码）、停止、清空 |
| 设置 | 浅色 / 深色 / 跟随系统主题、启动自动拉起服务、网关端口、请求超时、HTTP 代理、Python 路径与工作目录、打开日志/配置 |

顶栏：启动所有 / 停止所有 / 刷新状态 / 全局状态 pill / 主题切换。
状态栏：就绪、网关状态、模型运行数、知识库文档数、主题、版本。

## 模型评测（选型）

「模型评测」页回答两个问题：**哪个模型更适合什么任务**、**模型智商基线怎么样**。

- **待测模型**：勾选 `corp/<别名>`（来自「模型管理」里配置的别名 / 上游），同一批题、同一参数（temperature=0）跑完所有候选模型，横向对比。
- **评测维度**（6 个）：逻辑推理、数学、代码、指令 / JSON、中文理解、长上下文（needle 检索）。
  - 快速模式：每维度 1-2 题（当前 10 题/模型）；标准模式：全部题目（当前 20 题/模型）。
  - 题库在 `llmstack/config/eval_questions.json`，可自行增删题目、改判分规则（exact / contains / regex / json / code）。
- **结果**：每模型 综合分（各维度通过率均值）、各维度通过率、平均 TTFT、平均耗时、吞吐（tok/s）、错误数；每题明细可切模型查看回答与判分。
- **角色推荐**：自动给出 4 个角色的推荐模型与依据：
  - 路由 / 闲聊：指令/JSON 通过率优先，其次首字延迟（TTFT）最低
  - 主力编码：代码题通过率优先，其次吞吐
  - 架构 / 推理：逻辑与数学平均通过率优先
  - 长上下文 / 文档：长上下文通过率优先，其次中文理解 / 综合分
  > 推荐只是启发式排序，最终以你的真实任务试用为准。
- **报告**：完成后自动写 Markdown 报告到 `<workDir>/eval/eval-<时间>.md`（含评分表、速度、推荐、未通过题目），页面右上角「打开报告目录」可直接查看。
- **注意**：评测走当前网关（`corp/<别名>`，需网关运行中）；**代码题会在本机临时目录执行模型生成的代码（超时 6 秒）**，请仅在内网可信环境使用；题量较小，分数用于同一批模型之间的相对比较，重要选型建议跑标准模式复测。
- **命令行也可单独跑**：

  ```bash
  python llmstack/bench/eval.py --url http://127.0.0.1:8080/v1 \
      --models corp/fast,corp/coder,corp/reasoner,corp/longctx \
      --mode quick --out eval-report.md
  ```

  输出逐行 JSON 事件（plan / start / item / progress / summary / error），客户端就是读取这个事件流驱动进度条和结果表。

## 与 opencode CLI 的分工（路线 A）

- **本客户端 = 控制台**：起停网关/模型、模型与路由配置、测速统计、知识库、本地模拟模型、简易直连聊天。
- **opencode CLI = agent 主界面**：多智能体（router / coder / architect / doc-reader / reviewer）、工具调用、文件操作，通过同一个网关、同一份 `models.json` 和同一组 MCP 工作。
- 客户端聊天页只是直连网关的简易对话（验证链路/试模型用），真正的多智能体对话在 opencode 里进行。
- 接入步骤见 [OPENCODE_INTEGRATION.md](OPENCODE_INTEGRATION.md)。

## 目录

```
llmstack-client/
├── pom.xml                     Maven 构建（JavaFX 21.0.6 + Jackson 2.17.2）
├── run-dev.ps1                 开发运行脚本
├── package-app.ps1             jpackage app-image 打包脚本（可选）
├── prepare-python-embed.ps1    下载官方 Python 3.12 embeddable 包（可选）
├── DEPENDENCIES.md             依赖清单（内网按此准备 JDK / Maven 依赖 / Python）
├── OPENCODE_INTEGRATION.md     与 opencode CLI 的配合方式（路线 A）
├── llmstack/                   Python 后端源码（自包含，随客户端一起分发）
│   ├── gateway/gateway.py      模型网关（别名路由 / auto 路由 / /stats 统计）
│   ├── bench/                  mock_llm.py 模拟模型、bench.py 压测、eval.py 模型评测引擎
│   ├── kb/                     知识库核心 kbindex.py / ingest.py / search.py
│   ├── mcp/                    4 个零依赖 MCP 服务
│   ├── config/                 models.json、eval_questions.json（评测题库）等默认配置
│   └── .opencode/ opencode.jsonc  opencode 多智能体配置
├── src/main/java/com/llmstack/client/
│   ├── Launcher.java / LLMStackApp.java
│   ├── core/                   AppContext、PythonLocator、ResourceExtractor、ClientSettings、SettingsStore
│   ├── config/                 ModelsConfig、ConfigManager
│   ├── backend/                ProcessManager（托管网关与 4 个 mock 模型）
│   ├── api/                    GatewayClient（HTTP + SSE 流式）
│   ├── kb/                     KnowledgeService（调用 kb_bridge.py）
│   ├── eval/                   EvalService（调用 eval.py 的评测事件流）
│   ├── ui/                     MainWindow、Icons、Ui、ToastHost、MarkdownRenderer、SystemTheme
│   └── ui/pages/               DashboardPage、ModelsPage、KnowledgePage、EvalPage、ChatPage、SettingsPage
├── src/main/resources/
│   ├── css/                    light.css / dark.css（色彩 token）、base.css（组件样式）
│   └── backend/bridge/         kb_bridge.py（客户端 ↔ llmstack 知识库的 JSON 桥）
├── src/test/java/.../SmokeTest.java   后端冒烟测试（无 JavaFX 依赖）
└── design/                     demo.html 设计稿（HTML 单文件）
```

构建时 Maven 会把 `llmstack/` 的 Python 后端复制进 jar 资源 `backend/llmstack/`，客户端启动时自动解压到工作目录，因此不论源码运行还是打包分发都不依赖外部目录。

## 运行时目录

默认工作目录：

- Windows：`%APPDATA%\LLMStack`
- Linux：`~/.local/share/LLMStack`
- macOS：`~/Library/Application Support/LLMStack`

可用 `-Dllmstack.workDir=...` 或环境变量 `LLMSTACK_WORKDIR` 覆盖（`run-dev.ps1` 使用项目下 `run/`）。

```
<workDir>/
├── backend/llmstack/      解压出来的后端 Python 代码
├── backend/bridge/kb_bridge.py
├── config/models.json     网关配置（首启从包内默认配置生成，上游默认指向本地 9001-9004 模拟模型）
├── config/runtime.json    启动网关时的运行配置（stats_db 改写为绝对路径）
├── config/client.json     客户端设置（主题、自动启动、代理）
├── kb/kb.db               知识库 SQLite
├── stats.db               网关统计 SQLite
├── docs/                  默认知识库文档目录
└── logs/                  每个服务的日志（gateway.log / mock-*.log）
```

### Python 解释器查找顺序

1. `-Dllmstack.python=...` / `LLMSTACK_PYTHON`
2. `<appDir>/python-embed/pythonw.exe`（jpackage 分发时放入）
3. `<workDir>/python/embed/`、`<workDir>/python-embed/`
4. `PATH` 中的 `pythonw.exe` / `python.exe`（Windows）或 `python3` / `python`

Windows 优先使用 `pythonw.exe` 以避免弹出控制台窗口。

## 构建与运行

环境：JDK 21、Maven 3.9+，以及内网可访问的 Maven 仓库（或已把依赖放入本地 `~/.m2/repository` / 命令行 `-Dmaven.repo.local=...`）。项目**没有**硬编码仓库路径；内网仓库只需提供 `DEPENDENCIES.md` 列出的坐标即可。Python 侧只用标准库（无需 pip 安装任何包），运行时用内网机器上已有的 Python 3.10+ 即可（或按设置里手动指定路径）。

```powershell
# 开发运行（编译 → 打包 → 以 classpath 启动）
powershell -ExecutionPolicy Bypass -File run-dev.ps1

# 或手动
mvn -q -DskipTests package
$env:LLMSTACK_WORKDIR = "$PWD\run"
java -Dfile.encoding=UTF-8 -cp "target\classes;target\lib\*" com.llmstack.client.Launcher
```

内网构建提示：把 `settings.xml` 指向公司 Maven 私服（或让管理员把 `DEPENDENCIES.md` 里的依赖入库），然后 `mvn -DskipTests package` 即可；如需完全离线，可在能访问内网仓库的机器上执行一次 `mvn dependency:go-offline`，把生成的本地仓库随源码分发。

注意：首次启动 `models.json` 会被种子化为本地模拟上游（`http://127.0.0.1:9001..9004/v1`，api_key `local`）。要接公司真实内网模型，在「模型管理」里修改上游后保存并重启网关；只需保留四个上游名 `fast / coder / reasoner / longctx` 与别名即可与仪表盘 4 张模型卡对应。

### 后端冒烟测试（无界面）

```powershell
mvn -q -DskipTests package
java -cp "target\classes;target\test-classes;target\lib\*" com.llmstack.client.SmokeTest
```

测试在 `run-test/` 工作目录内执行：启动 4 个模拟模型 + 网关 → 健康检查 → `corp/auto` 流式对话 → `/stats` → 知识库摄取/检索 → 停止全部服务，最后输出 `RESULT: PASS/FAIL`。

### 一体化打包（Windows app-image，可选）

> 源码运行**不需要**这一步。`prepare-python-embed.ps1` 会从外网下载 Python 3.12 embeddable 包；如果内网无法带入这个包，跳过它即可——打包出的应用会自动使用目标机器 PATH 中的 Python（或在启动参数用 `-Dllmstack.python=...` 指定）。

```powershell
powershell -ExecutionPolicy Bypass -File prepare-python-embed.ps1   # 可选：下载 Python 3.12 embeddable（需外网）
powershell -ExecutionPolicy Bypass -File package-app.ps1
# 产物：target\jpackage\LLMStack Client\LLMStack Client.exe
```

`package-app.ps1` 用 `jpackage --type app-image` 生成自带 JRE 的目录分发版（无需安装 WiX），并把 `target\python-embed` 复制到 `python-embed/` 下。app-image 可直接压缩分发；如需 `.msi` 安装包，把 `--type app-image` 换成 `--type msi`（需要 WiX Toolset）。

> 打包需要 JDK 21 自带的 `jpackage`：脚本优先使用 `%JAVA_HOME%\bin\jpackage.exe`。若 PATH 中先命中 JDK 17 的 jpackage，打出的运行时会因类文件版本不符而启动失败。

## 说明与取舍

- 网关配置里 `stats_db` 会被改写为 `<workDir>/stats.db` 的绝对路径，避免依赖进程工作目录。
- 网关进程工作目录为 `<workDir>`，日志写到 `<workDir>/logs/gateway.log`；模拟模型日志为 `mock-*.log`。
- 修改「模型管理」里的配置不会自动重启网关，需点击顶栏「停止所有 / 启动所有」或单独重启网关卡片，与界面提示一致。
- 知识库摄取/检索通过 `kb_bridge.py` 调用 llmstack 的 `kbindex.py` / `ingest.py`，输出逐行 JSON，客户端解析后更新进度与结果。
- 主题通过替换 scene 中的样式表实现（`css/light.css` 与 `css/dark.css` 只定义颜色 token，`css/base.css` 负责组件样式）。
