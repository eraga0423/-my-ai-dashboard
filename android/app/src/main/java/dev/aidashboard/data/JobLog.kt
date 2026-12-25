package dev.aidashboard.data

enum class LogColor { Red, Green, Yellow, Blue, Gray }

data class LogSpan(val start: Int, val end: Int, val color: LogColor?, val bold: Boolean)

data class LogLine(val text: String, val spans: List<LogSpan> = emptyList())

/** [skipped] — сколько байт начала лога не загружено в память. */
data class JobLog(val lines: List<LogLine>, val skipped: Long = 0)

// В логе десятки тысяч строк, а регулярные выражения на Android медленные, поэтому строки разбираются вручную.
private val SECTION = Regex("""section_(?:start|end):\d+:[^\r\n]*\r(?:\u001B\[0K)?""")

/** Готовит лог к показу: убирает служебные метки GitLab, управляющие коды терминала превращает в цвет. */
fun parseJobLog(raw: String, skipped: Long = 0): JobLog {
    val joined = mutableListOf<StringBuilder>()
    raw.removeSuffix("\n").takeIf { it.isNotEmpty() }?.split('\n')?.forEach { line ->
        val mark = stampMark(line)
        val text = line.substring(mark + 1)
        if (mark >= 0 && line[mark] == '+' && joined.isNotEmpty()) {
            joined.last().append(text)
        } else {
            joined += StringBuilder(text)
        }
    }
    val style = LogStyle()
    val lines = joined.mapNotNull { line ->
        val text = if (line.contains("section_")) line.replace(SECTION, "") else line.toString()
        if (text.isEmpty() && line.isNotEmpty()) null else style.parse(overwritten(text))
    }
    return JobLog(lines, skipped)
}

/**
 * Runner начинает строку с `2026-01-02T03:04:05.678901Z 00O ` — время и номер потока.
 * Возвращает место последнего знака метки («+» — продолжение предыдущей строки) или -1.
 */
private fun stampMark(line: String): Int {
    if (line.length < 25 || !line[0].isDigit() || line[4] != '-' || line[10] != 'T') return -1
    val end = line.indexOf('Z')
    val mark = end + 5
    if (end !in 19..35 || mark >= line.length) return -1
    val valid = (0 until end).all { line[it].isDigit() || it == 10 || line[it] in "-:." } &&
        line[end + 1] == ' ' && line[end + 2] in HEX && line[end + 3] in HEX &&
        line[end + 4] in "OE" && line[mark] in " +"
    return if (valid) mark else -1
}

private const val HEX = "0123456789abcdef"

private fun StringBuilder.appendVisible(part: String) {
    for (char in part) {
        when {
            char == '\t' -> append("    ")
            char >= ' ' && char != '\u007F' -> append(char)
        }
    }
}

/** Прогресс-бары переписывают строку через \r; в терминале остаётся последний вариант. */
private fun overwritten(line: String): String =
    if ('\r' in line) line.split('\r').lastOrNull(::hasText).orEmpty() else line

private fun hasText(part: String): Boolean {
    var position = 0
    while (position < part.length) {
        if (part[position] != ESC) return true
        position = escapeEnd(part, position) ?: return true
    }
    return false
}

/** Место после управляющего кода терминала, который начинается в [start]; null, если код не закончен. */
private fun escapeEnd(line: String, start: Int): Int? {
    var i = start + 1
    return when (line.getOrNull(i)) {
        null -> null
        '[' -> {
            do i++ while (i < line.length && line[i] in '0'..'?')
            while (i < line.length && line[i] in ' '..'/') i++
            (i + 1).takeIf { i < line.length && line[i] in '@'..'~' }
        }
        ']' -> {
            while (i < line.length && line[i] != '\u0007' && line[i] != ESC) i++
            when {
                i >= line.length -> null
                line[i] != ESC -> i + 1
                line.getOrNull(i + 1) == '\\' -> i + 2
                else -> null
            }
        }
        else -> (i + 1).takeIf { line[i] in '@'..'_' }
    }
}

private const val ESC = '\u001B'

/** Цвет действует до сброса, в том числе на следующих строках. */
private class LogStyle {
    private var color: LogColor? = null
    private var bold = false

    fun parse(line: String): LogLine {
        val text = StringBuilder()
        val spans = mutableListOf<LogSpan>()
        fun add(part: String) {
            val start = text.length
            text.appendVisible(part)
            if (text.length > start && (color != null || bold)) spans += LogSpan(start, text.length, color, bold)
        }
        var position = 0
        while (position < line.length) {
            val code = line.indexOf(ESC, position)
            if (code < 0) break
            add(line.substring(position, code))
            val end = escapeEnd(line, code)
            if (end != null && line[code + 1] == '[' && line[end - 1] == 'm') apply(line.substring(code + 2, end - 1))
            position = end ?: (code + 1)
        }
        add(line.substring(position))
        return LogLine(text.toString(), spans)
    }

    private fun apply(codes: String) {
        val values = codes.split(';').map { it.toIntOrNull() ?: 0 }
        var i = 0
        while (i < values.size) {
            when (values[i]) {
                0 -> {
                    color = null
                    bold = false
                }
                1 -> bold = true
                22 -> bold = false
                31, 91 -> color = LogColor.Red
                32, 92 -> color = LogColor.Green
                33, 93 -> color = LogColor.Yellow
                34, 35, 36, 94, 95, 96 -> color = LogColor.Blue
                90 -> color = LogColor.Gray
                30, 37, 39, 97 -> color = null
                // Палитра из 256 цветов и RGB: параметры цвета нельзя принять за отдельные коды.
                38, 48 -> {
                    if (values[i] == 38) color = null
                    i += if (values.getOrNull(i + 1) == 2) 4 else 2
                }
            }
            i++
        }
    }
}
