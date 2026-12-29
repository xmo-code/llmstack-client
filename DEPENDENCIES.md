# 依赖清单（内网准备 / 离线准备）

本文列出 `llmstack-client` 源码构建与运行所需的全部外部依赖，供内网 Maven 仓库 / 安装环境准备使用。
**源码目录本身不含任何二进制依赖**，不依赖本机已下载的 jar 或离线包；把 `llmstack-client/` 整个目录拷走即可，构建时由内网 Maven 仓库提供下列构件。

## 1. 构建环境

| 组件 | 版本要求 | 验证版本 | 说明 |
|---|---|---|---|
| JDK | 21（必须） | Oracle JDK 21.0.8 | 源码用 Java 21 编译（class 版本 65）；`pom.xml` 中 `maven.compiler.release=21` |
| Maven | 3.9+ | 3.9.11 | `mvn -DskipTests package` 构建 |
| Python | 3.10+（运行时） | 3.12.10 | **只需标准库**，不需要 pip 安装任何包；见下节 |

> 注意：`jpackage`（可选打包步骤）必须使用 **JDK 21 自带** 的 `jpackage`。PATH 中若先命中 JDK 17 的 jpackage，打出的运行时会因 class 版本不符启动失败。`package-app.ps1` 优先使用 `%JAVA_HOME%\bin\jpackage.exe`。

## 2. Maven 依赖（构建必装）

声明在 `pom.xml`，版本固定如下：

| groupId:artifactId | 版本 | scope | 说明 |
|---|---|---|---|
| `org.openjfx:javafx-controls` | 21.0.6 | compile | JavaFX 控件库（传递依赖 graphics、base） |
| `org.openjfx:javafx-graphics` | 21.0.6 | compile（传递） | 图形与窗口 |
| `org.openjfx:javafx-base` | 21.0.6 | compile（传递） | 基础库 |
| `com.fasterxml.jackson.core:jackson-databind` | 2.17.2 | compile | JSON 序列化/反序列化 |
| `com.fasterxml.jackson.core:jackson-core` | 2.17.2 | compile（传递） | Jackson 核心 |
| `com.fasterxml.jackson.core:jackson-annotations` | 2.17.2 | compile（传递） | Jackson 注解 |

### 平台本地库（JavaFX native）

JavaFX 的每个模块需要**平台分类器**（classifier）的 jar，Maven 会按当前操作系统自动解析：

- Windows：`javafx-controls:21.0.6:win`、`javafx-graphics:21.0.6:win`、`javafx-base:21.0.6:win`
- Linux：对应 `linux` 分类器；macOS：对应 `mac` / `mac-aarch64` 分类器

Windows 构建成功时 `target/lib/` 实际包含的 9 个 jar：

```
javafx-base-21.0.6.jar            javafx-base-21.0.6-win.jar
javafx-controls-21.0.6.jar        javafx-controls-21.0.6-win.jar
javafx-graphics-21.0.6.jar        javafx-graphics-21.0.6-win.jar
jackson-annotations-2.17.2.jar    jackson-core-2.17.2.jar
jackson-databind-2.17.2.jar
```

> 内网 Maven 私服需要能提供以上坐标（含分类器 jar）；目标运行平台是 Linux 时，把平台 jar 换成 `linux` 分类器。另需 Maven 插件及其传递依赖（见下）。

### Maven 构建插件（`pom.xml` 显式声明）

| 插件 | 版本 |
|---|---|
| `org.apache.maven.plugins:maven-compiler-plugin` | 3.13.0 |
| `org.apache.maven.plugins:maven-resources-plugin` | 3.3.1 |
| `org.apache.maven.plugins:maven-dependency-plugin` | 3.7.1 |
| `org.apache.maven.plugins:maven-jar-plugin` | 3.4.1 |

`package` 生命周期中 Maven 还会用到其默认绑定插件（如 `maven-surefire-plugin`、`maven-clean-plugin` 等）。最省事的做法：

