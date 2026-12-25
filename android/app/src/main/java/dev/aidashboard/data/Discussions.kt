package dev.aidashboard.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Три коммита, к которым GitLab привязывает изменения MR и комментарии к строкам. */
@Serializable
data class GlDiffRefs(
    @SerialName("base_sha") val base: String = "",
    @SerialName("start_sha") val start: String = "",
    @SerialName("head_sha") val head: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GlPosition(
    @SerialName("base_sha") val base: String = "",
    @SerialName("start_sha") val start: String = "",
    @SerialName("head_sha") val head: String = "",
    // Значение по умолчанию GitLab тоже требует указывать.
    @EncodeDefault @SerialName("position_type") val type: String = "text",
    @SerialName("old_path") val oldPath: String? = null,
    @SerialName("new_path") val newPath: String? = null,
    @SerialName("old_line") val oldLine: Int? = null,
    @SerialName("new_line") val newLine: Int? = null,
) {
    val path: String get() = newPath ?: oldPath.orEmpty()
    val refs: GlDiffRefs get() = GlDiffRefs(base, start, head)
}

@Serializable
data class GlNote(
    val id: Long,
    val body: String = "",
    val author: GlUser? = null,
    @SerialName("created_at") val createdAt: String? = null,
    /** Запись самого GitLab, например о новых коммитах. */
    val system: Boolean = false,
    val resolvable: Boolean = false,
    val resolved: Boolean = false,
    val position: GlPosition? = null,
)

@Serializable
data class GlDiscussion(val id: String, val notes: List<GlNote> = emptyList()) {
    val system: Boolean get() = notes.all { it.system }
    val resolvable: Boolean get() = notes.any { it.resolvable }

    /** Обсуждение решено, когда решены все его комментарии. */
    val resolved: Boolean get() = resolvable && notes.none { it.resolvable && !it.resolved }
    val position: GlPosition? get() = notes.firstOrNull()?.position
}

/**
 * Место для комментария к строке. У добавленной строки есть только новый номер, у удалённой — только старый,
 * у неизменённой GitLab требует оба. null — к служебной строке комментарий не привязать.
 */
fun commentPosition(refs: GlDiffRefs, file: FileDiff, line: DiffLine): GlPosition? {
    if (line.kind == LineKind.Hunk || line.kind == LineKind.Note) return null
    if (refs.base.isEmpty() || refs.start.isEmpty() || refs.head.isEmpty()) return null
    return GlPosition(
        base = refs.base,
        start = refs.start,
        head = refs.head,
        oldPath = file.oldPath,
        newPath = file.path,
        oldLine = line.old,
        newLine = line.new,
    )
}

/** Строка файла: у добавленной и удалённой строк с одним номером ключи разные. */
data class LineKey(val path: String, val old: Int?, val new: Int?)

/** Обсуждения строк показанной версии MR. Комментарии к прежним версиям сюда не попадают: их строки могли сместиться. */
fun lineThreads(discussions: List<GlDiscussion>, refs: GlDiffRefs?): Map<LineKey, List<GlDiscussion>> =
    discussions
        .filter { it.position?.refs == refs && (it.position?.oldLine ?: it.position?.newLine) != null }
        .groupBy { it.position!!.run { LineKey(path, oldLine, newLine) } }
