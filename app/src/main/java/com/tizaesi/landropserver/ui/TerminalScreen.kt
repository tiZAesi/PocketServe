package com.tizaesi.landropserver.ui

import android.graphics.Color
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.tizaesi.landropserver.DshManager
import com.tizaesi.landropserver.Prefs
import com.tizaesi.landropserver.TermuxBridge
import com.tizaesi.landropserver.R
import com.tizaesi.landropserver.server.Terminal
import java.io.File
import com.tizaesi.landropserver.term.Pty
import com.tizaesi.landropserver.term.PtyBridge
import com.tizaesi.landropserver.term.PtySession
import com.tizaesi.landropserver.term.TerminalBuffer
import java.util.concurrent.Executors

/**
 * 终端页：ANSI 配色、命令补全、历史、扩展键、字号调节。
 * 无 pty（Android 限制），交互式全屏程序不可用。
 */
class TerminalScreen(activity: AppCompatActivity) : Screen(activity) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pocketserve-term").apply { isDaemon = true }
    }
    private lateinit var logView: TextView
    private lateinit var cwdLabel: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: MaterialButton
    private lateinit var stopButton: MaterialButton
    private lateinit var scroll: ScrollView
    private var fontSize: Float = 12.5f
    private var session: PtySession? = null
    private var buffer: TerminalBuffer? = null
    private var ptyMode = false
    private var renderQueued = false
    private val ptyCharsWide = 0

    // SGR 颜色（暗色终端友好的近似值）
    private val ansiColors = intArrayOf(
        0xFF000000.toInt(), 0xFFCD3131.toInt(), 0xFF0DBC79.toInt(), 0xFFE5E510.toInt(),
        0xFF2472C8.toInt(), 0xFFBC3FBC.toInt(), 0xFF11A8CD.toInt(), 0xFFE5E5E5.toInt()
    )
    private val ansiBright = intArrayOf(
        0xFF666666.toInt(), 0xFFF14C4C.toInt(), 0xFF23D18B.toInt(), 0xFFF5F543.toInt(),
        0xFF3B8EEA.toInt(), 0xFFD670D6.toInt(), 0xFF29B8DB.toInt(), 0xFFFFFFFF.toInt()
    )

    override fun create(): View {
        val context = activity
        Terminal.init(File(Prefs.rootPath))
        Terminal.loadHistory()
        fontSize = Prefs.terminalFontSize

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 6))
        }

        // 顶部：目录 + 操作
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cwdLabel = Ui.mono(context, Terminal.cwd, 11f).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(cwdLabel)
        header.addView(toolButton("-") { changeFont(-1f) })
        header.addView(toolButton("+") { changeFont(1f) })
        header.addView(toolButton("历史") { showHistory() })
        header.addView(toolButton(activity.getString(R.string.action_clear)) { logView.text = "" })
        header.addView(toolButton(activity.getString(R.string.terminal_termux)) { sendToTermux() })
        root.addView(header)

        // 输出区
        val terminalCard = MaterialCardView(context).apply {
            radius = Ui.dp(context, 16).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(Color.parseColor("#101012"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = Ui.dp(context, 8) }
        }
        scroll = ScrollView(context).apply {
            isFillViewport = true
            setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10))
        }
        logView = TextView(context).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = fontSize
            setTextIsSelectable(true)
            setTextColor(Color.parseColor("#E6E6E6"))
            setLineSpacing(Ui.dp(context, 2).toFloat(), 1f)
        }
        scroll.addView(logView)
        terminalCard.addView(scroll)
        root.addView(terminalCard)

        // 扩展键
        val keysRow = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 6) }
        }
        val keys = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Esc" to "\u001b", "Tab" to "  ", "↑" to "", "↓" to "", "←" to "", "→" to "",
            "Ctrl" to "", "|" to " | ", "&&" to " && ", "/" to "/", "~" to "~", "-" to "-").forEach { (label, insert) ->
            keys.addView(keyChip(label) {
                if (ptyMode) {
                    when (label) {
                        "↑" -> session?.write("\u001b[A")
                        "↓" -> session?.write("\u001b[B")
                        "←" -> session?.write("\u001b[D")
                        "→" -> session?.write("\u001b[C")
                        "Tab" -> session?.write("\t")
                        "Esc" -> session?.write("\u001b")
                        "Ctrl" -> session?.interrupt()
                        else -> session?.write(insert)
                    }
                    return@keyChip
                }
                when (label) {
                    "↑" -> recallHistory(-1)
                    "↓" -> recallHistory(1)
                    "补全" -> complete()
                    "Ctrl" -> insertText("\u0003")
                    else -> insertText(insert)
                }
            })
        }
        keys.addView(keyChip(activity.getString(R.string.terminal_complete)) { complete() })
        keys.addView(keyChip("DSH") { dshMenu() })
        keysRow.addView(keys)
        root.addView(keysRow)

        // 输入区
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 6) }
        }
        val prompt = Ui.mono(context, "$", 13f).apply {
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
            setPadding(0, 0, Ui.dp(context, 6), 0)
        }
        inputRow.addView(prompt)
        input = EditText(context).apply {
            hint = context.getString(R.string.terminal_hint)
            textSize = 13.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    runCommand(text.toString()); true
                } else {
                    false
                }
            }
        }
        inputRow.addView(input)
        sendButton = Ui.button(context, activity.getString(R.string.action_run), R.drawable.ic_play_arrow).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener { runCommand(input.text?.toString().orEmpty()) }
        }
        inputRow.addView(sendButton)
        stopButton = Ui.outlinedButton(context, activity.getString(R.string.action_stop_task)).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener {
                if (ptyMode) {
                    session?.interrupt()
                } else {
                    Terminal.cancel()
                    appendAnsi("\u001b[33m^C\u001b[0m\n")
                }
            }
        }
        inputRow.addView(stopButton)
        root.addView(inputRow)

        root.addView(Ui.body(context, context.getString(R.string.terminal_notice)).apply {
            textSize = 10.5f
            setPadding(0, Ui.dp(context, 4), 0, 0)
        })

        if (Pty.available) {
            startPty()
        } else {
            appendAnsi("\u001b[90mPocketServe · " + Terminal.shellPath() + "\u001b[0m\n")
            appendAnsi("\u001b[90m" + Terminal.cwd + "\u001b[0m\n\n")
        }
        return root
    }

    /** 启动应用内 PTY：真交互式 shell，vim/top 等可运行。 */
    private fun startPty() {
        val context = activity
        val shell = "/system/bin/sh"
        val cols = 80
        val rows = 24
        val env = arrayOf(
            "HOME=" + Terminal.cwd,
            "PWD=" + Terminal.cwd,
            "PATH=" + Terminal.searchPath(),
            "TERM=xterm-256color",
            "LANG=C.UTF-8",
            "TMPDIR=" + context.cacheDir.absolutePath
        )
        val buf = TerminalBuffer(rows, cols)
        buffer = buf
        val pty = PtySession(shell, Terminal.cwd, env, rows, cols)
        val started = pty.start({ bytes, count ->
            buf.feed(bytes, count)
            activity.runOnUiThread { scheduleRender() }
        }, {
            activity.runOnUiThread {
                ptyMode = false
                appendAnsi("\n\u001b[90m[终端会话已结束，点「重连」重开]\u001b[0m\n")
            }
        })
        if (!started) {
            appendAnsi("\u001b[90mPTY 不可用，已退回逐条命令模式\u001b[0m\n")
            return
        }
        ptyMode = true
        session = pty
        PtyBridge.attach(pty)
        logView.text = ""
        logView.post { fitPty() }
    }

    /** 根据视图尺寸推算行列数并同步给 pty。 */
    private fun fitPty() {
        val buf = buffer ?: return
        val pty = session ?: return
        val charWidth = logView.paint.measureText("M").coerceAtLeast(1f)
        val lineHeight = logView.lineHeight.coerceAtLeast(1)
        val usableW = scroll.width - Ui.dp(activity, 24)
        val usableH = scroll.height - Ui.dp(activity, 20)
        val cols = (usableW / charWidth).toInt().coerceIn(20, 200)
        val rows = (usableH / lineHeight).toInt().coerceIn(8, 100)
        buf.resize(rows, cols)
        pty.resize(rows, cols)
        scheduleRender()
    }

    private fun scheduleRender() {
        if (renderQueued) return
        renderQueued = true
        logView.postDelayed({
            renderQueued = false
            val buf = buffer
            if (buf != null) {
                logView.text = buf.render()
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }, 60)
    }

    private fun toolButton(text: String, onClick: () -> Unit): MaterialButton =
        Ui.outlinedButton(activity, text).apply {
            textSize = 11.5f
            minHeight = Ui.dp(activity, 32)
            setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 10), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(activity, 6) }
            setOnClickListener { onClick() }
        }

    private fun keyChip(text: String, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = 11.5f
            typeface = android.graphics.Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(Ui.dp(activity, 9), Ui.dp(activity, 5), Ui.dp(activity, 9), Ui.dp(activity, 5))
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(activity, 8).toFloat()
                setColor(
                    MaterialColors.getColor(
                        context,
                        com.google.android.material.R.attr.colorSurfaceContainerHigh,
                        0xFFE9E9E9.toInt()
                    )
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = Ui.dp(activity, 6) }
            isClickable = true
            setOnClickListener { onClick() }
        }

    /**
     * 交给 Termux：输入框有命令就发过去执行（真 pty），没有就打开 Termux。
     * 未安装时给出去安装的引导。
     */
    private fun sendToTermux() {
        val context = activity
        if (!TermuxBridge.isInstalled(context)) {
            Dialogs.confirm(
                context,
                context.getString(R.string.termux_missing),
                context.getString(R.string.termux_hint),
                context.getString(R.string.termux_install)
            ) { TermuxBridge.openInstallPage(context) }
            return
        }
        val cmd = input.text?.toString()?.trim().orEmpty()
        if (cmd.isEmpty()) {
            if (!TermuxBridge.open(context)) {
                Snackbar.make(activity.window.decorView, R.string.termux_failed, Snackbar.LENGTH_LONG).show()
            }
            return
        }
        val sent = TermuxBridge.run(context, cmd, Terminal.cwd, background = false)
        if (sent) {
            input.setText("")
            Snackbar.make(activity.window.decorView, R.string.termux_sent, Snackbar.LENGTH_SHORT).show()
        } else {
            Snackbar.make(activity.window.decorView, R.string.termux_failed, Snackbar.LENGTH_LONG).show()
        }
    }

    /** 终端里的 DSH 入口：安装、启动、看状态，全部用真实命令。 */
    private fun dshMenu() {
        val context = activity
        val options = listOf(
            context.getString(R.string.dsh_install),
            context.getString(R.string.dsh_start),
            "查看安装指令",
            "检查 DSH 状态"
        )
        Dialogs.choose(context, "DeepSeek Harness", options) { index ->
            when (index) {
                0 -> {
                    if (!DshManager.hasTermux(context) && !DshManager.hasLocalNode()) {
                        Snackbar.make(activity.window.decorView, R.string.dsh_need_termux, Snackbar.LENGTH_LONG)
                            .setAction(R.string.termux_install) { TermuxBridge.openInstallPage(context) }
                            .show()
                    } else {
                        val channel = DshManager.install(context)
                        appendAnsi("\u001b[90m# " + DshManager.installCommand() + "\u001b[0m\n")
                        Snackbar.make(
                            activity.window.decorView,
                            if (channel == null) R.string.dsh_need_termux else R.string.termux_sent,
                            Snackbar.LENGTH_LONG
                        ).show()
                    }
                }
                1 -> {
                    if (!DshManager.hasTermux(context) && !DshManager.hasLocalNode()) {
                        Snackbar.make(activity.window.decorView, R.string.dsh_need_termux, Snackbar.LENGTH_LONG).show()
                    } else {
                        DshManager.start(context)
                        appendAnsi("\u001b[90m# " + DshManager.startCommand() + "\u001b[0m\n")
                        Snackbar.make(activity.window.decorView, R.string.dsh_start, Snackbar.LENGTH_LONG).show()
                    }
                }
                2 -> {
                    input.setText(DshManager.startCommand())
                    input.setSelection(input.text.length)
                    Snackbar.make(activity.window.decorView, DshManager.webUrl(), Snackbar.LENGTH_LONG).show()
                }
                else -> {
                    executor.execute {
                        val ready = DshManager.probe()
                        activity.runOnUiThread {
                            Snackbar.make(
                                activity.window.decorView,
                                if (ready) R.string.dsh_running else R.string.dsh_offline,
                                Snackbar.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun changeFont(delta: Float) {
        fontSize = (fontSize + delta).coerceIn(9f, 20f)
        Prefs.terminalFontSize = fontSize
        logView.textSize = fontSize
    }

    private fun insertText(text: String) {
        val start = input.selectionStart.coerceAtLeast(0)
        input.text.insert(start, text)
    }

    private var historyCursor = -1

    private fun recallHistory(direction: Int) {
        val list = Terminal.history()
        if (list.isEmpty()) return
        historyCursor = (historyCursor + direction).coerceIn(-1, list.size - 1)
        val value = if (historyCursor < 0) "" else list[list.size - 1 - historyCursor]
        input.setText(value)
        input.setSelection(value.length)
    }

    private fun complete() {
        val text = input.text?.toString().orEmpty()
        executor.execute {
            val candidates = Terminal.complete(text)
            activity.runOnUiThread {
                when {
                    candidates.isEmpty() -> Snackbar.make(
                        activity.window.decorView, "无匹配项", Snackbar.LENGTH_SHORT
                    ).show()
                    candidates.size == 1 -> {
                        input.setText(candidates.first())
                        input.setSelection(candidates.first().length)
                    }
                    else -> Dialogs.choose(activity, "补全", candidates) { index ->
                        input.setText(candidates[index])
                        input.setSelection(candidates[index].length)
                    }
                }
            }
        }
    }

    private fun showHistory() {
        val list = Terminal.history().reversed()
        if (list.isEmpty()) {
            Snackbar.make(activity.window.decorView, R.string.terminal_history, Snackbar.LENGTH_SHORT).show()
            return
        }
        Dialogs.choose(activity, activity.getString(R.string.terminal_history), list) { index ->
            input.setText(list[index])
            input.setSelection(list[index].length)
        }
    }

    private fun runCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        if (ptyMode) {
            // PTY 模式：原样发送（保留引号与空格），回车执行
            session?.write(raw + "\r")
            input.setText("")
            cwdLabel.text = Terminal.cwd
            return
        }
        input.setText("")
        appendAnsi("\u001b[36m❯\u001b[0m " + cmd + "\n")
        sendButton.isEnabled = false
        stopButton.visibility = View.VISIBLE
        executor.execute {
            val result = Terminal.exec(cmd, null, 120_000) { _, text ->
                activity.runOnUiThread { appendAnsi(text) }
            }
            activity.runOnUiThread {
                if (result.timedOut) appendAnsi("\u001b[33m[超时终止]\u001b[0m\n")
                else if (result.code != 0 && result.stderr.isBlank()) {
                    appendAnsi("\u001b[31m[退出码 ${result.code}]\u001b[0m\n")
                }
                appendAnsi("\n")
                cwdLabel.text = Terminal.cwd
                sendButton.isEnabled = true
                stopButton.visibility = View.GONE
            }
        }
    }

    private fun appendAnsi(text: String) {
        if (text.isEmpty()) return
        val current = SpannableStringBuilder(logView.text ?: "")
        var color: Int? = null
        var bold = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\u001b' && i + 1 < text.length && text[i + 1] == '[') {
                val end = text.indexOf('m', i + 2)
                if (end > 0) {
                    val codes = text.substring(i + 2, end).split(';').mapNotNull { it.toIntOrNull() }
                    codes.forEach { code ->
                        when {
                            code == 0 -> { color = null; bold = false }
                            code == 1 -> bold = true
                            code == 22 -> bold = false
                            code in 30..37 -> color = ansiColors[code - 30]
                            code in 90..97 -> color = ansiBright[code - 90]
                            code == 39 -> color = null
                        }
                    }
                    i = end + 1
                    continue
                }
            }
            val start = current.length
            current.append(ch)
            val paintColor = color
            if (paintColor != null) {
                current.setSpan(
                    ForegroundColorSpan(paintColor), start, current.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (bold) {
                current.setSpan(
                    StyleSpan(android.graphics.Typeface.BOLD), start, current.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            i++
        }
        // 控制长度
        val trimmed = if (current.length > 120_000) {
            SpannableStringBuilder(current.subSequence(current.length - 80_000, current.length))
        } else current
        logView.text = trimmed
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun refresh() {
        if (::cwdLabel.isInitialized) cwdLabel.text = Terminal.cwd
    }

    override fun onDestroy() {
        PtyBridge.attach(null)
        session?.close()
        session = null
        executor.shutdownNow()
    }
}
