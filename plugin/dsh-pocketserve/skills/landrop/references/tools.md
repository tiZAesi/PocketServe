# `mcp__landrop__*` 工具参考

工具由 LanDrop App 的 MCP 端点（`http://127.0.0.1:8080/mcp`）提供，DSH 侧由
`@deepseek-ai/dsh-mcp-client` 以 `mcp__landrop__<name>` 暴露。
**参数与语义以仓库 `docs/API.md` 第 8 节为准**，本文件补充用途、返回形状与调用片段。
App 的 2.x 实现在第 8 节之外可能还有 `project_start` / `project_stop`（见文末「版本差异」）；
**连上以后先看 `tools/list` 的实际结果**，不要只信文档。

通用约定：

- 所有路径都是**相对共享根目录**的路径，也可以写 `/storage/emulated/0/...` 这样的绝对路径；
  含 `..` 的路径会被拒绝（403）。
- 写操作在只读模式下返回 `403 {"error":"服务器处于只读模式"}`。
- 失败时 MCP 返回 `isError: true` 与中文说明；不要把它当成“工具不存在”。
- 返回值统一包在 `{ "ok": true, "result": ... }` 里（`/api/mcp/tool` 的信封）；MCP 层通常只给出 `result` 的 JSON 文本。

| 工具 | 一句话 |
| --- | --- |
| `server_status` | 服务状态：端口、IP、只读、特性、运行环境摘要 |
| `server_start` / `server_stop` / `server_restart` | 启停内置 HTTP 服务 |
| `fs_list` | 列目录 |
| `fs_read` | 读文本（≤ 1 MB） |
| `fs_write` | 覆盖写文本 |
| `fs_mkdir` | 建目录 |
| `fs_delete` | 批量删除 |
| `fs_move` | 复制 / 移动 |
| `fs_search` | 按名字递归搜索 |
| `term_exec` | 执行一条 shell 命令（持久 cwd） |
| `term_cd` | 切换终端工作目录 |
| `run_code` | 用 js / node / python 跑一段代码 |
| `http_request` | 由手机发起 HTTP 请求（接口调试） |
| `env_runtimes` | 探测解释器 / 工具链 |
| `project_list` / `project_create` | 项目列表 / 脚手架 |
| `ai_chat` | 调用 App 内置 AI，拿一次性回复 |

---

## `server_status`

**用途**：唯一可靠的“链路是否通”探针；也是写操作前的只读检查。

参数：无。

返回（同 `GET /api/status`）：

```json
{
  "app": "LanDrop Server", "version": "2.0.0", "running": true,
  "port": 8080, "url": "http://192.168.1.7:8080", "ip": "192.168.1.7",
  "deviceName": "Xiaomi 14", "root": "/storage/emulated/0", "readOnly": false,
  "authRequired": false, "uptimeSec": 128,
  "stats": { "requests": 42, "active": 1, "bytes": 1048576 },
  "ai": { "provider": "deepseek", "model": "deepseek-chat", "configured": true },
  "features": { "terminal": true, "run": true, "ai": true, "projects": true, "sandbox": true },
  "runtimes": [ { "id": "sh", "found": true, "version": "toybox 0.8.10" } ]
}
```

```json
// 调用（MCP）：工具名 mcp__landrop__server_status，无参数
{}
```

REST 降级：`curl -s -H "X-LanDrop-Token: $LANDROP_TOKEN" http://127.0.0.1:8080/api/status`

---

## `server_start` / `server_stop` / `server_restart`

**用途**：启停 App 内的 HTTP 服务；`server_start` 用于“服务没起来”的排查结论之后，不要盲试。

参数：无。返回：`{ "running": true }`。

```json
// mcp__landrop__server_restart
{}
```

---

## `fs_list`

**用途**：列目录，决定下一步路径。默认不显示隐藏文件。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 目录路径，如 `/sdcard/Download` 或 `/` |
| `hidden` | boolean/number | 否 | 非 0 时包含 `.` 开头的条目 |

返回：

```json
{
  "path": "Download",
  "count": 2,
  "entries": [
    { "name": "photo.jpg", "path": "Download/photo.jpg", "dir": false, "size": 204800,
      "mtime": 1730000000000, "kind": "image", "mime": "image/jpeg", "writable": true },
    { "name": "projects", "path": "Download/projects", "dir": true, "size": 0,
      "mtime": 1730000000000, "kind": "folder", "mime": "inode/directory", "writable": true }
  ]
}
```

```json
// mcp__landrop__fs_list
{ "path": "/sdcard/Download", "hidden": false }
```

---

## `fs_read`

**用途**：读文本文件到上下文。默认上限 1 MB，超出会截断并标记。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 文件路径 |
| `maxBytes` | number | 否 | 本次最多读多少字节 |

返回：`{ "content": "...", "truncated": false }`

```json
// mcp__landrop__fs_read
{ "path": "/sdcard/Download/notes.md", "maxBytes": 65536 }
```

不要用它读二进制（图片、APK、视频）：只会得到乱码。改用 `/api/raw?path=` 的 URL 交给用户或 `http_request`。

