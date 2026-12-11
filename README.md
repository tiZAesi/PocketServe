# PocketServe

把一台 Android 手机变成随身的局域网服务器：**文件站 + 内置终端 + 前后端开发环境 + 接口调试台 + 内置 AI 助手**，并对外暴露 MCP，让 DeepSeek Harness（DSH / DSHA / DSH Go）可以直接驱动它。

本项目基于 [tiZAesi/LanDrop](https://github.com/tiZAesi/LanDrop)（GPL-3.0）改造，独立仓库为 [tiZAesi/PocketServe](https://github.com/tiZAesi/PocketServe)：保留原有文件站的全部能力，定位从「局域网文件分享」转为「局域网简易服务器」。

---

## 1. 它现在能做什么

| 能力 | 说明 |
| --- | --- |
| 文件站 | 浏览、上传、下载、预览、搜索、重命名、复制/移动、ZIP 在线打包与解包、断点续传；手机端文件管理器风格、电脑端资源管理器风格 |
| 内置终端 | **应用内真 PTY**（自编 `libpty.so`，arm64）：vim/nano/top/less 等交互程序可用，方向键/Tab/Ctrl+C 齐全；不支持的设备自动退回逐条命令模式 |
| Agent 终端联动 | AI 执行命令时直接跑在用户看得见的终端里，输出实时可见 |
| 运行环境 | 自动探测 `sh`、内置 JS、`node`、`python`、`git`、`busybox`；缺失时可登记 Termux 里的解释器路径 |
| 代码速测 | 一键运行 `sh` / `js` / `python` / `node` 片段，回显 stdout、stderr、退出码、耗时 |
| 内置 JS 引擎 | Rhino，随 APK 打包，**不装任何运行时也能跑 JS 后端逻辑** |
| 项目 | 一键生成静态站点 / Node 服务 / Python 服务 / 内置 JS 接口四类脚手架，支持启动、停止、预览 |
| 接口调试台 | 方法 + URL + 请求头 + 请求体 → 状态码、耗时、响应头、格式化响应体；保留最近 50 条历史 |
| AI 助手 | 默认 DeepSeek，支持思考模型（deepseek-reasoner）；Markdown 渲染、任务进度、用量统计、停止按钮、执行确认、向用户提问卡片；工具覆盖文件/终端/代码/HTTP/项目/站点/应用控制 |
| 站点托管 | 四种模板新建站点，或上传 zip 源码包**临时部署**，路径 `/s/<名字>/`；在线编辑文件，临时站点 2 小时自动清理 |
| 外观 | 深色模式（跟随/浅色/深色）+ 6 种主题色，网页端强调色同步 |
| 内置文档 | 「设置 → 使用文档」离线说明书，覆盖上手、终端、站点、AI、MCP 与排障 |
| MCP | App 自带 `/mcp`（Streamable HTTP），DSHA / DSH Go / 任意 MCP 客户端填地址 + 令牌即可用 |
| 提示词工程 | 内置 4 套提示词预设（通用、代码调试、文件整理、接口测试、巡检），支持自定义保存 |

## 2. 快速开始

1. 安装 `app-release.apk`（Android 8.0+，包名 `com.tizaesi.landropserver`）。
2. 打开 App →「服务」页 → 授予「所有文件访问」权限 → **启动服务器**。
3. 同一 Wi-Fi 下的电脑/平板打开页面上的地址（或扫码），进入文件站。
4. 底栏切换：**服务 / 终端 / 开发 / AI / 设置**。

Web 端另有三个独立入口：`/terminal`（网页终端）、`/dev`（开发环境 + 接口调试）、`/ai`（AI 助手）；文件站侧栏与抽屉里也有入口。

## 3. 内置终端说明（重要）

Android 上没有可用的 pty，因此终端采用「逐条命令 + 流式输出」模型：

- ✅ 支持：`ls`、`cat`、`ps -A`、`df -h`、`ip addr`、`ping`、`grep`、管道、重定向、`&&`、`cd`、`export`
- ❌ 不支持：需要真实 TTY 的全屏交互程序（`vim`、`top` 的交互模式、`ssh` 交互会话）
- 命令以**本应用的用户身份**运行，不是 root。

需要完整 Linux 工具链（`node`、`python`、`git`）时，安装 Termux 并在 App 的「开发 → 运行环境」里登记解释器路径，或把静态二进制放到共享目录下的 `.landrop/bin/`。

## 4. AI 助手

- 默认服务商 DeepSeek，接口 `https://api.deepseek.com/v1`，模型 `deepseek-chat`。
- 「AI → 配置模型」里可切换服务商、改 baseUrl / 模型 / Key / 系统提示词，或关闭工具调用。
- 助手调用工具时，气泡里会显示 `⚙ 工具名 参数` 与结果摘要，可展开查看。
- 系统提示词内置了能力边界与安全约束（先读后写、破坏性操作先说明、不编造执行结果）。
- API Key 只保存在应用私有存储中，不会写进日志或文件。

## 5. 接入 DSH / DSHA / DSH Go

App 自带 MCP 服务端（`POST /mcp`），工具集与内置 AI 完全一致。

1. App「设置 → API 令牌」复制令牌；「MCP 地址」复制 `http://<手机IP>:8080/mcp`。
2. 在客户端添加 MCP 服务器：

```json
{
  "mcpServers": {
    "landrop": {
      "type": "streamable-http",
      "url": "http://192.168.1.7:8080/mcp",
      "headers": { "X-LanDrop-Token": "<令牌>" }
    }
  }
}
```

3. 工具名形如 `mcp__landrop__fs_list`、`mcp__landrop__term_exec`、`mcp__landrop__run_code`、`mcp__landrop__http_request`。

同时仓库提供 **DSH 插件包** `plugin/dsh-landrop/`：自动注册 MCP 连接、注入系统提示、注册 `landrop` skill，并附带 arm64 的 Android 构建脚本。安装方式见 [plugin/dsh-landrop/README.md](plugin/dsh-landrop/README.md)。

## 6. 从源码构建

构建链只需要 JDK 17 + Android SDK（platform 35 / build-tools 35.0.0）+ Gradle 8.9：

```bash
# 一键装环境（含 aarch64/arm64 上跑 x86_64 aapt2 的处理）
bash plugin/dsh-landrop/tools/setup-android-env.sh

# 打包
bash plugin/dsh-landrop/tools/build-apk.sh
```

> **arm64 主机注意**：Google 的 `aapt2` 只有 x86_64 版本。脚本会用 `qemu-user-static` 显式模拟，并通过 `android.aapt2FromMavenOverride` 指向包装脚本；直接 `gradle assembleRelease` 会报 `Exec format error`。

手动构建：

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export ANDROID_HOME=$HOME/android-sdk
./gradlew assembleRelease   # 或安装 gradle 8.9 后 gradle assembleRelease
```

签名：`app/landrop-release.jks`（未提交时自动使用 debug 签名）。

## 7. 安全边界

- 仅监听局域网，**明文 HTTP**，不要暴露到公网（不要做端口转发）。
- **默认没有密码就是完全开放**：同一局域网内任何设备都能浏览、下载、上传、执行命令、消耗你的 AI 额度。长期使用请务必在「设置 → 访问密码」设一个密码。
- 设置密码后，网页端与 API 都需要鉴权：Cookie 会话或 `X-LanDrop-Token`；关闭「允许远程 API」会让令牌失效。
- 「只读模式」会同时禁止网页端写操作与 AI 文件写入。
- API 令牌等同密码，泄露后在设置里重置；不要把令牌贴进聊天记录。
- AI 工具调用在服务端执行，使用的就是 App 自身的文件权限。

## 8. 目录结构

```
app/src/main/java/com/lanshare/files/
├── MainActivity.kt          # 底栏容器
├── Prefs.kt                 # 配置（端口/密码/AI/令牌）
├── ServerManager.kt         # 服务器生命周期
├── ui/                      # 五个页面（服务/终端/开发/AI/设置）
└── server/
    ├── FileServer.kt        # HTTP 核心与文件接口
    ├── Http.kt              # HTTP 解析/响应/分块
    ├── WebSocket.kt         # RFC 6455 最小实现
    ├── TermWebSocket.kt     # /ws/term 会话
    ├── Terminal.kt          # 命令执行与 cwd/env
    ├── CodeRunner.kt        # Rhino + 外部解释器
    ├── Runtimes.kt          # 运行环境探测
    ├── Projects.kt          # 项目脚手架/进程/静态预览
    ├── ApiTester.kt         # 接口调试
    ├── Ai.kt                # OpenAI 兼容流式客户端 + Agent 循环
    ├── AgentTools.kt        # 工具注册表（AI 与 MCP 共用）
    ├── McpServer.kt         # /mcp JSON-RPC
    ├── Sandbox.kt           # 路径沙箱
    └── ExtendedApi.kt       # 2.0 新增路由
app/src/main/assets/www/     # 文件站 + 终端/开发/AI 三个网页
plugin/dsh-landrop/          # DSH 插件包（MCP、提示词、skill、构建脚本）
docs/API.md                  # HTTP / WebSocket / MCP 接口契约
```

## 9. 已知限制

- 终端没有 pty（见第 3 节）。
- Node / Python 需要外部安装，App 不内置解释器（内置的只有 Rhino）。
- 项目启动的进程随 App 进程存活；App 被系统杀死后需要重新启动项目。
- MCP 的 `GET /mcp`（SSE 订阅）未实现，只用 POST 的 JSON 响应模式。

## 10. 许可

GPL-3.0，与原项目一致。原作者 tiZAesi。
