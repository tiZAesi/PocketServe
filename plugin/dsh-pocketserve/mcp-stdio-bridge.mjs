#!/usr/bin/env node
/**
 * LanDrop stdio ↔ HTTP MCP 桥（零依赖 Node ESM）。
 *
 * 用途：DSH 跑在电脑上、手机在同一个局域网时，用 stdio 传输把
 * LanDrop 的 `POST /api/mcp/tool` 包装成一个标准 MCP server。
 *
 * 用法：
 *   LANDROP_URL=http://192.168.1.7:8080 LANDROP_TOKEN=... \
 *     node mcp-stdio-bridge.mjs
 *
 * 实现的方法：initialize、notifications/initialized、ping、tools/list、tools/call。
 * 其余方法返回 JSON-RPC -32601；协议是逐行 JSON（MCP stdio transport）。
 * 日志一律走 stderr —— stdout 只能有 JSON-RPC 消息。
 *
 * 环境变量：
 *   LANDROP_URL    默认 http://127.0.0.1:8080
 *   LANDROP_TOKEN  API 令牌，作为 X-LanDrop-Token 发送；未设置则不发送
 *   LANDROP_TIMEOUT_MS  单次工具调用超时，默认 60000
 */

import { createInterface } from 'node:readline'

const VERSION = '0.1.0'
const SERVER_NAME = 'landrop'
const SUPPORTED_PROTOCOLS = ['2025-06-18', '2025-03-26', '2024-11-05', '2024-10-07']
const BASE_URL = (process.env.LANDROP_URL ?? 'http://127.0.0.1:8080').replace(/\/+$/, '')
const TOKEN = process.env.LANDROP_TOKEN ?? ''
const TIMEOUT_MS = Number.parseInt(process.env.LANDROP_TIMEOUT_MS ?? '60000', 10)

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  process.stderr.write(
    [
      'LanDrop stdio MCP bridge',
      '',
      '环境变量：',
      '  LANDROP_URL         默认 http://127.0.0.1:8080',
      '  LANDROP_TOKEN       API 令牌（X-LanDrop-Token）；未设置则不发送',
      '  LANDROP_TIMEOUT_MS  单次调用超时，默认 60000',
      '',
      '在 DSH 的 mcp-client 配置里使用：',
      "  transport: stdio",
      '  command: node',
      '  args: [\"/path/to/mcp-stdio-bridge.mjs\"]',
      '',
    ].join('\n'),
  )
  process.exit(0)
}

const stringParam = (description) => ({ type: 'string', description })
const numberParam = (description) => ({ type: 'number', description })
const boolParam = (description) => ({ type: 'boolean', description })

function objectSchema(properties = {}, required = []) {
  return {
    type: 'object',
    properties,
    ...(required.length === 0 ? {} : { required }),
    additionalProperties: false,
  }
}

/**
 * 工具清单：与 skills/landrop/references/tools.md、docs/API.md 第 8 节一致。
 * inputSchema 只声明该版本确实接受的参数。
 */