---

## `fs_write`

**用途**：覆盖写文本文件（父目录必须存在，需要时先 `fs_mkdir`）。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 文件路径 |
| `content` | string | 是 | 完整的新内容（不是追加） |

返回：`{ "ok": true, "size": 42 }`

```json
// mcp__landrop__fs_write
{ "path": "/sdcard/Download/hello.txt", "content": "hello\n" }
```

修改已有文件：先 `fs_read`，改完整体写回。没有局部替换工具。

---

## `fs_mkdir`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 父目录 |
| `name` | string | 是 | 新目录名（单层） |

返回：`{ "ok": true, "path": "Download/build" }`

```json
// mcp__landrop__fs_mkdir
{ "path": "/sdcard/Download", "name": "build" }
```

---

## `fs_delete`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `paths` | string[] | 是 | 要删除的文件/目录（目录递归删除） |

返回：`{ "ok": true, "deleted": ["Download/tmp"], "failed": [] }`；`ok` 为 `false` 表示有失败项，
`failed` 里是 `{path, error}` 之类的条目。

```json
// mcp__landrop__fs_delete（删除前先 fs_list 核对路径）
{ "paths": ["/sdcard/Download/tmp"] }
```

破坏性操作：先说明目标并取得用户确认。

---

## `fs_move`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `paths` | string[] | 是 | 源路径列表 |
| `dest` | string | 是 | 目标目录 |
| `move` | boolean | 否 | `true` 移动（剪切），省略 / `false` 复制 |

返回：`{ "ok": true, "paths": ["Download/a.txt"], "failed": [], "move": true }`

```json
// mcp__landrop__fs_move
{ "paths": ["/sdcard/Download/a.txt"], "dest": "/sdcard/Download/archive", "move": true }
```

同名冲突会进 `failed`，不会静默覆盖。

---

## `fs_search`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 起始目录（递归） |
| `q` | string | 是 | 名字关键词（不区分大小写） |

返回：`{ "query": "log", "path": "Download", "count": 1, "entries": [ { "name": "task.log", "path": "Download/task.log", "dir": false, "size": 120, "mtime": 1730000000000, "kind": "text", "mime": "text/plain", "writable": true } ] }`

```json
// mcp__landrop__fs_search
{ "path": "/sdcard/Download", "q": "log" }
```

按**内容**搜索没有工具：用 `term_exec` 跑 `grep -rn --include=*.kt "关键词" dir 2>/dev/null | head -50`。

---

## `term_exec`

**用途**：执行一条 shell 命令。cwd 与会话内存态由服务端保留，命令本身交给 `/system/bin/sh -c`，
支持管道、重定向、`&&`；**没有 TTY**，交互式程序会卡住。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `cmd` | string | 是 | 命令 |
| `cwd` | string | 否 | 本次工作目录（不改变会话 cwd） |
| `timeoutMs` | number | 否 | 超时，默认 30000 |

返回：

```json
{ "ok": true, "code": 0, "stdout": "total 2\n", "stderr": "", "ms": 42,
  "cwd": "/sdcard", "truncated": false }
```

`ok: false` 且 `code: -1` 表示超时或被取消；输出上限 512 KB，超出 `truncated: true`。

```json
// mcp__landrop__term_exec
{ "cmd": "ls -l | head", "cwd": "/sdcard/Download", "timeoutMs": 15000 }
```

长任务：`nohup sh -c '...' >/sdcard/task.log 2>&1 &`，随后用 `fs_read` 轮询日志，不要反复 `timeoutMs` 拉长。

---

## `term_cd`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 是 | 新工作目录 |

返回：`{ "cwd": "/sdcard/Download" }`

```json
// mcp__landrop__term_cd
{ "path": "/sdcard/Download" }
```

之后不带 `cwd` 的 `term_exec` 都在这里执行。

---

## `run_code`

**用途**：跑一段代码而不是一条命令。`js` 走内置 Rhino 引擎（不依赖手机装 Node），
`node` / `python` 需要 `env_runtimes` 里能找到解释器，否则 `501`。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `lang` | `sh` \| `js` \| `python` \| `node` \| `html` | 是 | 引擎 |
| `code` | string | 是 | 源码 |
| `timeoutMs` | number | 否 | 超时，默认 30000 |
| `stdin` / `cwd` | string | 否 | 标准输入 / 工作目录（`/api/run` 支持） |

返回：`{ "ok": true, "code": 0, "stdout": "hi\n", "stderr": "", "ms": 8, "engine": "sh" }`

```json
// mcp__landrop__run_code
{ "lang": "js", "code": "print(JSON.stringify({n: 1+1}))", "timeoutMs": 10000 }
```

`html` 不执行，只返回预览说明。

---

## `http_request`

**用途**：由**手机**发 HTTP 请求，用来探测手机本机或同局域网的接口；返回体上限 1 MB。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `method` | string | 是 | `GET` / `POST` / `PUT` / `DELETE` … |
| `url` | string | 是 | 完整 URL；非法协议或解析失败会被拒绝 |
| `headers` | object | 否 | 请求头 |
| `body` | string | 否 | 请求体 |
| `timeoutMs` | number | 否 | 默认 20000 |

