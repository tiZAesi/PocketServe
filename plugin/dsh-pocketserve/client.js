/**
 * PocketServe（原 LanDrop Server）的 Web UI 客户端插件。
 *
 * 只使用本机 DSH 真实存在的 Client 扩展点，依据：
 * - `skills/cordis-plugin-development/references/ui-plugin.md`「Client module」：
 *   浏览器产物注册一个 lazy factory，id 等于包名，React 从浏览器模块表 `require('react')`；
 * - 同文件「Keep factories free of side effects」：样式、计时器、监听器一律在 `apply`
 *   内用 `ctx.effect` 注册并返回清理函数；
 * - `@deepseek-ai/dsh-client-ui-theme` README「Registering a theme」与
 *   `ThemeRuntime.overrideTokens(source, tokens)`：第三方主题通过 `{ light, dark }`
 *   成对的别名 token 覆盖层叠到当前主题上（不是改 `document` 里写死的颜色）；
 * - `@deepseek-ai/dsh-client-ui-settings` README「Filling the settings slots」：
 *   `settings.general.item` 是「General 页面里一行设置」的席位，由
 *   ui-settings-general 在运行时声明，注册方通过 `ctx.slots.inject` 等它出现；
 *   槽位文档见 runner 里的 `settings.general.item` 条目（「a row draws its own internals,
 *   including its label … through your own inject face」）。
 *
 * 两件事：
 * 1. 移动端适配：注入一张全局样式表（`:root` 变量 + `@media (max-width: 720px)`），
 *    窄屏收起侧栏、聊天列占满、输入区贴底、触控目标 ≥44px、代码块横向滚动。
 * 2. 主题跟随：轮询 `GET /api/theme`（同源代理优先，直连兜底），把强调色写进
 *    `--ps-*` CSS 变量与 DSH 别名 token，明暗只在 PocketServe 模式变化时跟随一次。
 *
 * 失败一律静默降级：不弹窗、不阻塞页面，保留 DSH 原生主题。
 *
 * @module @tizaesi/dsh-pocketserve/client
 */

/** Client 工厂 id 必须等于包名（ui-plugin.md「Client module」）。 */
const PLUGIN_ID = '@tizaesi/dsh-pocketserve'

/** 设置行文案的 locale 命名空间（`ctx.locale.register(ns, { zh, en })` 要求 zh/en 基线）。 */
const NS = 'landrop.webui'

/** 注入的 <style> 标记，卸载时按 data-plugin 精确移除。 */
const STYLE_KEY = `${PLUGIN_ID}/web-ui.css`

/** 浏览器侧偏好（每个浏览器各自保存；开关默认全开）。 */
const PREF_KEY = 'dsh-pocketserve:webui'

/** 直连兜底配置的存储键（环境变量只有 Host 能读，见 docs/web-ui.md）。 */
const CONFIG_KEY = 'dsh-pocketserve:webui:config'

/** Host 半部分注册的同源代理（index.js），浏览器优先走它，避开跨源限制。 */
const PROXY_PATH = '/dsh-pocketserve/theme'

/** 默认轮询间隔与降级间隔（连续失败 3 次后）。 */
const POLL_MS = 15000
const RETRY_MS = 300000
const MAX_FAST_FAILURES = 3

/** 单次请求超时、外部触发（可见性变化、开关切换）的防抖窗口。 */
const REQUEST_TIMEOUT_MS = 4000
const DEBOUNCE_MS = 300

/** 写进根元素的主题变量：JS 覆盖，样式表给回退值。 */
const THEME_VARS = [
  '--ps-accent',
  '--ps-on-accent',
  '--ps-surface',
  '--ps-on-surface',
  '--ps-surface-container',
  '--ps-on-surface-variant',
  '--ps-outline',
  '--ps-secondary-container',
]

