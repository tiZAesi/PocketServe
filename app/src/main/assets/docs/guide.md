# LanDrop Server 使用文档

这是应用内置的说明书，离线可用，内容随版本走。

## 一分钟上手

1. 打开 App，进入「服务」页。
2. 如果没有授予「所有文件访问」，点「去授权」并按系统提示打开开关。不授权也能用，但只共享应用私有目录。
3. 点「启动服务器」，等待约 1.5 秒的启动动画结束。
4. 手机与电脑连同一个 Wi-Fi，在电脑浏览器打开页面上的地址，或用相机扫码。
5. 底栏可在「服务 / 终端 / 开发 / AI / 设置」之间切换。

## 服务与访问

- 地址形如 `http://192.168.1.7:8080`，端口可在「设置 → 监听端口」修改（1024–65535）。
- 二维码在服务页，扫码即打开文件站。
- 停止服务器会中断正在进行的上传下载。
- 服务运行在 Android 前台服务里，通知栏会常驻一条状态，避免被系统回收。

## 文件站

浏览器打开后是一个双形态文件管理器：手机上是移动端布局，电脑上是资源管理器布局。

- 浏览、上传（支持拖拽与多选）、下载、重命名、复制、剪切、粘贴、删除
- 在线预览：图片、视频、音频、文本、代码、PDF
- 搜索：当前目录内按文件名过滤
- 压缩包：ZIP 在线打包下载、查看包内条目
- 断点续传：支持 HTTP Range
- 「只读模式」开启后，网页端只能浏览和下载

## 内置终端

底栏「终端」，或网页端 `/terminal`。

- 逐条命令执行，输出实时回到界面，可随时中断
- 保留当前目录与环境变量：`cd` 之后的下一条命令会在新目录里跑
- 支持管道、重定向、`&&`，例如 `ls -l | grep apk`
- 内置命令：`cd`、`export`、`clear`、`env`
- Android 没有 pty，所以 `vim`、`top` 交互界面、`ssh` 登录这类需要 TTY 的程序用不了
- 命令以本应用的用户身份运行，不是 root

## 真 PTY：交给 Termux

内置终端没有 pty，`vim`、`top`、`ssh` 这类全屏交互程序跑不起来。需要它们时，用终端的 **Termux** 按钮把命令送过去：

1. 安装 Termux（F-Droid 或 GitHub 版本）。
2. 在 Termux 里执行一次：
   ```
   echo "allow-external-apps=true" >> ~/.termux/termux.properties
   ```
3. 重启 Termux，然后在 PocketServe 的终端里输入命令，点 **Termux**。

输入框为空时点它，会直接打开 Termux；未安装时会给出安装入口。

## 开发环境

### 运行环境

自动探测手机上的解释器：`sh`、内置 JavaScript、`node`、`python`、`git`、`busybox`。

- 内置 JS（Rhino）随 App 打包，**不装任何东西就能跑**
- Node / Python 需要自己装（推荐 Termux：`pkg install nodejs python`），然后在「登记路径」里填解释器绝对路径
- 找不到时可以点「重新探测」刷新

### 代码速测

选择语言、写代码、点运行，回显 stdout / stderr / 退出码 / 耗时。适合验证一段逻辑或接口处理函数。

### 接口调试

方法 + URL + 请求头 + 请求体，直接在此手机上发出请求，查看状态码、耗时、响应头与格式化后的响应体。历史记录保留最近 50 条。

## 站点

「开发 → 站点」可以把一份前端产物直接挂在手机上跑，路径是 `/s/<站点名>/`。

### 新建

四种模板：

- `landing`：单页介绍，带样式
- `docs`：文档站，左侧目录 + 正文
- `playground`：HTML/CSS/JS 三件套，带一个调接口的示例按钮
- `blank`：空页面

### 上传源码临时部署

1. 把前端项目打成 zip（`index.html` 在根目录，或在唯一的一层文件夹里）。
2. 点「上传源码包」，选择 zip。
3. App 解压到 `.landrop/sites/<名字>/`，立刻可以通过 `/s/<名字>/` 访问。
4. 勾选「临时站点」时，2 小时后自动清理，适合给别人看一眼的演示。

Web 端的等价流程：先 `PUT /api/upload?path=/.landrop/tmp&name=site.zip` 上传，再 `POST /api/site/deploy {"zip":"/.landrop/tmp/site.zip","ephemeral":true}`。