- 让内网 Maven 私服代理/镜像 Maven Central 的上述 groupId；
- 或在能访问内网仓库的机器上执行一次 `mvn dependency:go-offline`，把生成的本地仓库整体带进内网（源码目录不需要包含它，构建时用 `-Dmaven.repo.local=<repo>` 或 `~/.m2/settings.xml` 指定）。

构建命令：

```powershell
mvn -DskipTests package
# 成功后：target/llmstack-client.jar + target/lib/*（运行所需全部 jar）
```

## 3. 运行时依赖

### Python（后端进程）

- 版本：3.10+（验证 3.12.10）
- 包：**无第三方包**。`gateway.py` / `mock_llm.py` / `kbindex.py` / `ingest.py` / `mcp_*.py` / `kb_bridge.py` 都只用 Python 标准库（`http.server`、`sqlite3`、`json`、`urllib`、`zipfile`、`xml` 等）
- 定位顺序（见 `README.md`）：`-Dllmstack.python=...` 或 `LLMSTACK_PYTHON` 指定；否则看 `<appDir>/python-embed`、`<workDir>/python/embed`；再去 `PATH` 找 `pythonw.exe` / `python.exe`（Windows）或 `python3` / `python`
- 内网只需机器上有可用的 Python 3.10+（或把内网合规的 Python 安装到 PATH）；不需要把任何离线 Python 包带进来
- 可选：`pdftotext`（Poppler）仅知识库摄取 PDF 时用到，没有则跳过 PDF

### Java 运行时

- 源码运行：使用上面 Maven 解析到的 JDK 21 或任意 JRE 21；
- 打包分发（可选）：`jpackage --type app-image`（JDK 21 自带）生成自带 JRE 的目录，所需 JDK 模块：
  `java.base, java.desktop, java.logging, java.net.http, java.xml, java.prefs, jdk.unsupported`
  （已在 `package-app.ps1` 中配置）。

## 4. 明确不需要的依赖

- **无 Node / npm 依赖**：界面是 JavaFX，不需要任何 npm 包或前端构建工具
- **无 pip 依赖**：后端零第三方包
- **无 `../llmstack` 外部目录依赖**：Python 后端源码已包含在 `llmstack-client/llmstack/`，构建时打进 jar 资源
- **无硬编码的本地 Maven 仓库路径**：`.mvn/maven.config` 已移除，仓库位置由你的 Maven `settings.xml` 或 `-Dmaven.repo.local` 决定

## 5. 可选工具（不装也能跑）

| 工具 | 用途 | 获取方式 |
|---|---|---|
| `jpackage` | 打一体化 app-image | JDK 21 自带 |
| WiX Toolset | 打 `.msi` 安装包（`--type msi`） | 内网软件源 |
| Python embeddable zip | 随客户端分发 Python | 可选，内网不需要（用系统 Python 即可）；`prepare-python-embed.ps1` 需外网 |

## 6. 内网最小操作清单

1. 把整个 `llmstack-client/` 目录带入内网（纯文本源码；`target/`、`run-*/`、`design/*.png` 等生成物不需要）。
2. 确认内网机器有 JDK 21、Maven 3.9+，以及可用的内网 Maven 仓库（含上面 6 个 Maven 依赖坐标 + 4 个插件坐标）。
3. `mvn -DskipTests package`（按需加 `-Dmaven.repo.local=...`）。
4. `java -Dfile.encoding=UTF-8 -cp "target\classes;target\lib\*" com.llmstack.client.Launcher`，或直接运行 `run-dev.ps1`。
5. 首次启动生成 `%APPDATA%\LLMStack\config\models.json`，上游默认指向本机 `127.0.0.1:9001..9004` 的模拟模型；在「模型管理」里改成公司真实模型地址，保存后重启网关。
6. 机器上需有 Python 3.10+（可用 `-Dllmstack.python=<路径>` 显式指定）。
