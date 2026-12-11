package com.tizaesi.landropserver.ui

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.tizaesi.landropserver.Prefs
import com.tizaesi.landropserver.R
import com.tizaesi.landropserver.server.AgentTools
import com.tizaesi.landropserver.server.AiClient
import com.tizaesi.landropserver.server.AiConfig
import com.tizaesi.landropserver.server.AiPresets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * AI 页：内置 Agent 或 DeepSeek Harness 网关。
 * 支持工具调用确认、向用户提问（选项卡片）、流式输出与轻量动画。
 */
class AiScreen(activity: AppCompatActivity) : Screen(activity) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pocketserve-ai").apply { isDaemon = true }
    }
    private lateinit var messageContainer: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var sendButton: MaterialButton
    private lateinit var stopButton: MaterialButton
    private lateinit var modeLabel: TextView
    private val history = ArrayList<Pair<String, String>>()
    private var streaming = false
    private var thinkingView: View? = null
    private var pendingAskLatch: CountDownLatch? = null
    private lateinit var progressBar: com.google.android.material.progressindicator.LinearProgressIndicator
    private lateinit var stepLabel: TextView
    private lateinit var usageLabel: TextView
    private var currentRaw = StringBuilder()
    private var currentReasoning = StringBuilder()
    private var reasoningView: TextView? = null
    private var lastRenderAt = 0L

    override fun create(): View {
        val context = activity
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 8))
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modeLabel = Ui.mono(context, "", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 2
        }
        header.addView(modeLabel)
        header.addView(Ui.outlinedButton(context, context.getString(R.string.ai_configure)).apply {
            textSize = 12f
            minHeight = Ui.dp(context, 34)
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            setOnClickListener { showConfigDialog() }
        })
        header.addView(Ui.outlinedButton(context, context.getString(R.string.ai_clear_chat)).apply {
            textSize = 12f
            minHeight = Ui.dp(context, 34)
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener {
                history.clear()
                messageContainer.removeAllViews()
                refresh()
                // 模式从内置切到 DSH（或反向）时，让 MainActivity 重建 AI 页
                (activity as? com.tizaesi.landropserver.MainActivity)?.reloadAiTab()
            }
        })
        root.addView(header)

        // 任务进度 + 用量
        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(context, 4), 0, 0)
        }
        stepLabel = Ui.body(context, "").apply {
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        usageLabel = Ui.mono(context, "", 10.5f).apply {
            setOnClickListener { showUsage() }
        }
        progressBar = com.google.android.material.progressindicator.LinearProgressIndicator(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            trackThickness = Ui.dp(context, 3)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 4) }
        }
        statusRow.addView(stepLabel)
        statusRow.addView(usageLabel)
        root.addView(statusRow)
        root.addView(progressBar)

        scroll = ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = Ui.dp(context, 6) }
        }
        messageContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 8))
        }
        scroll.addView(messageContainer)
        root.addView(scroll)

        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 6) }
        }
        input = EditText(context).apply {
            hint = context.getString(R.string.ai_hint)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 1
            maxLines = 4
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputRow.addView(input)
        sendButton = Ui.button(context, context.getString(R.string.action_send), R.drawable.ic_send).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener { sendMessage() }
        }
        inputRow.addView(sendButton)
        stopButton = Ui.outlinedButton(context, context.getString(R.string.action_stop_task)).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener {
                AiClient.cancel()
                releaseAsk(null)
                appendSystem(activity.getString(R.string.ai_stopped))
            }
        }
        inputRow.addView(stopButton)
        root.addView(inputRow)
        return root
    }

    override fun refresh() {
        refreshUsageLabel()
        val config = AiConfig.load()
        modeLabel.text = buildString {
            append(
                if (config.isDsh) activity.getString(R.string.ai_mode_dsh)
                else activity.getString(R.string.ai_mode_builtin)
            )
            append(" · ")
            append(if (config.isDsh) config.dshUrl else config.provider + "/" + config.model)
            if (!config.configured) append(" · ").append(activity.getString(R.string.ai_need_key))
        }
        if (messageContainer.childCount == 0) {
            if (config.configured) addIntro() else addEmptyState()
        }
    }

    // ------------------------------------------------------------- 消息与动画

    private fun addEmptyState() {
        val context = activity
        val card = Ui.card(context)
        val body = Ui.cardBody(card)
        body.addView(Ui.title(context, context.getString(R.string.ai_need_key)).apply { textSize = 15f })
        body.addView(Ui.body(context, context.getString(R.string.ai_need_key_desc)).apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        body.addView(Ui.tonalButton(context, context.getString(R.string.ai_configure)).apply {
            setOnClickListener { showConfigDialog() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 10) }
        })
        addAnimated(card)
    }

    private fun addIntro() {
        val context = activity
        val card = Ui.card(context)
        val body = Ui.cardBody(card)
        body.addView(Ui.title(context, "可以直接让它动手").apply { textSize = 15f })
        body.addView(Ui.body(context, "· 整理 Download 目录\n· 写一个返回 JSON 的接口并启动\n· 把截图按日期归档").apply {
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })
        addAnimated(card)
    }

    private fun bubble(text: String, fromUser: Boolean): TextView {
        val context = activity
        val card = MaterialCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = Ui.dp(context, 8)
                if (fromUser) marginStart = Ui.dp(context, 48) else marginEnd = Ui.dp(context, 24)
            }
            radius = Ui.dp(context, 18).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(
                MaterialColors.getColor(
                    this,
                    if (fromUser) com.google.android.material.R.attr.colorPrimaryContainer
                    else com.google.android.material.R.attr.colorSurfaceContainerHigh
                )
            )
        }
        val textView = Ui.mono(context, text, 13.5f).apply {
            typeface = android.graphics.Typeface.DEFAULT
            setTextColor(
                MaterialColors.getColor(
                    this,
                    if (fromUser) com.google.android.material.R.attr.colorOnPrimaryContainer
                    else com.google.android.material.R.attr.colorOnSurface
                )
            )
            setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 10))
            setLineSpacing(Ui.dp(context, 3).toFloat(), 1f)
        }
        card.addView(textView)
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (fromUser) Gravity.END else Gravity.START
        }
        wrapper.addView(card)
        addAnimated(wrapper)
        return textView
    }

    private fun addToolCard(title: String, detail: String, ok: Boolean = true): View {
        val context = activity
        val card = Ui.card(context, 14).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 6) }
        }
        val body = Ui.cardBody(card)
        body.setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8))
        body.addView(
            Ui.mono(context, (if (ok) "⚙ " else "✕ ") + title, 11.5f).apply {
                setTextColor(
                    MaterialColors.getColor(
                        this,
                        if (ok) com.google.android.material.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorError
                    )
                )
            }
        )
        if (detail.isNotBlank()) {
            val expand = Ui.body(context, detail.take(200)).apply {
                textSize = 11f
                setPadding(0, Ui.dp(context, 4), 0, 0)
            }
            body.addView(expand)
        }
        addAnimated(card)
        return card
    }

    private fun appendSystem(text: String): TextView {
        val view = Ui.body(activity, text).apply {
            textSize = 11.5f
            setPadding(Ui.dp(activity, 6), Ui.dp(activity, 6), 0, 0)
        }
        addAnimated(view)
        return view
    }

    /** 统一的入场动画：淡入 + 轻微上移。 */
    private fun addAnimated(view: View) {
        messageContainer.addView(view)
        view.alpha = 0f
        view.translationY = Ui.dp(activity, 8).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220)
            .setInterpolator(DecelerateInterpolator())
            .start()
        scrollToBottom()
    }

    private fun scrollToBottom() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun clearThinking() {
        val view = thinkingView ?: return
        messageContainer.removeView(view)
        thinkingView = null
    }

    // ---------------------------------------------------------------- 对话

    private fun sendMessage() {
        if (streaming) return
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        val config = AiConfig.load()
        if (!config.configured) {
            Snackbar.make(activity.window.decorView, R.string.ai_need_key, Snackbar.LENGTH_LONG).show()
            showConfigDialog()
            return
        }
        input.setText("")
        bubble(text, fromUser = true)
        history.add("user" to text)
        val assistant = bubble("", fromUser = false)
        currentRaw = StringBuilder()
        currentReasoning = StringBuilder()
        reasoningView = null
        stepLabel.text = ""
        progressBar.visibility = View.VISIBLE
        streaming = true
        sendButton.isEnabled = false
        stopButton.visibility = View.VISIBLE
        thinkingView = appendSystem(activity.getString(R.string.ai_thinking))

        val messages = history.toList().map { mapOf("role" to it.first, "content" to it.second) }
        val clearHandlers = installToolHandlers()
        executor.execute {
            try {
                AiClient.chat(messages, null, true) { event ->
                    activity.runOnUiThread { handleEvent(event, assistant) }
                }
            } finally {
                clearHandlers()
                activity.runOnUiThread {
                    streaming = false
                    progressBar.visibility = View.GONE
                    stepLabel.text = ""
                    sendButton.isEnabled = true
                    stopButton.visibility = View.GONE
                    val reply = assistant.text?.toString().orEmpty()
                    if (reply.isNotBlank()) history.add("assistant" to reply)
                }
            }
        }
    }

    private fun handleEvent(event: Map<String, Any?>, bubbleView: TextView) {
        clearThinking()
        when (event["type"]) {
            "delta" -> {
                val text = event["content"]?.toString().orEmpty()
                if (text.isNotEmpty()) {
                    currentRaw.append(text)
                    renderAssistant(bubbleView)
                }
            }
            "reasoning" -> {
                val text = event["content"]?.toString().orEmpty()
                if (text.isNotEmpty() && Prefs.showReasoning) {
                    currentReasoning.append(text)
                    renderReasoning()
                }
            }
            "step" -> {
                val index = (event["index"] as? Number)?.toInt() ?: 0
                val name = event["name"]?.toString().orEmpty()
                stepLabel.text = "第 $index 步 · $name"
            }
            "tool_start" -> addToolCard(
                event["name"]?.toString().orEmpty(),
                event["args"]?.toString().orEmpty().take(160)
            )
            "tool_end" -> addToolCard(
                event["name"]?.toString().orEmpty() + " " + activity.getString(
                    if (event["ok"] != false) R.string.action_save else R.string.ai_tool_failed
                ),
                event["result"]?.toString().orEmpty().take(180),
                event["ok"] != false
            )
            "usage" -> {
                val prompt = (event["promptTokens"] as? Number)?.toInt() ?: 0
                val completion = (event["completionTokens"] as? Number)?.toInt() ?: 0
                usageLabel.text = "本次 ${fmtTokens((prompt + completion).toLong())} · 累计 ${fmtTokens(Prefs.usagePrompt() + Prefs.usageCompletion())}"
                appendSystem("tokens: $prompt / $completion")
            }
            "error" -> appendSystem("⚠ " + event["message"].toString())
            "done" -> Unit
        }
        scrollToBottom()
    }

    /** 流式渲染 Markdown：节流 120ms，避免每帧重排。 */
    private fun renderAssistant(view: TextView) {
        val now = System.currentTimeMillis()
        if (now - lastRenderAt < 120 && currentRaw.length > 0) {
            view.postDelayed({ renderAssistant(view) }, 120)
            return
        }
        lastRenderAt = now
        Markdown.apply(
            view,
            currentRaw.toString(),
            MaterialColors.getColor(view, com.google.android.material.R.attr.colorPrimary),
            MaterialColors.getColor(view, com.google.android.material.R.attr.colorSurfaceContainerHighest),
            MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant)
        )
        scrollToBottom()
    }

    private fun renderReasoning() {
        if (currentReasoning.isEmpty()) return
        val context = activity
        if (reasoningView == null) {
            val card = Ui.card(context, 12).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(context, 6) }
            }
            val body = Ui.cardBody(card)
            body.setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 12), Ui.dp(context, 8))
            body.addView(Ui.body(context, "思考过程").apply { textSize = 10.5f })
            reasoningView = Ui.mono(context, "", 11f).apply {
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(0, Ui.dp(context, 4), 0, 0)
            }
            body.addView(reasoningView)
            addAnimated(card)
        }
        reasoningView?.text = currentReasoning.toString()
        scrollToBottom()
    }

    private fun fmtTokens(value: Long): String =
        if (value >= 1000) String.format("%.1fk", value / 1000.0) else value.toString()

    private fun showUsage() {
        val context = activity
        val text = buildString {
            append("本次会话：").append(fmtTokens((currentRaw.length).toLong())).append(" 字符\n")
            append("累计输入：").append(Prefs.usagePrompt()).append(" tokens\n")
            append("累计输出：").append(Prefs.usageCompletion()).append(" tokens\n")
            append("请求次数：").append(Prefs.usageCalls())
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("用量")
            .setMessage(text)
            .setPositiveButton(activity.getString(R.string.action_close), null)
            .setNeutralButton("清零") { _, _ -> Prefs.resetUsage(); refreshUsageLabel() }
            .show()
    }

    private fun refreshUsageLabel() {
        if (::usageLabel.isInitialized) {
            usageLabel.text = "累计 " + fmtTokens(Prefs.usagePrompt() + Prefs.usageCompletion())
        }
    }

    // ------------------------------------------------------ 工具确认 / 提问

    private fun installToolHandlers(): () -> Unit {
        AgentTools.confirmHandler = { tool, args ->
            val latch = CountDownLatch(1)
            var allow = false
            var always = false
            activity.runOnUiThread {
                val context = activity
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Ui.dp(context, 22), Ui.dp(context, 10), Ui.dp(context, 22), 0)
                }
                box.addView(Ui.title(context, tool).apply { textSize = 14f })
                box.addView(Ui.body(context, context.getString(R.string.ai_confirm_desc)).apply {
                    textSize = 12f
                    setPadding(0, Ui.dp(context, 4), 0, 0)
                })
                box.addView(
                    Ui.mono(context, args.entries.joinToString("\n") { "${it.key}: ${it.value}" }.take(400), 11f).apply {
                        setPadding(0, Ui.dp(context, 8), 0, 0)
                    }
                )
                val alwaysSwitch = MaterialSwitch(context).apply {
                    text = context.getString(R.string.ai_confirm_always)
                    textSize = 12f
                    isChecked = false
                }
                box.addView(alwaysSwitch, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(context, 6) })

                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(context.getString(R.string.ai_confirm_title))
                    .setView(box)
                    .setPositiveButton(context.getString(R.string.ai_confirm_allow)) { _, _ ->
                        allow = true
                        always = alwaysSwitch.isChecked
                        latch.countDown()
                    }
                    .setNegativeButton(context.getString(R.string.ai_confirm_deny)) { _, _ ->
                        allow = false
                        latch.countDown()
                    }
                    .setOnCancelListener { latch.countDown() }
                    .create()
                dialog.show()
            }
            if (latch.await(180, TimeUnit.SECONDS)) Pair(allow, always) else Pair(false, false)
        }

        AgentTools.askHandler = { question, options, allowCustom ->
            val latch = CountDownLatch(1)
            var answer: String? = null
            pendingAskLatch = latch
            activity.runOnUiThread {
                val card = buildAskCard(question, options, allowCustom) { result ->
                    answer = result
                    pendingAskLatch = null
                    latch.countDown()
                }
                addAnimated(card)
            }
            if (latch.await(300, TimeUnit.SECONDS)) answer else null
        }

        return {
            AgentTools.confirmHandler = null
            AgentTools.askHandler = null
            pendingAskLatch = null
        }
    }

    private fun releaseAsk(answer: String?) {
        pendingAskLatch?.countDown()
        pendingAskLatch = null
    }

    /** 提问卡片：问题 + 选项按钮 + 可选自定义输入。 */
    private fun buildAskCard(
        question: String,
        options: List<String>,
        allowCustom: Boolean,
        onAnswer: (String?) -> Unit
    ): View {
        val context = activity
        val card = Ui.card(context)
        val body = Ui.cardBody(card)
        body.addView(Ui.title(context, activity.getString(R.string.ai_ask_title)).apply { textSize = 12f })
        body.addView(Ui.title(context, question).apply {
            textSize = 14.5f
            setPadding(0, Ui.dp(context, 6), 0, 0)
        })

        val optionRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(context, 8), 0, 0)
        }
        var custom: EditText? = null
        var closed = false

        fun finish(value: String?) {
            if (closed) return
            closed = true
            optionRow.isEnabled = false
            optionRow.alpha = 0.6f
            custom?.isEnabled = false
            card.animate().alpha(0.85f).setDuration(180).start()
            onAnswer(value)
        }

        options.forEachIndexed { index, text ->
            val button = Ui.tonalButton(context, (('A'.code + index).toChar().toString()) + ". " + text).apply {
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(context, 6) }
                setOnClickListener { finish(text) }
            }
            optionRow.addView(button)
        }

        if (allowCustom) {
            custom = EditText(context).apply {
                hint = activity.getString(R.string.ai_ask_custom)
                textSize = 13f
                minLines = 1
                maxLines = 3
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(context, 8) }
            }
            optionRow.addView(custom)
            optionRow.addView(Ui.outlinedButton(context, activity.getString(R.string.ai_ask_submit)).apply {
                textSize = 12f
                minHeight = Ui.dp(context, 36)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(context, 6) }
                setOnClickListener {
                    val value = custom?.text?.toString()?.trim().orEmpty()
                    if (value.isNotEmpty()) finish(value)
                }
            })
        }
        body.addView(optionRow)
        return card
    }

    // ---------------------------------------------------------------- 配置

    private fun showConfigDialog() {
        val context = activity
        val config = AiConfig.load()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
        }

        val modeSwitch = MaterialSwitch(context).apply {
            text = context.getString(R.string.ai_dsh_switch)
            isChecked = config.isDsh
        }
        layout.addView(modeSwitch)

        val providerSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, AiPresets.providers.map { it.label })
            val index = AiPresets.providers.indexOfFirst { it.id == config.provider }
            setSelection(if (index >= 0) index else 0)
        }
        layout.addView(Ui.body(context, context.getString(R.string.ai_provider)).apply { textSize = 11f })
        layout.addView(providerSpinner)

        val baseUrlInput = EditText(context).apply {
            hint = context.getString(R.string.ai_base_url)
            setText(config.baseUrl)
            textSize = 12.5f
            setSingleLine(true)
        }
        layout.addView(baseUrlInput)
        val modelInput = EditText(context).apply {
            hint = context.getString(R.string.ai_model)
            setText(config.model)
            textSize = 12.5f
            setSingleLine(true)
        }
        layout.addView(modelInput)
        val keyInput = EditText(context).apply {
            hint = context.getString(R.string.ai_api_key) + "（留空不修改）"
            textSize = 12.5f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(keyInput)

        val dshUrlInput = EditText(context).apply {
            hint = context.getString(R.string.ai_dsh_url)
            setText(config.dshUrl)
            textSize = 12.5f
            setSingleLine(true)
        }
        layout.addView(dshUrlInput)
        val dshTokenInput = EditText(context).apply {
            hint = context.getString(R.string.ai_dsh_token) + "（留空不修改）"
            textSize = 12.5f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(dshTokenInput)

        val systemInput = EditText(context).apply {
            hint = context.getString(R.string.ai_system_prompt)
            setText(config.systemPrompt)
            textSize = 12f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
        }
        layout.addView(systemInput)

        val toolsSwitch = MaterialSwitch(context).apply {
            text = context.getString(R.string.ai_tools)
            isChecked = config.toolsEnabled
        }
        layout.addView(toolsSwitch)
        val confirmSwitch = MaterialSwitch(context).apply {
            text = context.getString(R.string.ai_confirm_toggle)
            isChecked = config.confirmTools
        }
        layout.addView(confirmSwitch)

        providerSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val preset = AiPresets.providers[position]
                if (preset.baseUrl.isNotBlank()) baseUrlInput.setText(preset.baseUrl)
                if (preset.model.isNotBlank()) modelInput.setText(preset.model)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.ai_configure))
            .setView(Ui.scrollable(context, layout))
            .setPositiveButton(context.getString(R.string.action_save)) { _, _ ->
                AiConfig.save(
                    mapOf(
                        "provider" to AiPresets.providers[providerSpinner.selectedItemPosition].id,
                        "baseUrl" to baseUrlInput.text.toString().trim(),
                        "model" to modelInput.text.toString().trim(),
                        "apiKey" to keyInput.text.toString().trim(),
                        "dshUrl" to dshUrlInput.text.toString().trim(),
                        "dshToken" to dshTokenInput.text.toString().trim(),
                        "agentMode" to if (modeSwitch.isChecked) "dsh" else "builtin",
                        "toolsEnabled" to toolsSwitch.isChecked,
                        "confirmTools" to confirmSwitch.isChecked,
                        "systemPrompt" to systemInput.text.toString()
                    )
                )
                messageContainer.removeAllViews()
                refresh()
                // 模式从内置切到 DSH（或反向）时，让 MainActivity 重建 AI 页
                (activity as? com.tizaesi.landropserver.MainActivity)?.reloadAiTab()
                Snackbar.make(activity.window.decorView, R.string.action_save, Snackbar.LENGTH_SHORT).show()
            }
            .setNegativeButton(context.getString(R.string.action_cancel), null)
            .show()
    }

    override fun onDestroy() {
        releaseAsk(null)
        AgentTools.confirmHandler = null
        AgentTools.askHandler = null
        AiClient.cancel()
        executor.shutdownNow()
    }
}