返回：

```json
{ "ok": true, "status": 200, "statusText": "OK", "ms": 12, "size": 512,
  "headers": { "content-type": "application/json" }, "body": "{...}", "truncated": false }
```

```json
// mcp__landrop__http_request
{ "method": "GET", "url": "http://127.0.0.1:8080/api/status", "headers": { "Accept": "application/json" } }
```

请求会记入 App 的接口调试历史（最多 50 条）。不要把令牌写进 `headers` 再提交到仓库。

---

## `env_runtimes`

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `refresh` | boolean/number | 否 | 真值时重新探测（否则用缓存） |

返回：

```json
{
  "shell": "/system/bin/sh",
  "items": [
    { "id": "sh", "label": "Shell", "found": true, "path": "/system/bin/sh", "version": "toybox 0.8.10" },
    { "id": "js", "label": "内置 JS (Rhino)", "found": true, "builtin": true, "version": "1.7.15" },
    { "id": "node", "label": "Node.js", "found": false, "hint": "在 Termux 中安装后填写路径" }
  ],
  "searchPaths": ["/system/bin", "/data/data/com.termux/files/usr/bin", "/sdcard/.landrop/bin"]
}
```

```json
// mcp__landrop__env_runtimes
{ "refresh": true }
```

`found: false` 时不要硬跑该解释器的命令；用 `js` 或让用户安装后在 App 里登记路径（`POST /api/env/interpreter`）。

---

## `project_list` / `project_create`

**用途**：项目放在 `<共享目录>/.landrop/projects/<name>/`。

`project_list` 无参数，返回项目数组（含 `name`、`kind`、修改时间等）。

`project_create` 参数：

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `name` | string | 是 | 项目名（同时是目录名与预览路径段） |
| `kind` | `static` \| `node` \| `python` \| `api` | 是 | 脚手架类型 |

返回：`{ "ok": true, "name": "demo", "path": ".landrop/projects/demo" }`

```json
// mcp__landrop__project_create
{ "name": "demo", "kind": "static" }
```

创建后：静态预览 `http://<ip>:8080/p/demo/`；`node` / `python` / `api` 项目要启动才有服务端口：
`tools/list` 里有 `project_start` / `project_stop` 就直接用，否则用 `http_request` 调
`POST /api/project/start {name}` / `POST /api/project/stop {name}`。

---

## `ai_chat`

**用途**：调用 App 内置 AI（服务端持 key，DeepSeek 默认），拿一次性非流式回复。
只在用户明确要用 App 里的 AI 时使用；日常对话走当前 DSH 会话。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `messages` | array | 二选一 | OpenAI Chat 格式 `[{role, content}]`（按第 8 节契约） |
| `prompt` | string | 二选一 | 单轮提示的简写（2.x 实现只接受这个） |
| `system` | string | 否 | 覆盖系统提示（2.x 实现支持） |

返回：`{ "reply": "..." }`

```json
// mcp__landrop__ai_chat
{ "prompt": "用一句话说明这个目录里有什么" }
```

```json
// 完整消息形式
{ "messages": [ { "role": "user", "content": "总结 /sdcard/Download/notes.md" } ] }
```

注意：`/api/ai/chat` 是 SSE 流；`ai_chat` 是它的非流式封装，超长回答可能被截断。

---

## 出错时的含义

| 返回 | 含义 | 下一步 |
| --- | --- | --- |
| `404 {"error":"未知工具"}` | 该 App 版本没有这个工具 | 查 `docs/API.md` 第 8 节的版本差异，改用 REST |
| `401` | 缺令牌或令牌失效 | 用户在 App「设置 → API 令牌」重置后重设 `LANDROP_TOKEN` |
| `403 服务器处于只读模式` | 只读模式 | 请用户关闭只读，或只做读操作 |
| `501` | 解释器不存在 | 换 `js`，或登记解释器路径 |
| 连接失败 / 超时 | 服务没起来或端口不对 | `server_status` → 请用户在 App 首页启动 |

---

## 版本差异（以 `tools/list` 为准）

| 项 | 第 8 节契约 | 2.x 实现可能不同 |
| --- | --- | --- |
| 工具集 | 见文首表格（19 个） | 可能多出 `project_start` / `project_stop`（内部走 `Projects.start/stop`） |
| `ai_chat` 参数 | `messages[]` 或 `prompt` | 只接受 `prompt`（可加 `system`），`messages` 会被忽略 |
| `fs_read` 上限 | 1 MB | 实现里是 256 KB，超限报错而不是截断 |
| 协议版本 | Streamable HTTP | 服务端固定回 `2024-11-05`，客户端应接受服务端版本 |

差异不是错误：**先 `tools/list`，再按返回的 `inputSchema` 调**。文档与实现不一致时，
以 App 的实际返回为准，并在报告里指出差异。