/** 全局样式。窄屏规则全部挂在 `html[data-landrop-webui='mobile']` 下，可用开关即时停用。 */
const CSS = `
:root {
  /* 布局变量：窄屏规则与设置行共用，改一处即可整体收紧。 */
  --ps-gutter: 16px;
  --ps-touch-target: 44px;
  --ps-switch-width: 36px;
  --ps-switch-height: 20px;

  /* 主题变量：JS 会用 PocketServe 的调色板覆盖它们。
     回退值一律引用 DSH 自己的 --dsw-alias-* token，所以浅色/深色以及
     prefers-color-scheme 的解析都交给 DSH，插件不必维护两套色值。 */
  --ps-accent: var(--dsw-alias-brand-primary, #4d6bfe);
  --ps-on-accent: var(--dsw-alias-label-primary-foreground, #ffffff);
  --ps-surface: var(--dsw-alias-bg-base, #ffffff);
  --ps-on-surface: var(--dsw-alias-label-primary, #111111);
}

/* ── 设置 → 通用里的那一行：沿用宿主设置行的排版（14/22 标题、12/18 说明、
       .5px 分隔线），颜色只取 --dsw-alias-* token。 ───────────────────────── */
.ps-webui-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  padding: 16px 0;
  border-bottom: 0.5px solid var(--dsw-alias-border-l2);
}
.ps-webui-rowText {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.ps-webui-rowTitle {
  color: var(--dsw-alias-label-primary);
  font-size: 14px;
  line-height: 22px;
}
.ps-webui-rowDesc {
  color: var(--dsw-alias-label-tertiary);
  font-size: 12px;
  line-height: 18px;
}
.ps-webui-rowMeta {
  color: var(--dsw-alias-label-caption);
  font-size: 12px;
  line-height: 18px;
}
.ps-webui-controls {
  display: flex;
  flex: none;
  flex-direction: column;
  gap: 10px;
}
.ps-webui-control {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}
.ps-webui-controlLabel {
  color: var(--dsw-alias-label-secondary);
  font-size: 13px;
  line-height: 18px;
  white-space: nowrap;
}

/* 开关：与 ui-primitives 的 Switch 同构（role="switch" + aria-checked 决定外观），
   不引入宿主包，只借用 token。 */
.ps-webui-switch {
  box-sizing: border-box;
  position: relative;
  flex: none;
  width: var(--ps-switch-width);
  height: var(--ps-switch-height);
  padding: 2px;
  border: 0;
  border-radius: 999px;
  background: var(--dsw-alias-border-l3);
  cursor: pointer;
}
/* 视觉尺寸不变，用伪元素把可点区域撑到 44px 左右。 */
.ps-webui-switch::after {
  content: '';
  position: absolute;
  inset: -12px;
  border-radius: 999px;
}
.ps-webui-switch[aria-checked='true'] {
  background: var(--ps-accent);
}
.ps-webui-switch:focus-visible {
  outline: var(--dsw-focus-ring-width, 2px) solid
    var(--dsw-focus-ring-color, var(--dsw-alias-state-business-primary));
  outline-offset: 2px;
}
.ps-webui-switchThumb {
  display: block;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--dsw-alias-switch-thumb);
  transition: transform 120ms ease;
}
.ps-webui-switch[aria-checked='true'] .ps-webui-switchThumb {
  transform: translateX(calc(var(--ps-switch-width) - var(--ps-switch-height)));
  background: var(--ps-on-accent);
}
@media (prefers-reduced-motion: reduce) {
  .ps-webui-switchThumb {
    transition: none;
  }
}

/* ── 窄屏（≤720px）：手机与竖屏小窗 ───────────────────────────────────── */
@media (max-width: 720px) {
  /* 1) 侧栏收起、主列占满。
       三列轨道来自 ui-layout AppFrame 的**内联** grid-template-columns，
       样式表只有 !important 能覆盖；这里复刻 ui-layout 自己的抽屉几何
       （0 | 主列 | 0），所以抽屉模式下是幂等的，仅修正“窄但非抽屉”的情况。 */
  html[data-landrop-webui='mobile'] div:has(> [data-shell-overlay]) {
    grid-template-columns: 0 minmax(0, 1fr) 0 !important;
  }

  /* 2) 聊天列占满。ui-conversation 默认把内容列钳在 clamp(680px, …, 920px)，
       360px 屏幕上会横向溢出；这里改成占满并收紧两侧留白。 */
  html[data-landrop-webui='mobile'] [data-conversation-content] {
    --dsh-chat-content-width: 100%;
    --dsh-composer-card-max-width: 100%;
    --dsh-composer-side-clearance: 8px;
    /* 手机上的可读字号：正文 15px、代码 12px（会临时盖掉设置里的字号，见 docs/web-ui.md）。 */
    --dsh-content-font-size: 15px;
    --dsh-code-font-size: 12px;
  }

  /* 3) 输入区贴底：宿主只在对话进行中（data-phase=active）才 sticky，
       窄屏一律贴底；hero 阶段内容不满屏时 sticky 不会移动任何东西。 */
  html[data-landrop-webui='mobile'] [data-composer-seat] {
    position: sticky;
    bottom: 0;
    z-index: 9;
    margin-top: auto;
    background: var(--dsw-alias-bg-base);
    padding-bottom: env(safe-area-inset-bottom, 0px);
  }

  /* 4) 触控目标 ≥44px：只覆盖可点的按钮区，不碰文本与流式内容。 */
  html[data-landrop-webui='mobile'] [data-composer-seat] button,
  html[data-landrop-webui='mobile'] [data-slot='sidebar'] button,
  html[data-landrop-webui='mobile'] [data-slot='settings.section'] button:not(.ps-webui-switch),
  html[data-landrop-webui='mobile'] [data-shell-overlay] button:not(.ps-webui-switch) {
    min-height: var(--ps-touch-target);
    min-width: var(--ps-touch-target);
  }

  /* 5) 代码块与表格横向滚动，不把整页撑宽（宿主「换行」开关仍然决定是否折行）。 */
  html[data-landrop-webui='mobile'] [data-conversation-content] pre,
  html[data-landrop-webui='mobile'] [data-conversation-content] table {
    max-width: 100%;
    overflow-x: auto;
    overscroll-behavior-x: contain;
    -webkit-overflow-scrolling: touch;
  }

  /* 6) 收起桌面留白：会话头（[data-slot] 是 display:contents 包装，
       所以直接选它的第一层子元素）与设置面板的左右内边距都换成窄屏值。 */
  html[data-landrop-webui='mobile'] [data-slot='conversation.header'] > * {
    min-height: 0;
    padding-inline: var(--ps-gutter);
  }
  html[data-landrop-webui='mobile'] [data-slot='settings.section'] > * {
    padding-inline: var(--ps-gutter);
  }
}

/* ── 更窄（≤400px，典型 360px 手机）：进一步收紧，设置行改为上下堆叠 ──── */
@media (max-width: 400px) {
  html[data-landrop-webui='mobile'] {
    --ps-gutter: 12px;
  }
  html[data-landrop-webui='mobile'] [data-conversation-content] {
    --dsh-composer-side-clearance: 6px;
  }
  html[data-landrop-webui='mobile'] .ps-webui-row {
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
  }
  html[data-landrop-webui='mobile'] .ps-webui-controls {
    flex-direction: row;
    flex-wrap: wrap;
    justify-content: flex-start;
  }
}
`