const TOOLS = [
  {
    name: 'server_status',
    description: 'LanDrop 服务状态：端口、IP、共享根目录、只读、特性与运行环境摘要。',
    inputSchema: objectSchema(),
  },
  {
    name: 'server_start',
    description: '启动 LanDrop 内置 HTTP 服务，返回 {running}。',
    inputSchema: objectSchema(),
  },
  {
    name: 'server_stop',
    description: '停止 LanDrop 内置 HTTP 服务，返回 {running}。',
    inputSchema: objectSchema(),
  },
  {
    name: 'server_restart',
    description: '重启 LanDrop 内置 HTTP 服务，返回 {running}。',
    inputSchema: objectSchema(),
  },
  {
    name: 'fs_list',
    description: '列出目录内容（不含 . 开头条目，除非 hidden 非 0）。',
    inputSchema: objectSchema(
      { path: stringParam('目录路径，如 /sdcard/Download'), hidden: boolParam('是否包含隐藏项') },
      ['path'],
    ),
  },
  {
    name: 'fs_read',
    description: '读取文本文件内容，默认上限 1 MB。',
    inputSchema: objectSchema(
      { path: stringParam('文件路径'), maxBytes: numberParam('本次最多读取的字节数') },
      ['path'],
    ),
  },
  {
    name: 'fs_write',
    description: '覆盖写入文本文件（父目录需存在）。',
    inputSchema: objectSchema(
      { path: stringParam('文件路径'), content: stringParam('完整的新内容') },
      ['path', 'content'],
    ),
  },
  {
    name: 'fs_mkdir',
    description: '在指定目录下创建单层目录。',
    inputSchema: objectSchema({ path: stringParam('父目录'), name: stringParam('新目录名') }, [
      'path',
      'name',
    ]),
  },
  {
    name: 'fs_delete',
    description: '删除文件或目录（目录递归）。破坏性操作。',
    inputSchema: objectSchema(
      { paths: { type: 'array', items: { type: 'string' }, description: '要删除的路径列表' } },
      ['paths'],
    ),
  },
  {
    name: 'fs_move',
    description: '复制或移动文件/目录到目标目录。',
    inputSchema: objectSchema(
      {
        paths: { type: 'array', items: { type: 'string' }, description: '源路径列表' },
        dest: stringParam('目标目录'),
        move: boolParam('true 为移动，省略或 false 为复制'),
      },
      ['paths', 'dest'],
    ),
  },
  {
    name: 'fs_search',
    description: '在目录下按名字递归搜索。',
    inputSchema: objectSchema(
      { path: stringParam('起始目录'), q: stringParam('名字关键词') },
      ['path', 'q'],
    ),
  },
  {
    name: 'term_exec',
    description: '在设备上执行一条 shell 命令（/system/bin/sh -c，无 TTY，输出上限 512KB）。',
    inputSchema: objectSchema(
      {
        cmd: stringParam('要执行的命令，支持管道与 &&'),
        cwd: stringParam('本次工作目录'),
        timeoutMs: numberParam('超时毫秒，默认 30000'),
      },
      ['cmd'],
    ),
  },
  {
    name: 'term_cd',
    description: '切换终端会话的工作目录，返回 {cwd}。',
    inputSchema: objectSchema({ path: stringParam('新工作目录') }, ['path']),
  },
  {
    name: 'run_code',
    description: '运行一段代码：sh / js（内置 Rhino）/ python / node / html。',
    inputSchema: objectSchema(
      {
        lang: {
          type: 'string',
          enum: ['sh', 'js', 'python', 'node', 'html'],
          description: '引擎；js 始终可用',
        },
        code: stringParam('源码'),
        timeoutMs: numberParam('超时毫秒，默认 30000'),
      },
      ['lang', 'code'],
    ),
  },
  {
    name: 'http_request',
    description: '由手机发起 HTTP 请求（接口调试），响应体上限 1 MB。',
    inputSchema: objectSchema(
      {
        method: stringParam('HTTP 方法'),
        url: stringParam('完整 URL'),
        headers: { type: 'object', description: '请求头', additionalProperties: { type: 'string' } },
        body: stringParam('请求体'),
        timeoutMs: numberParam('超时毫秒，默认 20000'),
      },
      ['method', 'url'],
    ),
  },
  {
    name: 'env_runtimes',
    description: '探测设备上可用的 shell / js / node / python / git 解释器。',
    inputSchema: objectSchema({ refresh: boolParam('是否重新探测') }),
  },
  {
    name: 'project_list',
    description: '列出 LanDrop 项目（<共享目录>/.landrop/projects）。',
    inputSchema: objectSchema(),
  },
  {
    name: 'project_create',
    description: '创建项目脚手架：static / node / python / api。',
    inputSchema: objectSchema(
      {
        name: stringParam('项目名'),
        kind: {
          type: 'string',
          enum: ['static', 'node', 'python', 'api'],
          description: '脚手架类型',
        },
      },
      ['name', 'kind'],
    ),
  },
  {
    name: 'ai_chat',
    description: '调用 App 内置 AI 取一次性非流式回复，参数为 messages[] 或 prompt。',
    inputSchema: objectSchema({
      messages: {
        type: 'array',
        description: 'OpenAI Chat 格式消息',
        items: {
          type: 'object',
          properties: { role: stringParam('user/assistant/system'), content: stringParam('内容') },
          required: ['role', 'content'],
        },
      },
      prompt: stringParam('单轮提示的简写'),
    }),
  },
]

function send(message) {
  process.stdout.write(`${JSON.stringify(message)}\n`)
}

function sendResult(id, result) {
  send({ jsonrpc: '2.0', id, result })
}

function sendError(id, code, message, data) {
  send({ jsonrpc: '2.0', id, error: { code, message, ...(data === undefined ? {} : { data }) } })
}

