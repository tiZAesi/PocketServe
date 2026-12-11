# Web UI 适配：手机布局 + 主题跟随 PocketServe

这个插件包的浏览器半边（`client.js`）做两件事，都是纯 ESM、零依赖、随 `client.js` 一起由
DSH 的客户端模块系统加载：

| 能力 | 作用 | 关闭方式 |
| --- | --- | --- |
| 移动端布局 | 窄屏（≤720px）收起侧栏、聊天列占满、输入区贴底、按钮触控目标 ≥44px、代码块横向滚动、收紧桌面留白 | 设置 → 通用 → 「移动端适配与主题跟随」里的**移动端布局**开关 |
| 主题跟随 | 每 15 秒（以及标签页重新可见时）读一次 `GET /api/theme`，把强调色与明暗应用到 DSH 网页 | 同一行的**跟随 PocketServe 主题**开关 |

两个开关都默认开启，保存在浏览器 `localStorage`（键 `dsh-pocketserve:webui`），所以同一台
DSH 的不同浏览器可以各自决定。插件被停用（设置 → 插件 → 停用本 bundle）时，样式表、
设置行、计时器全部随 `ctx.effect` 一起撤销，页面回到原生外观。

## 用了哪些 Client 扩展点

| 用途 | 扩展点 | 依据 |
| --- | --- | --- |
| 注入全局样式 | `apply` 内 `ctx.effect` 创建 `<style data-plugin data-plugin-css>` 挂到 `document.head`，清理函数移除 | `references/ui-plugin.md`「Keep factories free of side effects」；与 `@deepseek-ai/dsh-client-ui-theme` 的 `installThemeStyles` 同一写法 |
| 设置项 | `ctx.slots.inject('settings.general.item', () => ctx.slots.register({ name, id, order, locale, inject }, Row))` | `@deepseek-ai/dsh-client-ui-settings` README「Filling the settings slots」；`settings.general.item` 的槽位文档见 runner 中该条目（"a row draws its own internals, including its label … through your own inject face"） |
| 强调色 | `ctx.get('theme').overrideTokens(source, { '--dsw-alias-brand-primary': { light, dark }, … })` | `@deepseek-ai/dsh-client-ui-theme` README「Registering a theme」；`ThemeRuntime.overrideTokens` 注释（`{ light, dark }` 成对、同一 source 整层替换） |
| 明暗跟随 | `theme.setTheme('dark' \| 'light')`，**只在 PocketServe 报告的模式变化时写一次** | 同上 README「`setTheme` is the only write entry」 |
| 文案 | `ctx.locale.register(ns, { zh, en })` + 注册时的 `locale: ns`，组件收到 `t` | `@deepseek-ai/dsh-client-locale` README「Plugin authors add typed namespace dictionaries」 |

`client.js` 里刻意**没有**把这些服务写进 `inject`（除 `slots`、`locale`）：`theme` 用
`ctx.get('theme')` 取可选服务，这样没有 ui-theme 的 composition 仍然保留移动端布局
（guarded ctx 明确允许用 `ctx.get` 读未声明的服务）。

## 端口与令牌怎么配

`POCKETSERVE_URL` / `POCKETSERVE_TOKEN` 是**环境变量**，只有 Host 进程读得到，浏览器读不到。
所以主题请求走两层：

1. **同源代理（默认，推荐）**：`index.js` 在 DSH 的 HTTP 服务上注册只读路由
   `GET /dsh-pocketserve/theme`（`ctx.inject(['webServer'], …)` + `ctx.webServer.register`），
   服务端代取 `POCKETSERVE_URL` 的 `/api/theme`，附 `X-LanDrop-Token: POCKETSERVE_TOKEN`。
   浏览器请求同源地址，不涉及跨源，环境变量也真正生效。