/** `t(key)` 的两套文案（zh 是基线，en 是回退）。 */
const DICTIONARY = {
  zh: {
    'title': '移动端适配与主题跟随',
    'description': '窄屏使用手机布局，并让 DSH 网页跟随 PocketServe 的强调色与明暗。',
    'mobile': '移动端布局',
    'themeFollow': '跟随 PocketServe 主题',
    'status.wait': '等待首次同步',
    'status.off': '主题同步已关闭',
    'status.ok': '已同步',
    'status.error': '未连接 PocketServe，沿用 DSH 原生主题',
  },
  en: {
    'title': 'Mobile layout and theme follow',
    'description': 'Uses a phone layout on narrow screens and follows PocketServe’s accent color and light/dark mode.',
    'mobile': 'Mobile layout',
    'themeFollow': 'Follow PocketServe theme',
    'status.wait': 'Waiting for the first sync',
    'status.off': 'Theme sync is off',
    'status.ok': 'Synced',
    'status.error': 'PocketServe unreachable, using the native DSH theme',
  },
}

/** 读取偏好；localStorage 不可用（隐私模式、非浏览器环境）时退回默认值。 */
function readPrefs() {
  const defaults = { mobile: true, themeFollow: true }
  try {
    const raw = globalThis.localStorage?.getItem(PREF_KEY)
    if (raw === null || raw === undefined) return defaults
    const parsed = JSON.parse(raw)
    return {
      mobile: parsed?.mobile !== false,
      themeFollow: parsed?.themeFollow !== false,
    }
  } catch {
    return defaults
  }
}

/**
 * 极简可订阅 store（够设置行用，不引依赖）。
 * @param {object} initial 初始快照；每次变更产生新的冻结对象，便于 useSyncExternalStore 比较。
 */
