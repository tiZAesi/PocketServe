---
name: landrop
description: 与这台 Android 手机上的 LanDrop Server 协作：局域网文件站、内置终端、运行环境、项目、接口调试、内置 AI，以及在手机上构建 APK。
whenToUse: 用户提到 LanDrop、手机文件站、手机服务器、把手机当开发机、在手机上跑命令 / 构建 APK，或需要操作 LanDrop App 界面时。
---

# LanDrop Server

LanDrop 把 Android 手机变成一个局域网文件站，并附带终端、运行环境、项目、接口调试和内置 AI。
DSH 通过 MCP（`mcp__landrop__*`）或 HTTP（`http://127.0.0.1:8080/api/...`）使用它。

先读这一段，再动手：

- **未知即探测。** 不要假设服务在跑、工具已连上、解释器已安装。先 `server_status`。
- **令牌不进上下文。** 用 `X-LanDrop-Token` 请求头，值取自环境变量 `LANDROP_TOKEN`
  （或 App「设置 → API 令牌」）。永远不要把真实令牌写进回复、文件、提交信息或日志。
- **写操作先看只读。** `server_status.readOnly === true` 时一切写请求返回
  `403 {"error":"服务器处于只读模式"}`。

## 1. 能力清单

| 能力 | MCP 工具 | 等价 REST |
| --- | --- | --- |
| 服务状态 / 启停 | `server_status`、`server_start`、`server_stop`、`server_restart` | `GET /api/status` |
| 列目录 / 搜索 | `fs_list`、`fs_search` | `/api/list`、`/api/search` |
| 读 / 写 / 建 / 删 / 搬 | `fs_read`、`fs_write`、`fs_mkdir`、`fs_delete`、`fs_move` | `/api/text`、`/api/save`、`/api/mkdir`、`/api/delete`、`/api/transfer` |
| 终端（持久 cwd） | `term_exec`、`term_cd` | `/api/term/exec`、`/api/term/cd` |
| 代码运行 | `run_code` | `/api/run` |
| 解释器探测 | `env_runtimes` | `/api/env/runtimes` |
| 项目脚手架 / 启停 | `project_list`、`project_create` | `/api/project/*` |
| 接口调试（服务端发请求） | `http_request` | `/api/http/request` |
| 内置 AI（服务端有 key） | `ai_chat` | `/api/ai/chat`（SSE） |

参数、返回结构与真实示例见 `references/tools.md`；契约本身见仓库 `docs/API.md` 第 8 节。

## 2. 开场三步（只做一次）

1. `server_status` —— 服务是否在跑、`port`、`ip`、`readOnly`、`features`、`runtimes`。
2. `env_runtimes`（必要时 `refresh: true`）—— 有没有 `node` / `python` / `git`，决定后面能不能跑项目。
3. 选一个最小只读动作确认链路：`fs_list` 根目录（通常是 `/storage/emulated/0`）。

MCP 工具不存在或调用报错 → 走第 6 节的 HTTP 降级，不要反复重试同名工具。

## 3. 工具选择决策树

```
要做什么？
├─ 看文件内容
│   ├─ 文本且 ≤ 1 MB ………………………………… fs_read（超限返回 truncated）
│   ├─ 二进制 / 视频 / 大文件 ……………………… 不要读进上下文；给用户 URL /api/raw?path=
│   └─ 只想知道有哪些文件 …………………………… fs_list（hidden 默认 0）
├─ 改文件
│   ├─ 小段文本覆盖 ……………………………………… fs_write
│   ├─ 多处局部修改 ……………………………………… fs_read → 改 → fs_write（没有 patch 工具）
│   └─ 需要 shell 生成（解压、管道、权限）…… term_exec
├─ 找东西
│   ├─ 按名字 ……………………………………………… fs_search（服务端递归）
│   └─ 按内容 ……………………………………………… term_exec: grep -rn "x" dir 2>/dev/null | head -50
├─ 跑东西
│   ├─ 一条系统命令 / 管道 / && …………………… term_exec（每次都从当前 cwd 开始）
│   ├─ JS 片段、算法验证 ……………………………… run_code lang=js（内置 Rhino，永远可用）
│   ├─ Node / Python 脚本 …………………………… run_code lang=node|python（先确认 env_runtimes found）
│   └─ 有状态、要进目录、要多步 ………………… term_cd 之后连续 term_exec
└─ 服务端发 HTTP 请求（探测本机或局域网接口）… http_request（不要用 term_exec 里的 curl 兜圈子）
```

