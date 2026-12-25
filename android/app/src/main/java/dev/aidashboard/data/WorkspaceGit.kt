package dev.aidashboard.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream

/** Вывод команд git в рабочей папке задачи: `status --short`, `log --oneline -n 5` и `diff`. */
@Serializable
data class GitInfo(
    val status: String = "",
    @SerialName("recent_commits") val recentCommits: String = "",
    val diff: String = "",
    val truncated: Boolean = false,
    val error: String? = null,
)

data class LocalCommit(val sha: String, val title: String)

data class Workspace(
    val files: List<FileDiff>,
    val commits: List<LocalCommit>,
    val truncated: Boolean,
    /** Предупреждение git, при котором остальные данные всё же получены. */
    val warning: String?,
)

fun GitInfo.toWorkspace(): Workspace {
    val problem = error?.takeIf { it.isNotBlank() }
    // Пустой ответ с ошибкой — это не «изменений нет».
    if (problem != null && status.isBlank() && diff.isBlank()) {
        throw DataException("Git в рабочей папке не прочитан: ${problem.take(MAX_ERROR)}")
    }
    val diffs = parseGitDiff(diff, truncated).associateBy { it.path }
    val listed = parseGitStatus(status).map { it.toFileDiff(diffs[it.path], truncated) }
    val paths = listed.map { it.path }.toSet()
    return Workspace(
        // Файл мог измениться между командами: тогда он есть только в diff.
        files = (listed + diffs.values.filter { it.path !in paths }).distinctBy { it.path },
        commits = recentCommits.lines().filter { it.isNotBlank() }
            .map { LocalCommit(it.substringBefore(' '), it.substringAfter(' ', "")) },
        truncated = truncated,
        warning = problem?.take(MAX_ERROR),
    )
}

private const val MAX_ERROR = 300

/** [index] — состояние в индексе (staged), [worktree] — в рабочей папке. */
data class StatusEntry(val index: Char, val worktree: Char, val path: String, val oldPath: String = path)

fun parseGitStatus(text: String): List<StatusEntry> = text.lines().filter { it.length > 3 && it[2] == ' ' }.map { line ->
    val rest = line.drop(3)
    val renamed = line[0] in "RC" || line[1] in "RC"
    // Имена с пробелами в status взяты в кавычки, поэтому стрелка однозначна.
    val split = if (renamed) rest.indexOf(" -> ") else -1
    if (split < 0) {
        StatusEntry(line[0], line[1], unquote(rest))
    } else {
        StatusEntry(line[0], line[1], unquote(rest.drop(split + 4)), unquote(rest.take(split)))
    }
}

private val CONFLICTS = setOf("DD", "AU", "UD", "UA", "DU", "AA", "UU")

private fun StatusEntry.toFileDiff(diff: FileDiff?, truncated: Boolean): FileDiff {
    val conflict = "$index$worktree" in CONFLICTS
    val staged = index != ' ' && index != '?'
    val status = when {
        index == '?' || index == 'A' -> FileStatus.Added
        index == 'D' || worktree == 'D' -> FileStatus.Deleted
        index == 'R' || index == 'C' || worktree == 'R' -> FileStatus.Renamed
        else -> FileStatus.Modified
    }
    if (diff != null && diff.unavailable == null && !conflict) {
        val note = DiffLine(LineKind.Note, null, null, "Часть изменений уже в индексе (staged), здесь их не видно")
        return diff.copy(status = status, oldPath = oldPath, lines = if (staged) listOf(note) + diff.lines else diff.lines)
    }
    val reason = when {
        conflict -> "Конфликт слияния: сравнение двух версий здесь не показать"
        diff?.unavailable != null -> diff.unavailable
        path.endsWith("/") -> "Новая папка, ещё не добавленная в Git. Сервер не передаёт её содержимое."
        index == '?' -> "Новый файл, ещё не добавленный в Git. Сервер не передаёт его содержимое."
        worktree == ' ' -> "Изменения уже в индексе (staged). Сервер передаёт только неиндексированные."
        truncated -> "Не поместился: сервер обрезал слишком большой diff"
        else -> "Сервер не передал изменения этого файла"
    }
    return FileDiff(oldPath, path, status, emptyList(), 0, 0, reason)
}

