# 内网 LLM 多智能体工作台（llmstack）

面向公司内网多模型服务的「知识库 + 多智能体 + 模型测速选型 + 本地 MCP」一体化方案。
全部组件仅依赖 Python 3 标准库 / opencode 本身，**零 pip 依赖、离线可部署**。

## 1. 架构

```
                         ┌──────────────────────────────────────────┐
                         │            opencode CLI（离线版）          │
                         │   router 主代理（corp/fast 快速模型）       │
                         │      │ task 派发                         │
                         │   ┌──┴───────────┬──────────┬─────────┐  │
                         │ coder      architect   doc-reader  reviewer│
                         │ 代码模型    推理模型     长上下文    代码模型 │
                         └───┬───────────┬──────────┬─────────┬─────┘
                    MCP 工具  │           │          │         │
              ┌──────────────┼───────────┴──────────┴─────────┼──────────┐
              │   kb 检索     │   grep 代码搜索   sqlite 查询   fs 受控读写 │
              │  (知识库MCP)  │  (代码库MCP)     (数据MCP)    (文件MCP)   │
              └──────┬───────┴──────────────────────────────────────────┘
                     ▼
        ┌──────────────────────────────┐
        │  gateway.py  模型网关 :8080    │  ← 统一 OpenAI 兼容入口
        │  别名路由 / auto 内容路由 /      │     记录 TTFT、耗时、tokens
        │  多实例轮询 / /stats 统计       │
        └──┬──────────┬──────────┬──────┘
           ▼          ▼          ▼
       fast上游    coder上游   reasoner上游 ...（公司内网各模型服务）
```

## 2. 目录

| 路径 | 作用 |
|---|---|
| `gateway/gateway.py` | 零依赖模型网关：别名路由 + auto 按内容路由 + 测速统计 |
| `bench/bench.py` | 压测：TTFT / 吞吐 / 并发扩展性，输出 JSON + Markdown 报告 |
| `bench/mock_llm.py` | 模拟模型服务（演练链路 / 验证配置，接真实服务前先跑通） |
| `bench/eval.py` | 模型评测：逻辑/数学/代码/指令/中文/长上下文 通过率 + 速度 + 4 角色推荐（题库 `config/eval_questions.json`） |
| `kb/ingest.py` | 文档摄取：md/txt/py/docx（零依赖解 docx）等 → 分块入库 |
| `kb/search.py` | 命令行知识库检索 |
| `kb/kbindex.py` | 核心：中文 bigram + TF-IDF + 余弦检索（纯标准库 sqlite） |
| `mcp/mcp_kb.py` | 知识库检索 MCP（kb_search / kb_get / kb_stats） |
| `mcp/mcp_grep.py` | 代码库正则搜索 MCP（防路径逃逸） |
| `mcp/mcp_sqlite.py` | 白名单 sqlite 只读查询 MCP |
| `mcp/mcp_fs.py` | 限定根目录文件读写 MCP（realpath 防逃逸） |
| `.opencode/agents/` | 5 个智能体定义（router/coder/architect/doc-reader/reviewer） |
| `opencode.jsonc` | opencode 2.x 配置（provider + MCP + 默认代理） |
| `config/opencode.v1.json` | opencode 1.x 兼容配置 |
| `config/models.json` | 网关上游与路由规则配置 |
| `config/questions.jsonl` | 压测题库（可换成自己业务的真实题） |

## 3. 部署步骤（公司内网机器）

```bash
# 0. 拷到内网机器（无外网也行，纯标准库）
scp -r llmstack user@inner-host:/opt/llmstack

# 1. 改上游：把公司各模型服务的地址/key 填进 config/models.json
vim /opt/llmstack/config/models.json

# 2. 起网关
cd /opt/llmstack/gateway
nohup python3 gateway.py --config ../config/models.json > gw.log 2>&1 &
curl http://127.0.0.1:8080/v1/models      # 应看到 corp/fast、corp/coder...

# 3. 建知识库（把公司文档目录全部索引）
cd /opt/llmstack/kb
python3 ingest.py --root /data/docs --db kb.db
python3 search.py --db kb.db "你要查的问题"   # 验证检索效果

# 4. 测速 + 选型：对每个模型跑压测
cd /opt/llmstack/bench
python3 bench.py --url http://127.0.0.1:8080/v1 \
    --models fast,coder,reasoner,longctx \
    --conc 1,4,8,16 --per-worker 5
# 看 results/bench.md 的 TTFT 排名 / 吞吐排名 / 并发扩展性

# 5. 路径替换：opencode.jsonc 里的 /opt/llmstack、/opt/projects 换成实际路径
cd /opt/llmstack
sed -i 's#/opt/llmstack#/opt/llmstack#g; s#/opt/projects#/data/projects#g' opencode.jsonc

# 6. 接入 opencode
#    - opencode 2.x：把 opencode.jsonc 内容合并进 ~/.config/opencode/opencode.json
#    - opencode 1.x：用 config/opencode.v1.json
#    - 进项目目录运行 opencode，主代理选 router，即可多智能体协作
```