2. **直连兜底**：代理不存在（桌面端 Electron 没有 `webServer`，或旧版本）或代理 502 时，
   客户端会直接请求 `http://127.0.0.1:8080/api/theme`。此时需要 PocketServe 允许跨源，
   而当前 App 的 HTTP 服务**没有发 `Access-Control-Allow-Origin`**，浏览器会拦下响应，
   插件按失败静默降级（见「已知限制」）。

```bash
# 启动 DSH 前（宿主机 / 容器里）
export POCKETSERVE_URL='http://127.0.0.1:8080'   # 手机在局域网时改成 http://192.168.1.7:8080
export POCKETSERVE_TOKEN='<App 设置 → API 令牌>'  # 可选；/api/theme 是公开只读接口
```

旧变量名 `LANDROP_URL` / `LANDROP_TOKEN` 仍作为回退被读取。

浏览器侧直连兜底还可以用两种方式覆盖地址/令牌（优先级从高到低）：

1. 页面全局 `window.POCKETSERVE_THEME_CONFIG = { url, token }`（由外壳/桌面端注入）；
2. `localStorage['dsh-pocketserve:webui:config'] = '{"url":"http://192.168.1.7:8080","token":"…"}'`。

令牌只放进请求头，插件不写日志、不写回显。

## 接口与降级行为

```http
GET {POCKETSERVE_URL}/api/theme
X-LanDrop-Token: <可选>
```

请求策略：

- 首次同步立即发起，之后每 **15 秒**一次；`document.visibilitychange` 变为可见时**防抖 300ms**
  后立即刷新一次（隐藏时不额外请求）；
- 单次请求 4 秒超时；
- **连续失败 3 次**后降级为 **5 分钟**一次，成功一次即恢复 15 秒；
- 只有 `accent`（或 `palette.primary`）是合法 CSS 颜色时才应用，否则按失败处理；
- 失败不弹窗、不打断页面：控制台仅留一条 `console.debug`（同一轮连续失败只打一条），
  DSH 原生主题保持不动，设置行状态显示「未连接 PocketServe，沿用 DSH 原生主题」；
- 成功后曾在页面上生效的主题会一直保留到下一次成功或插件卸载，避免单次抖动造成闪烁。

## 颜色映射

`--ps-*` CSS 变量（`client.js` 写入 `document.documentElement` 的行内样式）：

| 变量 | 来源字段 |
| --- | --- |
| `--ps-accent` | `accent`（回退 `palette.primary`） |
| `--ps-on-accent` | `palette.onPrimary` |
| `--ps-surface` / `--ps-on-surface` | `palette.surface` / `palette.onSurface` |
| `--ps-surface-container` | `palette.surfaceContainer` |
| `--ps-on-surface-variant` | `palette.onSurfaceVariant` |
| `--ps-outline` | `palette.outline` |
| `--ps-secondary-container` | `palette.secondaryContainer` |

另外两个属性便于其它样式判断：`<html data-pocketserve-mode="dark|light">`、
`<html data-pocketserve-accent="mono|…">`。

DSH 别名 token 只覆盖强调色三项：`--dsw-alias-brand-primary`、
`--dsw-alias-state-business-primary`、`--dsw-alias-link`，都给 `{ light: accent, dark: accent }`。

### 设计取舍（为什么不全量覆盖）

- **语义 token 保持原生**：`surface`/`label`/`border` 这一层是 DSH 设计系统按对比度调过的，
  用 PocketServe 的 8 个 Material 值硬套很容易出现「浅灰字配浅灰底」。所以只搬强调色，
  其余颜色仍由 DSH 的 token 解析（`--ps-*` 的回退值就引用了它们，浅色/深色与
  `prefers-color-scheme` 自动正确）。
- **明暗只在变化时跟随**：`theme.setTheme()` 会把偏好写进 Host 的 `ui-theme` 设置（跨浏览器），
  如果每 15 秒调用一次，用户在设置里手动切的主题会被下一轮查询改回去。因此只在
  PocketServe 报告的 `dark` 值**发生变化时**写一次；用户随后在设置里改主题不会被抢回。
