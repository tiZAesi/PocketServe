package com.tizaesi.landropserver

import android.content.Context

/** 可选的主题色。`auto` 表示跟随系统取色，`mono`（黑白）是默认值。 */
object Accents {

    class Item(
        val id: String,
        val labelRes: Int,
        val colorRes: Int,
        val overlayRes: Int,
        val hex: String
    )

    val items: List<Item> = listOf(
        Item("mono", R.string.accent_mono, R.color.accent_mono, R.style.ThemeOverlay_LanDrop_Mono, "#111111"),
        Item("auto", R.string.accent_auto, R.color.accent_teal, 0, "#00696D"),
        Item("teal", R.string.accent_teal, R.color.accent_teal, R.style.ThemeOverlay_LanDrop_Teal, "#00696D"),
        Item("blue", R.string.accent_blue, R.color.accent_blue, R.style.ThemeOverlay_LanDrop_Blue, "#0B57D0"),
        Item("violet", R.string.accent_violet, R.color.accent_violet, R.style.ThemeOverlay_LanDrop_Violet, "#6750A4"),
        Item("green", R.string.accent_green, R.color.accent_green, R.style.ThemeOverlay_LanDrop_Green, "#2F6B2F"),
        Item("amber", R.string.accent_amber, R.color.accent_amber, R.style.ThemeOverlay_LanDrop_Amber, "#8B5000"),
        Item("rose", R.string.accent_rose, R.color.accent_rose, R.style.ThemeOverlay_LanDrop_Rose, "#984061")
    )

    fun find(id: String): Item = items.firstOrNull { it.id == id } ?: items.first()

    fun current(): Item = find(Prefs.accent)

    fun label(context: Context, item: Item = current()): String = context.getString(item.labelRes)

    /** 0 表示不覆盖（跟随系统）。 */
    fun overlayFor(id: String): Int = find(id).overlayRes

    fun hex(id: String): String = find(id).hex

    fun isAuto(): Boolean = Prefs.accent == "auto"
}
