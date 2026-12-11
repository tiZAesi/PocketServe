package com.tizaesi.landropserver.term

import android.graphics.Color
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

/**
 * 一个够用的 VT100/xterm 屏幕缓冲区：光标、换行、SGR 颜色、清屏、滚屏。
 * 目标是把 `bash`/`top`/`nano` 这类程序显示得能用，不追求完整 xterm 兼容。
 */
class TerminalBuffer(var rows: Int = 24, var cols: Int = 80) {

    private var chars = Array(rows) { CharArray(cols) { ' ' } }
    private var colors = Array(rows) { IntArray(cols) { -1 } }
    private var bold = Array(rows) { BooleanArray(cols) }

    private var cursorRow = 0
    private var cursorCol = 0
    private var currentColor = -1
    private var currentBold = false
    private var reverse = false

    private var savedRow = 0
    private var savedCol = 0

    // 解析状态
    private val params = StringBuilder()
    private var state = STATE_NORMAL
    private val pendingBytes = ByteArrayOutputStreamCompat()

    companion object {
        private const val STATE_NORMAL = 0
        private const val STATE_ESC = 1
        private const val STATE_CSI = 2
        private const val STATE_OSC = 3
        private const val STATE_CHARSET = 4

        /** xterm 16 色 */
        private val PALETTE = intArrayOf(
            0xFF1E1E1E.toInt(), 0xFFCD3131.toInt(), 0xFF0DBC79.toInt(), 0xFFE5E510.toInt(),
            0xFF2472C8.toInt(), 0xFFBC3FBC.toInt(), 0xFF11A8CD.toInt(), 0xFFE5E5E5.toInt(),
            0xFF666666.toInt(), 0xFFF14C4C.toInt(), 0xFF23D18B.toInt(), 0xFFF5F543.toInt(),
            0xFF3B8EEA.toInt(), 0xFFD670D6.toInt(), 0xFF29B8DB.toInt(), 0xFFFFFFFF.toInt()
        )
    }

    fun resize(newRows: Int, newCols: Int) {
        if (newRows == rows && newCols == cols) return
        val newChars = Array(newRows) { CharArray(newCols) { ' ' } }
        val newColors = Array(newRows) { IntArray(newCols) { -1 } }
        val newBold = Array(newRows) { BooleanArray(newCols) }
        for (r in 0 until minOf(rows, newRows)) {
            for (c in 0 until minOf(cols, newCols)) {
                newChars[r][c] = chars[r][c]
                newColors[r][c] = colors[r][c]
                newBold[r][c] = bold[r][c]
            }
        }
        chars = newChars
        colors = newColors
        bold = newBold
        rows = newRows
        cols = newCols
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
    }

