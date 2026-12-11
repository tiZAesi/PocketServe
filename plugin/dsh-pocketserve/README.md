# dsh-pocketserve · 把手机上的 LanDrop Server 接进 DeepSeek Harness

LanDrop Server 是一个 Android 应用：一键起局域网文件站，并附带内置终端、运行环境、
项目脚手架、接口调试台和内置 AI。这个 DSH 插件包把这些能力接进 Harness：

- **MCP 连接** —— App 在 `http://127.0.0.1:8080/mcp` 提供 Streamable HTTP MCP 端点时，
  文件 / 终端 / 运行环境 / 项目 / AI 变成 `mcp__landrop__*` 工具；
- **系统提示** —— 每个 DSH 会话启动就知道这台设备上有 LanDrop，以及 MCP 不通时怎么用
  `curl` + `X-LanDrop-Token` 降级；
- **skill** —— `landrop` skill：工具选择决策树、Android 无障碍操作流程、排障、安全边界；
- **stdio 桥** —— DSH 跑在电脑上时，`mcp-stdio-bridge.mjs` 把 `/api/mcp/tool` 包装成 stdio MCP；
- **Android 构建工具链** —— 在 arm64 手机上装 JDK/SDK/Gradle 并构建 APK，含 aapt2 的 qemu 包装。

包名 `@tizaesi/dsh-pocketserve`（npm 规范要求全小写，所以不是 `@tiZAesi`）。

## 装了什么

| 文件 | 作用 |
| --- | --- |
| `package.json` | bundle manifest：`dsh.bundle.patch` 指向补丁，`dsh.client` 声明 Web UI 入口，导出 client / locale / icon |
| `cordis.patch.yml` | 插入两行：`landrop-context`（本插件）+ `landrop-mcp`（`@deepseek-ai/dsh-mcp-client`） |
| `index.js` | 宿主插件：注册系统提示段落与 `skills/landrop`，并注册只读主题代理 `/dsh-pocketserve/theme` |
| `client.js` | Web UI 客户端插件：移动端响应式布局 + 跟随 PocketServe 调色板 |
| `docs/web-ui.md` | Web UI 适配两个能力的说明、配置、断点行为与已知限制 |
| `locale/zh.json`、`locale/en.json` | 插件管理界面里的标题与描述 |
| `icon.svg` | 原创图标：服务器单元 + 局域网信号 |
| `skills/landrop/SKILL.md` | 提示词工程主体：能力清单、决策树、无障碍流程、排障、安全 |
| `skills/landrop/references/tools.md` | 19 个 `mcp__landrop__*` 工具的参数、返回、调用片段 |
| `mcp-stdio-bridge.mjs` | 零依赖 stdio ↔ HTTP 桥（电脑侧使用） |
| `tools/setup-android-env.sh` | arm64 一键装 Android 构建链 + aapt2 包装 |
| `tools/build-apk.sh` | 构建 APK（自动 keystore、失败打印日志尾部） |
| `tools/README.md` | 两个脚本的用法、目录约定、常见错误 |

## 安装

安装路径是**目录链接**：DSH 把本目录装进当前 profile 的 `node_modules`，之后每个会话都生效。

在 DSH 里（推荐，也是插件规范的路径）：

```text
plugin_manager({ action: "install_bundle", target: "/绝对路径/landrop-server/plugin/dsh-pocketserve" })
```

等价的命令行形式（同样由 dsh 完成安装，不要手写 profile 的 `package.json` / `cordis.patch.yml`）：

```bash
dsh plugin --profile <profile名> add /绝对路径/landrop-server/plugin/dsh-pocketserve
```

安装后：

- 新 bundle 可能通过 HMR 直接生效；**替换**已安装的包需要重启 DSH 才加载新的 JS 模块；
- 确认行已挂载：`cordis_inspect_query` 查 `landrop-context`、`landrop-mcp` 两行；
- 确认工具：App 启动文件站后调用 `mcp__landrop__server_status`（App 还没提供 `/mcp` 时这里会失败，
  属于预期，见「已知限制」）。

## 配置 URL 与 Token

默认端点：`http://127.0.0.1:8080/mcp`，请求头 `X-LanDrop-Token`。

**令牌从环境变量取，插件里没有任何硬编码 Token。**

```bash
# 启动 DSH 之前
export LANDROP_TOKEN='在 App「设置 → API 令牌」里复制的值'
```

三种场景：