**`fs_read` 还是 `term_exec`？** 读单个文本文件用 `fs_read`（有 `maxBytes`、截断标记、不会混入 shell 噪声）。
需要 `head` / `tail` / `sed` / `grep` 组合、或要一次检查多个文件时才用 `term_exec`。

**什么时候 `run_code` 比 `term_exec` 好？** 纯计算、JSON 转换、正则验证、拼装字符串这类「不需要文件系统副作用」的活：
`run_code` 不经过 shell，不会被引号转义坑到；`js` 引擎内置，不依赖手机装没装 Node。

**终端不是 TTY。** 命令交给 `/system/bin/sh -c`，支持管道、重定向、`&&`，但没有交互式程序
（`vim`、`top`、`ssh` 的密码提示都会卡住），单次输出上限 512 KB，`timeoutMs` 默认 30 秒。
长任务拆小步，或写到后台：`nohup sh -c '...' >/sdcard/task.log 2>&1 &` 然后轮询 `fs_read` 日志。

## 4. 常见工作流

**在手机上构建这个 APK**

1. `term_exec`：`bash plugin/dsh-pocketserve/tools/setup-android-env.sh`（幂等，装 JDK 17、SDK 35、Gradle 8.9、aapt2 包装）。
2. `term_exec`：`bash plugin/dsh-pocketserve/tools/build-apk.sh`。
3. 产物：`app/build/outputs/apk/release/app-release.apk`；用 `fs_list` 确认大小，再 `run_code` 或 `term_exec: ls -l` 复核。

细节与排错见插件 `tools/README.md`（aapt2 exec format error、SDK licenses、内存不足、Gradle 下载超时）。

**项目脚手架 + 预览**

`project_create {name, kind}` → `project_start`（需要时）→ 预览地址 `http://<ip>:8080/p/<name>/`。
`kind` 取 `static` / `node` / `python` / `api`；`node`、`python` 依赖 `env_runtimes` 里对应解释器找到。

**接口调试**

优先 `http_request`：请求由手机发出，能访问手机自己的 `127.0.0.1:8080`，也能访问同一局域网里的服务。
返回体上限 1 MB，超限 `truncated: true`。

## 5. Android 无障碍操控（DSHA / DSH Go）

有些事只能点界面：启动文件站、查看 / 重置 API 令牌、改端口与共享目录、授予「所有文件访问」。
在装了 DSHA（或 DSH Go）的这台手机上：

1. **先 `android_control({action:"begin"})`**，再开始任何读屏或点击。
2. **先看再点**：`android_get_state` 拿到当前 `treeId` / `nodeId` 与各节点 `supportedActions`，
   按节点文本定位（底栏标签「服务」「终端」「开发」「AI」「设置」、按钮「启动文件站」），
   用 `android_node({action:"click"})` 做语义点击。
3. **每步重新观察**：动作成功会带回新观察；换了界面就重新读屏，不要凭记忆连点。
4. **需要坐标时才用截图**：`android_screenshot` 返回 `coordinatesAvailable: true` 与 `observationId` 后，
   `android_click({observationId, x, y})`；下一步要用坐标必须重新截图。读屏树不能授权坐标点击。
5. **UNKNOWN / PARTIAL 不重放。** 先 `android_get_state` 或 `android_screenshot` 核对实际状态，
   再决定是否继续；不要换通道、换屏或换工具“兜底重试”。
6. **语义被拒不等于改用坐标。** 节点动作被拒绝时重新读屏找可点节点，或明确选择新的截图坐标路径。
7. **令牌页面是敏感界面**：读到令牌只用于填环境变量，不复制到聊天；出现密码 / 验证码输入时交给用户本人。
8. 结束时 `android_control({action:"finish"})`。