    fun clear() {
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                chars[r][c] = ' '
                colors[r][c] = -1
                bold[r][c] = false
            }
        }
        cursorRow = 0
        cursorCol = 0
    }

    fun feed(bytes: ByteArray, length: Int) {
        var i = 0
        while (i < length) {
            val b = bytes[i].toInt() and 0xFF
            when (state) {
                STATE_NORMAL -> when {
                    b == 0x1B -> state = STATE_ESC
                    b == '\r'.code -> cursorCol = 0
                    b == '\n'.code -> {
                        cursorRow++
                        if (cursorRow >= rows) scrollUp()
                    }
                    b == 0x08 -> if (cursorCol > 0) cursorCol--
                    b == '\t'.code -> cursorCol = minOf(cols - 1, ((cursorCol / 8) + 1) * 8)
                    b == 0x07 -> Unit
                    b < 0x20 -> Unit
                    else -> {
                        pendingBytes.write(b)
                        val text = pendingBytes.decode()
                        if (text != null) {
                            text.forEach { putChar(it) }
                        }
                    }
                }
                STATE_ESC -> when (b.toChar()) {
                    '[' -> { params.setLength(0); state = STATE_CSI }
                    ']' -> state = STATE_OSC
                    '(', ')', '#' -> state = STATE_CHARSET
                    'M' -> {
                        if (cursorRow > 0) cursorRow-- else scrollDown()
                        state = STATE_NORMAL
                    }
                    '7' -> { savedRow = cursorRow; savedCol = cursorCol; state = STATE_NORMAL }
                    '8' -> { cursorRow = savedRow; cursorCol = savedCol; state = STATE_NORMAL }
                    else -> state = STATE_NORMAL
                }
                STATE_CHARSET -> state = STATE_NORMAL
                STATE_OSC -> {
                    if (b == 0x07) state = STATE_NORMAL
                    if (b == 0x1B) state = STATE_NORMAL
                }
                STATE_CSI -> {
                    val ch = b.toChar()
                    if (ch in '0'..'9' || ch == ';' || ch == '?') {
                        params.append(ch)
                    } else if (ch in '@'..'~') {
                        handleCsi(ch)
                        state = STATE_NORMAL
                    } else {
                        state = STATE_NORMAL
                    }
                }
            }
            i++
        }
    }

    private fun putChar(ch: Char) {
        if (cursorRow !in 0 until rows) cursorRow = rows - 1
        if (cursorCol >= cols) {
            cursorCol = 0
            cursorRow++
            if (cursorRow >= rows) scrollUp()
        }
        chars[cursorRow][cursorCol] = ch
        colors[cursorRow][cursorCol] = if (reverse) invert(currentColor) else currentColor
        bold[cursorRow][cursorCol] = currentBold
        cursorCol++
    }

    private fun invert(color: Int): Int = if (color < 0) 0 else if (color == 0) 15 else color

    private fun scrollUp() {
        for (r in 0 until rows - 1) {
            chars[r] = chars[r + 1].copyOf()
            colors[r] = colors[r + 1].copyOf()
            bold[r] = bold[r + 1].copyOf()
        }
        chars[rows - 1] = CharArray(cols) { ' ' }
        colors[rows - 1] = IntArray(cols) { -1 }
        bold[rows - 1] = BooleanArray(cols)
        cursorRow = rows - 1
    }

    private fun scrollDown() {
        for (r in rows - 1 downTo 1) {
            chars[r] = chars[r - 1].copyOf()
            colors[r] = colors[r - 1].copyOf()
            bold[r] = bold[r - 1].copyOf()
        }
        chars[0] = CharArray(cols) { ' ' }
        colors[0] = IntArray(cols) { -1 }
        bold[0] = BooleanArray(cols)
        cursorRow = 0
    }

    private fun handleCsi(final: Char) {
        val raw = params.toString()
        val numbers = raw.replace("?", "").split(';').mapNotNull { it.toIntOrNull() }
        val n1 = numbers.getOrNull(0) ?: 0
        when (final) {
            'm' -> applySgr(numbers.ifEmpty { listOf(0) })
            'A' -> cursorRow = (cursorRow - maxOf(1, n1)).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + maxOf(1, n1)).coerceAtMost(rows - 1)
            'C' -> cursorCol = (cursorCol + maxOf(1, n1)).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - maxOf(1, n1)).coerceAtLeast(0)
            'G' -> cursorCol = (maxOf(1, n1) - 1).coerceIn(0, cols - 1)
            'H', 'f' -> {
                val row = (numbers.getOrNull(0) ?: 1) - 1
                val col = (numbers.getOrNull(1) ?: 1) - 1
                cursorRow = row.coerceIn(0, rows - 1)
                cursorCol = col.coerceIn(0, cols - 1)
            }
            'J' -> when (n1) {
                1 -> { eraseRange(0, 0, cursorRow, cursorCol) }
                2, 3 -> clear()
                else -> eraseRange(cursorRow, cursorCol, rows - 1, cols - 1)
            }
            'K' -> when (n1) {
                1 -> eraseRange(cursorRow, 0, cursorRow, cursorCol)
                2 -> eraseRange(cursorRow, 0, cursorRow, cols - 1)
                else -> eraseRange(cursorRow, cursorCol, cursorRow, cols - 1)
            }
            'L' -> scrollDownFrom(cursorRow)
            'M' -> scrollUpFrom(cursorRow)
            'h', 'l' -> {
                if (raw.contains("1049") || raw.contains("47")) {
                    if (final == 'h') clear()
                }
            }
            'X' -> {
                val count = maxOf(1, n1)
                for (c in cursorCol until minOf(cols, cursorCol + count)) {
                    chars[cursorRow][c] = ' '
                    colors[cursorRow][c] = -1
                }
            }
            else -> Unit
        }
    }

    private fun scrollDownFrom(startRow: Int) {
        for (r in rows - 1 downTo startRow + 1) {
            chars[r] = chars[r - 1].copyOf()
            colors[r] = colors[r - 1].copyOf()
            bold[r] = bold[r - 1].copyOf()
        }
        for (c in 0 until cols) {
            chars[startRow][c] = ' '
            colors[startRow][c] = -1
            bold[startRow][c] = false
        }
    }

    private fun scrollUpFrom(startRow: Int) {
        for (r in startRow until rows - 1) {
            chars[r] = chars[r + 1].copyOf()
            colors[r] = colors[r + 1].copyOf()
            bold[r] = bold[r + 1].copyOf()
        }
        for (c in 0 until cols) {
            chars[rows - 1][c] = ' '
            colors[rows - 1][c] = -1
            bold[rows - 1][c] = false
        }
    }

    private fun eraseRange(r1: Int, c1: Int, r2: Int, c2: Int) {
        for (r in r1..r2) {
            for (c in c1..c2) {
                if (r in 0 until rows && c in 0 until cols) {
                    chars[r][c] = ' '
                    colors[r][c] = -1
                    bold[r][c] = false
                }
            }
        }
    }

    private fun applySgr(codes: List<Int>) {
        var i = 0
        while (i < codes.size) {
            val code = codes[i]
            when {
                code == 0 -> { currentColor = -1; currentBold = false; reverse = false }
                code == 1 -> currentBold = true
                code == 22 -> currentBold = false
                code == 7 -> reverse = true
                code == 27 -> reverse = false
                code in 30..37 -> currentColor = code - 30
                code in 90..97 -> currentColor = code - 90 + 8
                code == 39 -> currentColor = -1
                code == 38 && i + 2 < codes.size && codes[i + 1] == 5 -> {
                    currentColor = 16 + codes[i + 2].coerceIn(0, 215)
                    i += 2
                }
                code == 38 && i + 4 < codes.size && codes[i + 1] == 2 -> {
                    currentColor = 256 + ((codes[i + 2] shl 16) or (codes[i + 3] shl 8) or codes[i + 4])
                    i += 4
                }
                code == 48 -> { /* 背景色暂不处理，保持可读 */ }
            }
            i++
        }
    }

    private fun colorOf(index: Int): Int = when {
        index < 0 -> 0xFFE6E6E6.toInt()
        index < 16 -> PALETTE[index]
        index >= 256 -> 0xFF000000.toInt() or (index - 256)
        else -> {
            val v = index - 16
            if (v < 216) {
                val r = v / 36
                val g = (v % 36) / 6
                val b = v % 6
                Color.rgb(r * 51, g * 51, b * 51)
            } else {
                val gray = 8 + (v - 216) * 10
                Color.rgb(gray, gray, gray)
            }
        }
    }

    /** 渲染成带颜色的文本（行尾空白会裁掉）。 */
    fun render(): CharSequence {
        val out = SpannableStringBuilder()
        for (r in 0 until rows) {
            var last = cols - 1
            while (last >= 0 && chars[r][last] == ' ' && colors[r][last] < 0) last--
            if (last < 0) {
                if (r < rows - 1) out.append("\n")
                continue
            }
            var c = 0
            while (c <= last) {
                val start = out.length
                val color = colors[r][c]
                val isBold = bold[r][c]
                if (color < 0) {
                    out.append(chars[r][c])
                } else {
                    out.append(chars[r][c])
                    out.setSpan(
                        ForegroundColorSpan(colorOf(color)), start, out.length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                if (isBold) {
                    out.setSpan(StyleSpan(android.graphics.Typeface.BOLD), start, out.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                c++
            }
            if (r < rows - 1) out.append("\n")
        }
        return out
    }
}

/** 极简的可变字节缓冲：处理被切开的 UTF-8 多字节序列。 */
private class ByteArrayOutputStreamCompat {
    private val bytes = ArrayList<Byte>(8)

    fun write(b: Int) {
        bytes.add(b.toByte())
        if (bytes.size > 8) bytes.removeAt(0)
    }

    fun decode(): String? {
        if (bytes.isEmpty()) return null
        val array = ByteArray(bytes.size) { bytes[it] }
        val first = array[0].toInt() and 0xFF
        val need = when {
            first < 0x80 -> 1
            first in 0xC0..0xDF -> 2
            first in 0xE0..0xEF -> 3
            first in 0xF0..0xF7 -> 4
            else -> 1
        }
        if (array.size < need) return null
        val text = String(array, 0, need, Charsets.UTF_8)
        repeat(need) { if (bytes.isNotEmpty()) bytes.removeAt(0) }
        return text
    }

    fun setLength(n: Int) {
        while (bytes.size > n) bytes.removeAt(bytes.size - 1)
    }
}