1. **DSH 与 App 在同一台手机**（手机上的 Linux 容器 / DSHA）
   `url: http://127.0.0.1:8080/mcp`，默认配置即可。
2. **DSH 在电脑上，手机在同一局域网**
   把 `cordis.patch.yml` 里的 `url` 改成手机地址，例如 `http://192.168.1.7:8080/mcp`
   （地址见 App 首页或 `GET /api/status` 的 `url`），并同样 `export LANDROP_TOKEN`。
3. **需要 stdio 传输**（老版本 App 没有 `/mcp`，或想统一走 `/api/mcp/tool`）
   用 `cordis.patch.yml` 末尾注释里的 stdio 配置，`command: node`，
   `args: ['/绝对路径/mcp-stdio-bridge.mjs']`，`env.LANDROP_URL`、`env.LANDROP_TOKEN`。

令牌也可以不放进环境变量，而是直接写在 profile 的补丁行里（Loader 会做凭证擦洗，`!!js` 读环境变量
不会把明文写进对话）。**不要**把真实令牌提交到仓库或贴进聊天。

## 能力矩阵

| 能力 | MCP 工具（`mcp__landrop__*`） | REST（降级路径） | 说明 |
| --- | --- | --- | --- |
| 服务状态 / 启停 | `server_status`、`server_start`、`server_stop`、`server_restart` | `GET /api/status` | 探针优先用它 |
| 列目录 / 搜索 | `fs_list`、`fs_search` | `/api/list`、`/api/search` | 路径相对共享根目录 |
| 读写 / 建 / 删 / 搬 | `fs_read`、`fs_write`、`fs_mkdir`、`fs_delete`、`fs_move` | `/api/text`、`/api/save`、`/api/mkdir`、`/api/delete`、`/api/transfer` | 只读模式下写操作 403 |
| 终端 | `term_exec`、`term_cd` | `/api/term/exec`、`/api/term/cd` | 无 TTY，输出上限 512 KB |
| 代码运行 | `run_code` | `/api/run` | `js` 内置 Rhino，`node`/`python` 需已安装 |
| 解释器探测 | `env_runtimes` | `/api/env/runtimes` | 项目能否跑取决于它 |
| 项目 | `project_list`、`project_create` | `/api/project/*` | 版本不同可能多出 `project_start`/`project_stop`，以 `tools/list` 为准 |
| 接口调试 | `http_request` | `/api/http/request` | 请求由手机发出 |
| 内置 AI | `ai_chat` | `/api/ai/chat`（SSE） | 非流式封装 |
| 构建 APK | —（走 `term_exec`） | — | `tools/build-apk.sh` |

完整参数与返回示例见 `skills/landrop/references/tools.md`；契约见仓库 `docs/API.md` 第 8 节。

## 目录结构

```text
plugin/dsh-pocketserve/
├── package.json              # bundle manifest（dsh.bundle.patch / exports / files）
├── cordis.patch.yml          # 补丁行：landrop-context + landrop-mcp
├── index.js                  # 宿主插件（系统提示 + skill 注册）
├── icon.svg                  # 原创图标
├── locale/
│   ├── zh.json               # 中文标题/描述（界面以此为准）
│   └── en.json               # 英文
├── skills/landrop/
│   ├── SKILL.md              # 主提示词：能力、决策树、无障碍、排障、安全
│   └── references/tools.md   # 工具参考
├── mcp-stdio-bridge.mjs      # stdio ↔ HTTP 桥（电脑侧）
├── tools/
│   ├── setup-android-env.sh  # 装 JDK17 / SDK35 / Gradle8.9 / aapt2 包装
│   ├── build-apk.sh          # assembleRelease + keystore + 产物报告
│   └── README.md             # 构建链文档与常见错误
└── README.md                 # 本文件
```

## 与 DSHA / DSH Go 配合

**在 DSH Go / DSHA（Android 上的 DSH）里**：

1. 先安装本 bundle（见上），让系统提示和 skill 生效；
2. 在 App 首页启动文件站，记下端口（默认 8080）；
3. 需要操作 App 自身界面时（启动服务、看令牌、改共享目录），用无障碍工具：
   `android_control begin` → `android_get_state` → `android_node click`（按文本找节点）
   → 每步重新观察 → `android_control finish`。坐标路径仅在需要时用
   `android_screenshot` → `android_click({observationId, x, y})`，且下一步必须重新截图。