function createStore(initial) {
  let state = Object.freeze({ ...initial })
  const listeners = new Set()
  return {
    get: () => state,
    set(patch) {
      const next = Object.freeze({ ...state, ...patch })
      if (Object.keys(patch).every((key) => state[key] === next[key])) return
      state = next
      for (const listener of listeners) listener()
    },
    subscribe(listener) {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
  }
}

/**
 * 浏览器侧直连配置。环境变量 `POCKETSERVE_URL` / `POCKETSERVE_TOKEN` 只有 Host 能读，
 * 浏览器能拿到的是 Host 的同源代理；直连兜底时读页面全局或 localStorage。
 */
function readConfig() {
  const fallback = { url: 'http://127.0.0.1:8080', token: '' }
  const provided = globalThis.POCKETSERVE_THEME_CONFIG
  let stored
  try {
    stored = JSON.parse(globalThis.localStorage?.getItem(CONFIG_KEY) ?? 'null')
  } catch {
    stored = undefined
  }
  const url = typeof provided?.url === 'string' ? provided.url : typeof stored?.url === 'string' ? stored.url : fallback.url
  const token = typeof provided?.token === 'string' ? provided.token : typeof stored?.token === 'string' ? stored.token : fallback.token
  return { url: url.replace(/\/+$/, ''), token }
}

/** 只接受 `#rgb`/`#rrggbb` 这类 CSS 颜色，避免把接口脏数据写进样式。 */
function isColor(value) {
  return typeof value === 'string' && /^#(?:[0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})$/i.test(value.trim())
}

/**
 * 把 PocketServe 的调色板写成 `--ps-*` 变量，并通过 `ctx.theme.overrideTokens`
 * 覆盖 DSH 的强调色 token。只覆盖强调色：语义化的 surface/label token 保持 DSH
 * 原生值，避免猜错对比度（见 docs/web-ui.md「设计取舍」）。
 */
function createThemeApplier(ctx) {
  const root = document.documentElement
  const previous = new Map()
  let overrideDispose
  let appliedMode

  const remember = (name) => {
    if (!previous.has(name)) previous.set(name, root.style.getPropertyValue(name))
  }

  return {
    apply(payload) {
      const palette = typeof payload?.palette === 'object' && payload.palette !== null ? payload.palette : {}
      const accent = isColor(payload?.accent) ? payload.accent.trim() : isColor(palette.primary) ? palette.primary.trim() : undefined
      if (accent === undefined) return false
      const dark = payload?.dark === true

      const values = {
        '--ps-accent': accent,
        '--ps-on-accent': isColor(palette.onPrimary) ? palette.onPrimary : undefined,
        '--ps-surface': isColor(palette.surface) ? palette.surface : undefined,
        '--ps-on-surface': isColor(palette.onSurface) ? palette.onSurface : undefined,
        '--ps-surface-container': isColor(palette.surfaceContainer) ? palette.surfaceContainer : undefined,
        '--ps-on-surface-variant': isColor(palette.onSurfaceVariant) ? palette.onSurfaceVariant : undefined,
        '--ps-outline': isColor(palette.outline) ? palette.outline : undefined,
        '--ps-secondary-container': isColor(palette.secondaryContainer) ? palette.secondaryContainer : undefined,
      }
      for (const [name, value] of Object.entries(values)) {
        if (value === undefined) continue
        remember(name)
        root.style.setProperty(name, value)
      }
      root.setAttribute('data-pocketserve-mode', dark ? 'dark' : 'light')
      if (payload?.accentName) root.setAttribute('data-pocketserve-accent', String(payload.accentName))

      const theme = ctx.get('theme')
      // 同一 source 再次调用会整层替换，所以每次同步前先撤销上一层，避免叠代。
      overrideDispose?.()
      overrideDispose =
        typeof theme?.overrideTokens === 'function'
          ? theme.overrideTokens(PLUGIN_ID, {
              '--dsw-alias-brand-primary': { light: accent, dark: accent },
              '--dsw-alias-state-business-primary': { light: accent, dark: accent },
              '--dsw-alias-link': { light: accent, dark: accent },
            })
          : undefined

      // 明暗：只在 PocketServe 报告的模式变化时写一次偏好，避免与用户在设置里的选择互相拉扯。
      if (appliedMode !== dark) {
        appliedMode = dark
        try {
          theme?.setTheme?.(dark ? 'dark' : 'light')
        } catch {
          appliedMode = undefined
        }
      }
      return true
    },

    clear() {
      for (const [name, value] of previous) {
        if (value === '') root.style.removeProperty(name)
        else root.style.setProperty(name, value)
      }
      previous.clear()
      root.removeAttribute('data-pocketserve-mode')
      root.removeAttribute('data-pocketserve-accent')
      overrideDispose?.()
      overrideDispose = undefined
      appliedMode = undefined
    },
  }
}

/**
 * 主题同步引擎：轮询 + 防抖 + 失败降级 + 可见性刷新，全部由 `ctx.effect` 持有。
 * @param ctx Client 插件上下文（用 `ctx.get('theme')` 取可选的 ui-theme 服务）。
 * @param prefs 偏好 store。
 * @param status 同步状态 store（设置行显示用）。
 */
function createThemeSync(ctx, prefs, status) {
  const applier = createThemeApplier(ctx)
  const config = readConfig()
  const endpoints = [PROXY_PATH, `${config.url}/api/theme`]

  let disposed = false
  let timer
  let debounceTimer
  let inFlight = false
  let failures = 0
  let preferred = 0
  let lastGood

  function interval() {
    return failures >= MAX_FAST_FAILURES ? RETRY_MS : POLL_MS
  }

  function schedule() {
    if (disposed) return
    clearTimeout(timer)
    timer = setTimeout(() => {
      timer = undefined
      void run()
    }, interval())
  }

  async function fetchTheme(index) {
    const controller = new AbortController()
    const abort = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS)
    try {
      const headers = index === 1 && config.token !== '' ? { 'X-LanDrop-Token': config.token } : undefined
      const response = await fetch(endpoints[index], { headers, cache: 'no-store', signal: controller.signal })
      if (!response.ok) throw new Error(`HTTP ${response.status}`)
      const payload = await response.json()
      if (typeof payload !== 'object' || payload === null) throw new Error('响应不是对象')
      return payload
    } finally {
      clearTimeout(abort)
    }
  }

  /** 先试上次成功的端点，失败再试另一个；两个都失败才算一次失败。 */
  async function request() {
    try {
      const payload = await fetchTheme(preferred)
      return payload
    } catch {
      const other = preferred === 0 ? 1 : 0
      const payload = await fetchTheme(other)
      preferred = other
      return payload
    }
  }

  async function run() {
    if (disposed || inFlight) return
    // 开关关掉后不再排队（重新打开时由订阅者 trigger(0) 重新起循环）。
    if (!prefs.get().themeFollow) return
    inFlight = true
    try {
      const payload = await request()
      if (!applier.apply(payload)) throw new Error('响应缺少 accent/palette.primary')
      lastGood = payload
      failures = 0
      status.set({ phase: 'ok', accent: String(payload.accentName ?? '') })
    } catch (error) {
      failures += 1
      // 静默降级：只在控制台留一条调试信息，不弹窗、不阻塞页面。
      if (failures === 1) console.debug(`[${PLUGIN_ID}] 主题同步失败，保留 DSH 原生主题：${error?.message ?? error}`)
      status.set({ phase: 'error', accent: '' })
    } finally {
      inFlight = false
      schedule()
    }
  }

  /** 外部触发（可见性变化、开关切换）走防抖，避免连续事件打出一串请求。 */
  function trigger(delay = DEBOUNCE_MS) {
    if (disposed) return
    clearTimeout(debounceTimer)
    debounceTimer = setTimeout(() => {
      debounceTimer = undefined
      void run()
    }, delay)
  }

  const onVisibility = () => {
    if (document.visibilityState === 'visible') trigger()
  }
  document.addEventListener('visibilitychange', onVisibility)

  // 偏好变化：关掉就回滚到原生主题（保留 lastGood 供重新打开时立刻还原）。
  // 只看「跟随主题」这一项，切「移动端布局」不该重新提交 token 覆盖层。
  let lastFollow = prefs.get().themeFollow
  const unsubscribe = prefs.subscribe(() => {
    const follow = prefs.get().themeFollow
    if (follow === lastFollow) return
    lastFollow = follow
    if (!follow) {
      applier.clear()
      failures = 0
      status.set({ phase: 'off', accent: '' })
      return
    }
    if (lastGood !== undefined && applier.apply(lastGood)) {
      status.set({ phase: 'ok', accent: String(lastGood.accentName ?? '') })
    }
    trigger(0)
  })

  if (prefs.get().themeFollow) trigger(0)
  else status.set({ phase: 'off', accent: '' })

  return {
    dispose() {
      disposed = true
      clearTimeout(timer)
      clearTimeout(debounceTimer)
      document.removeEventListener('visibilitychange', onVisibility)
      unsubscribe()
      applier.clear()
    },
  }
}