## 4. 模型测速方法与分工决策

### 4.1 测什么

| 指标 | 含义 | 影响 |
|---|---|---|
| TTFT p50/p95 | 首字延迟 | 交互体感，路由/闲聊模型要 < 500ms |
| throughput (tok/s) | 生成吞吐 | 批量任务（批量生成注释/测试）的瓶颈 |
| 并发扩展性 | TTFT 随并发变化 | 多人共用一个模型服务时的排队情况 |
| 上下文窗口 | 支持的最大输入 | 文档理解必须 > 128k |

### 4.2 怎么分工（按测速结果填）

| 角色 | agent | 选型依据 | 建议模型档位 |
|---|---|---|---|
| 路由/闲聊/补全 | router | **TTFT 最低** | 7B~14B 快速模型（TTFT p50 < 300ms） |
| 主力编码 | coder | 吞吐高 + 代码能力强 | coder 系 30B+（DeepSeek-Coder/Qwen-Coder） |
| 架构/疑难推理 | architect | 质量优先，速度其次 | reasoning 系（R1/QwQ，TTFT 慢可以接受） |
| 文档理解/RAG | doc-reader | 上下文窗口大 | longctx 系（GLM-4-Long 等 >128k） |
| 代码审查 | reviewer | 与 coder 同档或换一家做交叉审查 | coder 系或第二家模型 |

**调优循环**：压测 → 按指标填上表 → 用一周 → 看网关 /stats 的真实分布 → 再调
`config/models.json` 的 rules 关键词（把团队真实用语加进去，auto 路由命中率更高）。

### 4.3 网关 /stats

```bash
curl http://127.0.0.1:8080/stats
# 每个 alias 的请求数、TTFT p50/p95、平均耗时、吞吐、错误数
```

## 5. 离线版 opencode 的两个坑

1. **provider 包**：`@opencode/ai/providers/openai-compatible`（2.x）或
   `@ai-sdk/openai-compatible`（1.x）是 npm 包，离线机装不了。做法：在有网的机器上
   `npm pack` 拿 tarball，拷进内网 `npm install -g <tarball>`，或直接让内网 npm 私服
   代理一次。装好后 `opencode --version` 确认版本，2.x 用 opencode.jsonc，1.x 用
   config/opencode.v1.json。
2. **MCP 工具名**：opencode 里 MCP 工具名是 `<server>_<tool>` 格式（如 `kb_kb_search`）。
   进 opencode 后按 `/` 看 tools 列表，若实际名字与我写的 agent 配置不符，
   改 `.opencode/agents/*.md` 里 tools 段的对应行即可。

## 6. 常用命令速查

```bash
# 网关
python3 gateway.py --config config/models.json --port 8080

# 压测（直连某个上游也可以）
python3 bench.py --url http://LLM_HOST:8000/v1 --models qwen3-r1 --conc 1,4,16

# 模型评测（智商基线 + 任务适配 + 速度；走网关时模型名用 corp/<别名>）
python3 bench/eval.py --url http://127.0.0.1:8080/v1 \
    --models corp/fast,corp/coder,corp/reasoner,corp/longctx --mode quick --out eval-report.md

# 演练链路（无真实模型时用 mock 验证整条链路）
python3 mock_llm.py --name qwen-fast --latency 0.1 --speed 80 --port 9001

# 知识库
python3 ingest.py --root /data/docs --db kb.db
python3 search.py --db kb.db "查询内容" --top 5

# MCP 单测（模拟 opencode 客户端）
echo '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"t","version":"0"}}}' | \
  python3 mcp_kb.py --index kb.db
```

## 7. 扩展建议

- **嵌入模型**：公司若有 embedding 接口，可在 `kb/kbindex.py` 的 search() 里把 TF-IDF
  换成"向量召回 + 重排"，接口不变，MCP 和 agent 无感知。
- **更多 MCP**：现成的 `@modelcontextprotocol/server-filesystem`、playwright MCP 等
  （需要 npm，离线时用自带的四个纯 Python MCP 已覆盖日常读写查）。
- **权限**：opencode 的 bash 权限建议收紧为 `ask`，防止子代理误执行破坏性命令；
  mcp_fs/mcp_grep 的 --roots 只指向项目目录，不指向家目录。