### 编辑

站点内的文件可以在网页端「开发 → 站点 → 编辑」里直接改，也可以走文件站进入 `.landrop/sites/` 编辑。

## AI 助手

底栏「AI」，或网页端 `/ai`。

- 默认服务商 DeepSeek，模型 `deepseek-chat`。首次使用需在「配置模型」里填 API Key。
- 也可以换成任意 OpenAI 兼容服务：OpenAI、Moonshot、智谱、SiliconFlow、本机 Ollama、局域网 DSH 网关。
- 助手可以调用工具：列目录、读文件、写文件、搜文件、执行命令、运行代码、发 HTTP 请求、建/启停项目、建站点。
- 每次工具调用都会在对话里显示成一张小卡片（工具名 + 参数 + 结果摘要）。
- 「设置 → AI 模型」与「AI → 配置模型」是同一份配置。
- 提示词：内置「通用助手 / 代码调试 / 文件整理 / 接口测试 / 服务器巡检」，也可以保存自己的提示词。

## 把 Agent 换成 DSH

内置 Agent 之外，可以直接用 DeepSeek Harness 当大脑。

**安装（一次性）**

1. 安装 Termux（F-Droid 版本）。
2. 在 Termux 里执行一次 `echo "allow-external-apps=true" >> ~/.termux/termux.properties`，然后重启 Termux。
3. 回到 PocketServe：终端页点 **DSH** 键 →「安装 DSH」。它会发送：
   ```
   pkg update -y && pkg install -y nodejs-lts && npm install -g @deepseek-ai/dsh
   ```
4. 安装完成后点「启动 DSH」，执行 `dsh web --port 34397 --no-open`。

**切换**

「设置 → AI → Agent 模式」选 **DeepSeek Harness**，AI 页就会直接内嵌 DSH 的网页版（默认 `http://127.0.0.1:34397/`），并注入移动端样式与当前主题色。想换回内置 Agent，选「内置 Agent」或在 DSH 页顶部点「用内置 Agent」。

> 应用自身的终端没有 pty，所以安装必须走 Termux；如果共享目录的 `.landrop/bin` 里放了 node，也可以直接在应用内终端安装。

## 接入 DSH（MCP）

App 本身就是一个 MCP 服务器。

1. 「设置 → API 令牌」复制令牌。
2. 「设置 → MCP 地址」复制 `http://<手机IP>:8080/mcp`。
3. 在 DSHA / DSH Go / 任何 MCP 客户端里添加：

```
类型：streamable-http
地址：http://192.168.1.7:8080/mcp
请求头：X-LanDrop-Token: <令牌>
```

工具名形如 `mcp__landrop__fs_list`、`mcp__landrop__term_exec`、`mcp__landrop__site_deploy`。

仓库里另有 DSH 插件包 `plugin/dsh-landrop/`，会自动注册 MCP 连接、注入系统提示、注册 `landrop` skill，并附带 arm64 的 Android 构建脚本。

## 外观

「设置 → 外观」可以切换：

- 深色模式：跟随系统 / 浅色 / 深色
- 主题色：跟随系统取色，或固定为青绿、靛蓝、紫罗兰、松绿、琥珀、玫瑰

网页端的强调色会跟着 App 的设置一起变。

## 安全建议

- **没设密码时，同一 Wi-Fi 下任何人都能读写文件、执行命令、消耗你的 AI 额度。** 长期使用请设置访问密码。
- 明文 HTTP，只适合可信局域网，不要做公网端口映射。
- API 令牌等同密码，泄露后在设置里重置。
- 只读模式会同时禁止网页端写入和 AI 写文件。

## 常见问题

**电脑打不开页面？**
确认同一 Wi-Fi；检查路由器是否开了 AP 隔离（客户端隔离）；确认 App 没有被系统限制后台联网。

**终端里提示找不到 node / python？**
它们是外部程序。装 Termux 后执行 `pkg install nodejs python`，再到「运行环境」里登记路径。

**启动服务失败？**
多半是端口被占用，换一个端口；也可能是没有存储权限导致目录不可用。

**站点上传后打开 404？**
zip 里需要有 `index.html`（根目录或唯一的一层文件夹内）。

**AI 报 401 / 余额不足？**
检查「配置模型」里的 Key 与服务商；DeepSeek 的 Key 在 platform.deepseek.com 申请。
