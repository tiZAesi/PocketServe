package com.tizaesi.landropserver

/**
 * 应用内控制点：让 AI 工具 / MCP 能改主题、切页面、弹提示。
 * 回调只在界面存活时可用，后台调用会退化为「只改配置」。
 */
object AppControl {

    var onReload: (() -> Unit)? = null
    var onOpenTab: ((String) -> Unit)? = null
    var onToast: ((String) -> Unit)? = null
    var onAskUser: ((AskRequest) -> Unit)? = null
    var onConfirmTool: ((ConfirmRequest) -> Unit)? = null

    @Volatile
    var currentTab: String = "server"

    class AskRequest(
        val question: String,
        val options: List<Pair<String, String>>,
        val allowCustom: Boolean,
        val onAnswer: (String?) -> Unit
    )

    class ConfirmRequest(
        val tool: String,
        val summary: String,
        val onDecision: (allow: Boolean, always: Boolean) -> Unit
    )

    fun reload() {
        onReload?.invoke()
    }

    fun openTab(tab: String): Boolean {
        val callback = onOpenTab ?: return false
        callback(tab)
        return true
    }

    fun toast(message: String) {
        onToast?.invoke(message)
    }
}