4. 详细流程、失败重试禁忌、敏感界面处理写在 `skills/landrop/SKILL.md` 第 5 节。

**在 DSH Go 的 MCP 设置里手动添加**（不使用本 bundle 时）：

1. 打开设置 → MCP 服务器（不同版本叫「MCP / 工具服务器」）；
2. 添加一条：传输方式 `Streamable HTTP`（或 `HTTP`），URL `http://127.0.0.1:8080/mcp`；
3. 请求头加 `X-LanDrop-Token: <令牌>`；
4. 保存后应出现 `mcp__landrop__*` 工具；失败时先用 `curl /api/status` 确认服务在跑。

（DSH Go 的界面随版本变化，以上是字段层面的做法；以实际界面为准。）

**在电脑上的 DSH**：用 `mcp-stdio-bridge.mjs` 走 stdio（见「配置」第 3 种场景），
或直接把 `url` 指向手机 IP。

## 宿主注入点与依据

本插件只用了当前安装版本里**确实存在**的扩展点，每一处都能在下面这些文件里找到出处：

| 注入点 | 位置 | 依据 |
| --- | --- | --- |
| `export const inject = ['systemPrompt']` + `export function apply(ctx, config)` | `index.js` | `references/host-plugin.md`「Host plugin export forms」；与 `dsh-harness-dev-context/lib/index.js` 同构 |
| `ctx.systemPrompt.section({ name, order, interpolate, text })` | `index.js` | `references/practices.md` 第 18 行「Add prompt text with ctx.systemPrompt.section()」；`@deepseek-ai/dsh-system-prompt` README「Contribute a prompt section」（外部段落可用任意有限 `order`，段落在 `assemble()` 时按序拼接） |
| `ctx.effect(() => ...)` 持有注册与清理 | `index.js` | `references/host-plugin.md`「Register every resource inside apply with ctx.effect or ctx.on and return its cleanup」；`dsh-persona/lib/index.js` 同款写法 |
| `ctx.inject(['skills'], (scope) => ...)` 可选依赖 | `index.js` | `references/practices.md` 第 20 行「Put optional services in inject or ctx.inject([...], ...)」；`@deepseek-ai/cordis` 的 `Registry.inject(deps, callback)` |
| `scope.skills.register({ name, description, whenToUse, content, source, invocation })` | `index.js` | `@deepseek-ai/dsh-skill` README「Embedded skills」（plugins register an in-memory skill with ctx.skills.register）；实现在 `lib/index.js` 的 `register()` 与 `validateDefinition()`（要求 `content` / `source` 为字符串） |
| `@deepseek-ai/dsh-mcp-client` 行（`serverName` / `transport` / `url` / `headers` / `failOnStartupError`） | `cordis.patch.yml` | `references/mcp-bundle.md`；`templates/mcp/cordis.patch.yml`；`@deepseek-ai/dsh-mcp-client` README「Minimal configuration」字段表（`headers`、`failOnStartupError` 默认 false、工具名 `mcp__<serverName>__<tool>`） |

**没有使用**的东西，以及原因：

- `system-prompt/assemble` 瀑布：`references/practices.md` 第 17 行明确禁止用它增删提示文本；
- `agent.inject()` / `agent/created`：那是按 agent 注入「运行时上下文」的机制，需要在 `agent/created`
  里挂监听并自己管理 disposer；本插件的内容对所有会话一致且静态，用 `section()` 更弱、更稳；
- 自定义工具（`defineTool`）：MCP 客户端已经提供 `mcp__landrop__*`，再注册一套会造成同名重复与两套参数；
  而且 `@deepseek-ai/dsh-tools` 是 dsh 安装内的包，profile 里链接安装的 bundle 不保证能解析到它，
  引入这层依赖得不偿失。
- 直接写 profile 的 `cordis.patch.yml`：`references/host-plugin.md`「Persist your own configuration」禁止插件这样做。

## 验证记录

在本机（aarch64 Ubuntu 容器，Node 24.19）执行：

