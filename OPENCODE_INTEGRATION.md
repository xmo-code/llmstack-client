# 与 opencode CLI 配合使用（路线 A：客户端当控制台，opencode 当 agent 对话界面）

分工：

```
opencode CLI（agent 对话 / 工具调用 / 文件操作，独立 TUI）
   │  HTTP，OpenAI 兼容
   ▼
LLMStack Client 拉起的模型网关 :8080 ──► 内网模型（配置里的 upstreams）
   │
   └─ stdio ─► MCP：知识库 / 代码 grep / 只读 sqlite / 受控文件读写

LLMStack Client（JavaFX 桌面程序）
   = 起停服务、模型/路由配置、模型测速统计、知识库管理、本地模拟模型、简易直连聊天
```

**对话发生在 opencode 里，不是客户端聊天页里**。客户端聊天页只是直连网关的简易问答，用来快速验证模型/网关是否通。

## 1. 启动客户端与网关

1. 启动客户端（源码运行：`run-dev.ps1`；或启动打包后的 exe）。
2. 顶栏「启动所有」后确认：模型网关 `:8080` 运行中。验证：

   ```bash
   curl http://127.0.0.1:8080/health            # {"ok": true}
   curl http://127.0.0.1:8080/v1/models         # corp/fast, corp/coder, ...
   ```

3. 「模型管理」里把上游改成公司真实内网模型地址（首次启动默认指向本机 9001-9004 的本地模拟模型），保存后停止/重启网关生效。
4. 公司真实模型可用后，可把仪表盘 4 个本地模拟模型停掉省资源。

## 2. 准备 opencode 配置

模板在 `llmstack/opencode.jsonc`（opencode 2.x）与 `llmstack/config/opencode.v1.json`（opencode 1.x）。
复制到你的项目根目录，或合并进 `~/.config/opencode/opencode.jsonc`（全局配置，注意别和已有内容冲突）。

需要改的占位路径（按你的机器实际值替换）：

| 模板里的值 | 替换为 |
|---|---|
| `/opt/llmstack/mcp/mcp_kb.py` | `<BACKEND>/mcp/mcp_kb.py` |
| `/opt/llmstack/kb/kb.db` | `<KB_DB>`：客户端工作目录下的 `kb/kb.db` |
| `/opt/llmstack/mcp/mcp_sqlite.py` 等 | `<BACKEND>/mcp/...` |
| `/opt/projects` | 你的代码仓库根目录（grep / fs 的允许根） |
| `python3` | Windows 上改为 `python`（或你指定解释器的绝对路径） |
| `"apiKey": "{env:CORP_API_KEY}"` | 若网关 `config/models.json` 的 `api_key` 为空，保持模板即可；非空则设同名环境变量 |

`<BACKEND>` 二选一：

- 客户端解压出来的后端：Windows 为 `%APPDATA%\LLMStack\backend\llmstack`，Linux 为 `~/.local/share/LLMStack/backend/llmstack`（路径可在客户端「设置 → 后端路径」看到）；
- 或直接指向源码目录：`<你拷来的 llmstack-client>\llmstack`。

`<KB_DB>`：Windows 为 `%APPDATA%\LLMStack\kb\kb.db`，Linux 为 `~/.local/share/LLMStack/kb/kb.db`（客户端「设置 → 工作目录」里能看到工作目录）。

opencode 的工作目录/项目里需要 agent 定义：把 `llmstack/.opencode/agents/`（router / coder / architect / doc-reader / reviewer 五个 `.md`）复制到你的项目 `.opencode/agents/`（或全局 `~/.config/opencode/agents/`）。

> 离线注意（来自 `llmstack/README.md`）：opencode 2.x 的 provider 包 `@opencode/ai/providers/openai-compatible`（1.x 是 `@ai-sdk/openai-compatible`）需要在离线 opencode 安装里已有；这一步与客户端无关。
> 不同版本 opencode 的配置键可能有差异，以你们离线版自带的 schema/示例为准；模板里的 provider/mcp 结构按 llmstack 原始 README 编写。

## 3. 运行

```bash
cd <你的项目目录>
opencode        # 选择 router 主代理（配置 default_agent: router），或按需直接选 coder/architect/doc-reader/reviewer
```

- 模型名 `corp/auto`：网关按 `models.json` 的 rules 关键词自动选别名（架构→reasoner、代码→coder、文档→longctx…）；
- 或显式指定 `corp/fast` / `corp/coder` / `corp/reasoner` / `corp/longctx`；
- 工具（MCP）：`kb_kb_search` / `kb_kb_get` / `kb_kb_stats`、`grep`、`sqlite_query`、`fs_read` / `fs_write` / `fs_list`（工具名前缀以 opencode 实际显示为准，客户端 README 的「MCP 工具名」一节有说明）；
- 知识库文档先用客户端的「知识库 → 文档摄取」建好索引，opencode 的 doc-reader 就能通过 MCP 检索。

## 4. 与客户端聊天页的关系

- 客户端「聊天」页：直连网关 `/v1/chat/completions` 的简易对话，用于验证链路、试模型/路由效果；
- 真正的多智能体协作（派活、工具调用、读写代码、知识库检索）在 opencode 里进行；
- 两处共用同一个网关、同一份 `models.json`、同一个知识库与 MCP，所以客户端里改配置 → 重启网关 → opencode 侧立即生效。

## 5. 常见问题

- **opencode 连不上网关**：确认客户端「启动所有」后 `curl http://127.0.0.1:8080/health` 正常；`baseURL` 必须是 `http://127.0.0.1:8080/v1`（带 `/v1`）。
- **MCP 启动失败**：检查配置里的 python 命令与脚本绝对路径：在终端直接 `python <BACKEND>\mcp\mcp_kb.py --index <KB_DB>` 看是否报错（缺 kb.db 时客户端会自动创建）。
- **改了 models.json 不生效**：保存后需要停止再启动网关（界面提示一致）。
- **只想要单模型对话**：直接在客户端聊天页选 `corp/<别名>` 即可，不需要起 opencode。