private const val FILE_START = "diff --"
private const val TRUNCATED_MARK = "\n\n... [DIFF TRUNCATED]"

/** Делит вывод `git diff` на файлы. Строки самого кода всегда начинаются с пробела, «+», «-» или «\». */
fun parseGitDiff(text: String, truncated: Boolean): List<FileDiff> {
    val sections = mutableListOf<MutableList<String>>()
    val body = if (truncated) text.removeSuffix(TRUNCATED_MARK) else text.removeSuffix("\n")
    body.split('\n').forEach { line ->
        if (line.startsWith(FILE_START)) sections += mutableListOf(line) else sections.lastOrNull()?.add(line)
    }
    return sections.mapIndexedNotNull { i, lines -> parseSection(lines, cut = truncated && i == sections.lastIndex) }
}

private fun parseSection(lines: List<String>, cut: Boolean): FileDiff? {
    val body = lines.indexOfFirst { it.startsWith("@@") }.let { if (it < 0) lines.size else it }
    val header = lines.take(body)
    fun value(prefix: String) = header.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
    // После имени с пробелом git ставит табуляцию.
    fun side(prefix: String) = value(prefix)?.removeSuffix("\t")?.let(::unquote)?.takeIf { it != "/dev/null" }?.withoutSide()
    val combined = value("diff --cc ") ?: value("diff --combined ")
    val old = side("--- ")
    val path = side("+++ ") ?: old ?: combined?.let(::unquote) ?: value("diff --git ")?.let(::pathFromHeader) ?: return null
    val parsed = if (combined != null) emptyList() else parseDiff(lines.drop(body).joinToString("\n"))
    val mode = value("new mode ")
    val note = if (cut) listOf(DiffLine(LineKind.Note, null, null, "Дальше diff обрезан сервером")) else emptyList()
    return FileDiff(
        oldPath = old ?: path,
        path = path,
        status = when {
            value("new file mode ") != null -> FileStatus.Added
            value("deleted file mode ") != null -> FileStatus.Deleted
            else -> FileStatus.Modified
        },
        lines = if (parsed.isEmpty()) emptyList() else parsed + note,
        added = parsed.count { it.kind == LineKind.Added },
        removed = parsed.count { it.kind == LineKind.Removed },
        unavailable = when {
            parsed.isNotEmpty() -> null
            combined != null -> "Конфликт слияния: сравнение двух версий здесь не показать"
            cut -> "Не поместился: сервер обрезал слишком большой diff"
            header.any { it.startsWith("Binary files ") } -> "Двоичный файл: построчных изменений нет"
            mode != null -> "Изменились только права файла: ${value("old mode ")} → $mode"
            else -> "Содержимое не изменилось"
        },
    )
}

private val SIDE = Regex("^[abciow]/")

private fun String.withoutSide() = replaceFirst(SIDE, "")

/** Строка `a/путь b/путь`: у файлов без «---» и «+++» обе половины одинаковы. */
private fun pathFromHeader(names: String): String =
    unquote(names.drop(names.length / 2 + 1)).withoutSide()

/** Git берёт необычные имена в кавычки, а не-ASCII байты записывает как `\321\204`. */
fun unquote(name: String): String {
    if (name.length < 2 || !name.startsWith('"') || !name.endsWith('"')) return name
    val text = name.substring(1, name.length - 1)
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        val octal = if (text[i] == '\\') text.drop(i + 1).take(3).takeIf { it.length == 3 && it.all { c -> c in '0'..'7' } } else null
        when {
            octal != null -> {
                bytes.write(octal.toInt(8))
                i += 4
            }
            text[i] == '\\' && i + 1 < text.length -> {
                bytes.write(ESCAPES[text[i + 1]] ?: text[i + 1].code)
                i += 2
            }
            else -> {
                val end = text.indexOf('\\', i + 1).let { if (it < 0) text.length else it }
                bytes.write(text.substring(i, end).toByteArray())
                i = end
            }
        }
    }
    return bytes.toString("UTF-8")
}

private val ESCAPES = mapOf('n' to 10, 't' to 9, 'r' to 13, 'a' to 7, 'b' to 8, 'f' to 12, 'v' to 11)