| 检查 | 命令 | 结果 |
| --- | --- | --- |
| JSON | `node -e "JSON.parse(...)"`（package.json + 两个 locale） | 通过 |
| YAML | `js-yaml` 解析 `cordis.patch.yml`（自定义 `!!js` 标量类型） | 1 层 / 2 行，字段与模板一致 |
| JS 语法 | `node --check index.js`、`node --check mcp-stdio-bridge.mjs` | 通过 |
| 宿主插件行为 | 用假的 cordis ctx 调用 `apply()` | 注册段落 `landrop:server` order 3200、`interpolate:false`；注册 skill `landrop`，frontmatter 已剥离，附 tools.md 绝对路径 |
| stdio 桥 | 起一个模拟 `/api/mcp/tool` 的 HTTP 服务，喂 initialize / tools/list / tools/call / ping / 未知方法 | 全部按 MCP 形状返回；404 映射为 `isError:true`；未知方法 -32601 |
| bash 语法 | `bash -n tools/setup-android-env.sh`、`bash -n tools/build-apk.sh` | 通过 |
| aapt2 方案 | `qemu-x86_64-static $SDK/build-tools/35.0.0/aapt2 version` | 输出 `Android Asset Packaging Tool (aapt) 2.19-11948202`（需先装 `libc6:amd64` 等） |
| 图标 | 手工构造的 SVG，64×64，原创 | 未在插件管理界面渲染验证 |
| 与 App 实现对照 | 读 `server/McpServer.kt`、`server/AgentTools.kt`、`server/ExtendedApi.kt` | 确认 `/mcp` 与 `/api/mcp/tool` 路由存在；工具名与第 8 节基本一致，差异（`project_start/stop`、`ai_chat` 参数、`fs_read` 上限）已写入 tools.md |

## 已知限制

1. **MCP 连接未在运行中的 App 上验证**。App 2.x 的工作区里已经实现
   `server/McpServer.kt`（initialize / tools/list / tools/call / ping）与
   `ExtendedApi.kt` 的 `/mcp`、`/api/mcp/tool` 路由，但本次交付时该 APK 尚未构建安装，
   本插件只能按 `docs/API.md` 第 8 节与实现代码核对，不能做端到端调用。
   连不上时 `landrop-mcp` 只是没有工具（`failOnStartupError: false` 保证不拖垮 DSH），
   会话走 skill 里的 HTTP 降级路径。已知实现差异见 `skills/landrop/references/tools.md` 末尾。
2. **工具清单对齐第 8 节**：`project_start` / `project_stop` 是否出现在工具表里取决于 App 版本，
   没有时用 `http_request` 调对应 REST；`env/interpreter` 只有 REST。
3. **提示文本是静态的**：端口、URL 改了要改补丁行；插件不会去探测实际端口（避免启动期网络请求拖慢 boot）。
4. **令牌无法自动获取**：没有只读接口能在未授权时读令牌，必须由用户从 App 里复制一次并 export。
5. **构建链只在命令行层面验证**：`aapt2` 包装可用性已实测；完整 `assembleRelease`
   受仓库当前代码状态与网络影响，属于使用时的运行时验证。
6. **界面未验证**：插件管理里的标题/描述/图标需要在安装了本 bundle 的 DSH Web UI 里确认；
   本机没有浏览器控制能力。

## 许可证

插件包随 LanDrop 仓库一起以 GPL-3.0-or-later 分发；`icon.svg` 为原创图形。

## Web UI 适配

`client.js` 是同一个 bundle 的浏览器半边（`package.json` 的 `dsh.client` + `exports["./client"]`，
不需要额外的补丁行），装上后在 DSH 网页里直接生效：

- **手机布局**：≤720px 收起侧栏、聊天列占满、输入区贴底、按钮触控目标 ≥44px、代码块横向滚动；
  ≤400px 再收一档留白。桌面（≥1280px）不受影响。
- **主题跟随**：每 15 秒（以及标签页重新可见时）读一次 PocketServe 的 `GET /api/theme`，
  把强调色写进 `--ps-*` 变量与 DSH 的 `--dsw-alias-brand-primary` / `state-business-primary` /
  `link`，明暗只在手机侧模式变化时跟随一次。失败不弹窗，保留 DSH 原生主题
  （连续失败 3 次后降为 5 分钟一次）。
- **开关**：设置 → 通用 → 「移动端适配与主题跟随」，两个开关默认都开，按浏览器保存在
  `localStorage`。
- **地址与令牌**：宿主机 `export POCKETSERVE_URL=… POCKETSERVE_TOKEN=…`；浏览器不跨源取数，
  而是走本插件注册的同源只读路由 `GET /dsh-pocketserve/theme`（`index.js` 代取）。

完整说明（扩展点、字段映射、断点行为、已知限制）见 [`docs/web-ui.md`](docs/web-ui.md)。