function textResult(text, isError = false) {
  return { content: [{ type: 'text', text }], ...(isError ? { isError: true } : {}) }
}

function pickProtocol(requested) {
  return SUPPORTED_PROTOCOLS.includes(requested) ? requested : SUPPORTED_PROTOCOLS[0]
}

async function callTool(name, args) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), Number.isFinite(TIMEOUT_MS) ? TIMEOUT_MS : 60000)
  let response
  try {
    response = await fetch(`${BASE_URL}/api/mcp/tool`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        ...(TOKEN === '' ? {} : { 'X-LanDrop-Token': TOKEN }),
      },
      body: JSON.stringify({ name, args: args ?? {} }),
      signal: controller.signal,
    })
  } finally {
    clearTimeout(timer)
  }

  const raw = await response.text()
  let payload
  try {
    payload = raw === '' ? {} : JSON.parse(raw)
  } catch {
    return textResult(`LanDrop 返回了非 JSON 响应（HTTP ${response.status}）：${raw.slice(0, 500)}`, true)
  }

  if (!response.ok) {
    const detail = typeof payload.error === 'string' ? payload.error : raw.slice(0, 500)
    return textResult(`HTTP ${response.status}：${detail}`, true)
  }

  const value = Object.hasOwn(payload, 'result') ? payload.result : payload
  return textResult(JSON.stringify(value, null, 2), payload.ok === false)
}

async function handle(message) {
  const { id, method, params } = message
  const isNotification = id === undefined || id === null

  switch (method) {
    case 'initialize': {
      sendResult(id, {
        protocolVersion: pickProtocol(params?.protocolVersion),
        capabilities: { tools: { listChanged: false } },
        serverInfo: { name: SERVER_NAME, version: VERSION },
        instructions:
          'LanDrop Server：Android 手机上的局域网文件站，附带终端、运行环境、项目、接口调试与内置 AI。' +
          `所有工具都是 POST ${BASE_URL}/api/mcp/tool 的封装；路径相对设备共享目录；写操作在只读模式下会失败。`,
      })
      return
    }
    case 'notifications/initialized':
    case 'notifications/cancelled':
      return
    case 'ping':
      if (!isNotification) sendResult(id, {})
      return
    case 'tools/list':
      sendResult(id, { tools: TOOLS })
      return
    case 'tools/call': {
      const name = params?.name
      if (typeof name !== 'string' || name === '') {
        sendError(id, -32602, 'tools/call 需要字符串参数 name')
        return
      }
      if (!TOOLS.some((tool) => tool.name === name)) {
        sendError(id, -32602, `未知工具：${name}`, { tools: TOOLS.map((tool) => tool.name) })
        return
      }
      try {
        sendResult(id, await callTool(name, params?.arguments))
      } catch (error) {
        if (error?.name === 'AbortError') {
          sendResult(id, textResult(`LanDrop 调用超时（${TIMEOUT_MS} ms）：${BASE_URL}`, true))
          return
        }
        sendResult(
          id,
          textResult(
            `无法连接 LanDrop（${BASE_URL}）：${error?.message ?? error}。请确认 App 已启动文件站，且 LANDROP_URL 正确。`,
            true,
          ),
        )
      }
      return
    }
    case 'resources/list':
      sendResult(id, { resources: [] })
      return
    case 'resources/templates/list':
      sendResult(id, { resourceTemplates: [] })
      return
    case 'prompts/list':
      sendResult(id, { prompts: [] })
      return
    default:
      if (isNotification) return
      sendError(id, -32601, `未实现的方法：${String(method)}`)
  }
}

const rl = createInterface({ input: process.stdin, crlfDelay: Infinity })

rl.on('line', (line) => {
  const text = line.trim()
  if (text === '') return
  let message
  try {
    message = JSON.parse(text)
  } catch (error) {
    sendError(null, -32700, `JSON 解析失败：${error.message}`)
    return
  }
  Promise.resolve(handle(message)).catch((error) => {
    process.stderr.write(`bridge error: ${error?.stack ?? error}\n`)
    if (message?.id !== undefined && message?.id !== null) {
      sendError(message.id, -32603, `内部错误：${error?.message ?? error}`)
    }
  })
})

rl.on('close', () => {
  process.exitCode = 0
})

process.stderr.write(`landrop-bridge: ${BASE_URL} (token ${TOKEN === '' ? 'none' : 'set'})\n`)