- **不注册第三方主题 id**：`ctx.theme.register()` 要求一套完整的别名 token 覆盖，
  PocketServe 只给 8 个颜色，做不到完整；`overrideTokens` 正是为这种局部覆盖设计的。

## 样式与断点

所有样式在 `client.js` 顶部的 `CSS` 常量里，窄屏规则由
`<html data-landrop-webui="mobile">` 这个属性闸门控制（开关切换即时生效，不需要重挂样式表）。

- **≥1280px（桌面）**：除了 `:root` 的 `--ps-*` 变量与设置行的样式，没有任何布局规则；
  桌面体验与原生完全一致（只有强调色可能变）。
- **721–1279px（小窗笔记本/平板横屏）**：同上，不动布局。DSH 自己会在 <1024px 自动收起侧栏。
- **≤720px（手机/竖屏小窗）**：
  1. 帧的三列轨道压成 `0 | 主列 | 0`（复刻 ui-layout 抽屉几何；内联 `grid-template-columns`
     只能用 `!important` 覆盖，全表仅此一处）；
  2. `--dsh-chat-content-width` / `--dsh-composer-card-max-width` 改为 100%，解决
     `clamp(680px, …)` 在 360px 屏幕上横向溢出的问题；`--dsh-composer-side-clearance` 收到 8px；
     正文/代码字号抬到 15px / 12px；
  3. `[data-composer-seat]` 常驻 `position: sticky; bottom: 0`，并加
     `padding-bottom: env(safe-area-inset-bottom)`；
  4. 输入区、侧栏、设置区、悬浮层的按钮 `min-height/min-width: 44px`（自己的开关除外，
     它用伪元素把点击区撑到 44px，视觉尺寸保持 36×20）；
  5. `pre` / `table` 在会话列内 `overflow-x: auto`，代码块横向滚动而不是撑宽页面；
  6. 会话头与设置页的左右内边距换成 `--ps-gutter`（16px）。
- **≤400px（典型 360px 手机）**：`--ps-gutter` 收到 12px，输入区两侧留白 6px，
  设置行改为上下堆叠、两个开关并排，避免文案被挤成竖排。

只用了 `!important` 一次（覆盖内联 grid）；其余覆盖靠属性选择器的特异性。

## 已知限制

1. **真实页面渲染未验证**：本次交付只做了 JS/JSON/YAML 静态校验，加上对已安装 DSH 包
   （ui-theme / ui-settings / ui-layout / ui-conversation / ui-primitives）源码与 README 的核对，
   没有在浏览器里实际打开页面看效果。
2. **宿主类名与 DOM 会变**：样式只依赖稳定契约（`data-slot`、`data-conversation-content`、
   `data-composer-seat`、`data-shell-overlay`、`--dsh-*` 变量），但 DSH 升级后若这些属性改名，
   部分规则会静默失效（不会报错）。`div:has(> [data-shell-overlay])` 用来定位帧元素，
   候选元素变化时该规则会变成空操作。
3. **字号被临时覆盖**：≤720px 时正文 15px、代码 12px 会盖掉设置 → 通用里的字号选择；
   这是「手机可读性优先」的取舍，桌面上不受影响。
4. **跨源直连不可用**：PocketServe 目前不发 CORS 头，所以只有「同源代理」这条路径能在浏览器里
   真正取到数据；代理缺失时主题跟随会一直停留在「未连接」状态（静默）。
5. **明暗跟随是「边沿触发」**：手机改主题后最多要等一个轮询周期（≤15s）才同步；
   用户在 DSH 设置里手动改主题不会被插件强行改回，直到手机侧模式再次变化。
6. **`setTheme` 写的是 Host 偏好**：同一 DSH 的所有浏览器共享 `ui-theme`，所以一台浏览器
   跟随到的明暗会影响其它浏览器。若要完全避免，请关掉「跟随 PocketServe 主题」开关。
7. **设置行文案只提供 zh/en**；其它语言走 DSH 的 en 回退。