window.__ModuleLoader__.load({
  id: PLUGIN_ID,
  factory(require) {
    const React = require('react')
    const h = React.createElement

    /** 一行设置里的开关按钮（role="switch"，沿用宿主无障碍习惯）。 */
    function SwitchControl({ label, checked, onChange }) {
      return h(
        'div',
        { className: 'ps-webui-control' },
        h('span', { className: 'ps-webui-controlLabel' }, label),
        h(
          'button',
          {
            type: 'button',
            role: 'switch',
            className: 'ps-webui-switch',
            'aria-checked': checked,
            'aria-label': label,
            title: label,
            onClick: () => onChange(!checked),
          },
          h('span', { className: 'ps-webui-switchThumb' }),
        ),
      )
    }

    function WebUiRow(props) {
      const prefs = props.prefs
      const status = props.sync
      const t = props.t
      const state = React.useSyncExternalStore(prefs.subscribe, prefs.get, prefs.get)
      const sync = React.useSyncExternalStore(status.subscribe, status.get, status.get)
      const meta =
        sync.phase === 'ok'
          ? `${t('status.ok')}${sync.accent === '' ? '' : ` · ${sync.accent}`}`
          : sync.phase === 'error'
            ? t('status.error')
            : sync.phase === 'off'
              ? t('status.off')
              : t('status.wait')

      return h(
        'div',
        { className: 'ps-webui-row' },
        h(
          'div',
          { className: 'ps-webui-rowText' },
          h('div', { className: 'ps-webui-rowTitle' }, t('title')),
          h('div', { className: 'ps-webui-rowDesc' }, t('description')),
          h('div', { className: 'ps-webui-rowMeta' }, meta),
        ),
        h(
          'div',
          { className: 'ps-webui-controls' },
          h(SwitchControl, {
            label: t('mobile'),
            checked: state.mobile,
            onChange: (value) => prefs.set({ mobile: value }),
          }),
          h(SwitchControl, {
            label: t('themeFollow'),
            checked: state.themeFollow,
            onChange: (value) => prefs.set({ themeFollow: value }),
          }),
        ),
      )
    }

    return {
      // `theme` 故意不写进 inject：compositions 没有 ui-theme 时也应保留移动端样式，
      // 所以用 `ctx.get('theme')` 取可选服务（guarded ctx 明确允许未声明服务的 ctx.get 读取）。
      inject: ['slots', 'locale'],
      apply(ctx) {
        if (typeof document === 'undefined') return

        const prefs = createStore(readPrefs())
        const status = createStore({ phase: 'idle', accent: '' })

        // 1) 全局样式：与 ui-theme 同样的持有效果写法（data-plugin + 卸载移除）。
        ctx.effect(() => {
          const tag = document.createElement('style')
          tag.dataset.plugin = PLUGIN_ID
          tag.dataset.pluginCss = STYLE_KEY
          tag.textContent = CSS
          document.head.appendChild(tag)
          return () => tag.remove()
        }, 'landrop: Web UI 样式表')

        // 2) 设置行文案。
        ctx.effect(() => ctx.locale.register(NS, DICTIONARY), 'landrop: 设置行文案')

        // 3) 偏好 → 根元素开关属性（窄屏规则的唯一闸门）。
        ctx.effect(() => {
          const root = document.documentElement
          const apply = () => root.setAttribute('data-landrop-webui', prefs.get().mobile ? 'mobile' : 'off')
          apply()
          const unsubscribe = prefs.subscribe(apply)
          return () => {
            unsubscribe()
            root.removeAttribute('data-landrop-webui')
          }
        }, 'landrop: 移动端样式开关')

        // 4) 主题同步：计时器、监听器、token 覆盖层都在这里注册与撤销。
        ctx.effect(() => {
          const engine = createThemeSync(ctx, prefs, status)
          return () => engine.dispose()
        }, 'landrop: 主题同步')

        // 5) 设置 → 通用 一行。槽位由 ui-settings-general 运行时声明，
        //    slots.inject 负责等它出现并在其折叠时撤销注册。
        ctx.slots.inject('settings.general.item', () =>
          ctx.slots.register(
            {
              name: 'settings.general.item',
              id: 'landrop-web-ui',
              order: 60,
              locale: NS,
              inject: () => ({ prefs, sync: status }),
            },
            WebUiRow,
          ),
        )
      },
    }
  },
})