底栏是 2.x 设计目标（服务 / 终端 / 开发 / AI / 设置）；旧版本只有单页（状态卡 + 设置按钮）。
**永远以实际读屏树里的文本为准**，不要按固定坐标盲点。

## 6. MCP 不通时的 HTTP 降级

```bash
# 只用环境变量里的令牌，不要 echo 它
curl -s -H "X-LanDrop-Token: $LANDROP_TOKEN" http://127.0.0.1:8080/api/status
curl -s -H "X-LanDrop-Token: $LANDROP_TOKEN" "http://127.0.0.1:8080/api/list?path=/sdcard/Download"
curl -s -H "X-LanDrop-Token: $LANDROP_TOKEN" -H 'content-type: application/json' \
  -d '{"cmd":"ls -l","cwd":"/sdcard"}' http://127.0.0.1:8080/api/term/exec
```

统一工具入口（更省事，一次就能调任意工具）：

```bash
curl -s -H "X-LanDrop-Token: $LANDROP_TOKEN" -H 'content-type: application/json' \
  -d '{"name":"fs_list","args":{"path":"/sdcard"}}' http://127.0.0.1:8080/api/mcp/tool
```

`/api/mcp/tool` 是 App 2.x 才有的；旧版本只能逐个走 `/api/...`。

## 7. 故障排查

| 现象 | 先查 | 处理 |
| --- | --- | --- |
| 连接被拒绝 / `Could not connect` | `server_status` 或 `ss -ltn 2>/dev/null \| grep 8080` | 服务没启动：请用户在 App 首页启动；或 `server_start` |
| 端口占用 | `term_exec: cat /proc/net/tcp \| grep 1F90`（8080 = 0x1F90） | 让 App 换端口（设置），或结束占用进程前先确认不是系统进程 |
| `401` / 令牌无效 | 令牌是否被重置 | 用户在 App「设置 → API 令牌」重置后重新 `export LANDROP_TOKEN=...`；不要在聊天里贴令牌 |
| `403 只读模式` | `server_status.readOnly` | 只读模式下不做写操作；需要写就请用户关闭只读 |
| 文件列表为空 / 只看到 App 目录 | 是否授予「所有文件访问」 | 让用户在系统设置授予权限；未授权时只能访问应用专属目录 |
| 搜索超时 | 目录是否巨大（如 `/sdcard/Android`） | 缩小 `path`，或 `term_exec` 里加 `-maxdepth`、`head` |
| `run_code` 返回 501 | `env_runtimes` 里该解释器 `found: false` | 用 `js`，或 `env/interpreter` 登记 Termux 里的路径 |
| 项目启动失败 | `project_status`、端口冲突 | 换 `kind`、看返回的 stderr；`node` 项目要求找得到 node |
| MCP 工具全部消失 | DSH 日志里的 mcp-client 报错 | App 没开 / `/mcp` 未实现 → 走第 6 节 HTTP 降级 |
| aapt2 `exec format error` | 是否 arm64 且未装 qemu 包装 | 跑 `tools/setup-android-env.sh`，见 `tools/README.md` |

## 8. 安全边界

- LanDrop 是**明文 HTTP**、默认无密码：只在可信局域网使用，**不要做端口转发或公网暴露**。
  要跨网络访问，用 SSH 隧道 / VPN，不要直接改路由器映射。
- 令牌等价于完整 API 权限（`acl: "full"`）：不写进代码、不提交、不贴聊天、不进日志。
- 破坏性操作（`fs_delete`、`fs_move`、`server_stop`、覆盖写）先说明目标路径与影响，得到用户确认；
  删除前用 `fs_list` 确认路径，不要对 `/storage/emulated/0` 根目录做批量删除。
- 只读模式是对用户的保护：不要用 `term_exec` 绕开它去写文件。
- 手机上的 `/system`、`/data` 多数不可写；不要把构建产物或缓存放在系统目录。

## 9. 参考

- `references/tools.md` —— 每个 `mcp__landrop__*` 工具的用途、参数、返回示例、调用片段。
- 仓库 `docs/API.md` —— 完整 HTTP / WebSocket 契约（第 8 节为统一工具入口）。
- 插件 `tools/README.md` —— Android 构建链安装与排错。
