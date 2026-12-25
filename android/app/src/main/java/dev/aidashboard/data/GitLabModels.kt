package dev.aidashboard.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GlUser(val username: String, val name: String = username)

@Serializable
data class GlProject(
    val id: Long,
    @SerialName("name_with_namespace") val name: String = "",
    @SerialName("path_with_namespace") val path: String,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("default_branch") val defaultBranch: String? = null,
    @SerialName("web_url") val webUrl: String? = null,
    /** never, always, default_on или default_off. */
    @SerialName("squash_option") val squashOption: String? = null,
)

@Serializable
data class GlBranch(
    val name: String,
    /** Слита в основную ветку проекта. */
    val merged: Boolean = false,
    val protected: Boolean = false,
    val default: Boolean = false,
    val commit: GlCommit? = null,
)

@Serializable
data class GlTag(val name: String, val commit: GlCommit? = null, val release: GlRelease? = null)

@Serializable
data class GlRelease(@SerialName("tag_name") val tag: String = "")

@Serializable
data class GlMergeRequest(
    val id: Long,
    val iid: Long,
    @SerialName("project_id") val projectId: Long,
    val title: String = "",
    val description: String? = null,
    val state: String = "",
    val draft: Boolean = false,
    val author: GlUser? = null,
    val reviewers: List<GlUser> = emptyList(),
    @SerialName("source_branch") val sourceBranch: String = "",
    @SerialName("target_branch") val targetBranch: String = "",
    val sha: String? = null,
    @SerialName("web_url") val webUrl: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val references: GlReferences? = null,
    @SerialName("detailed_merge_status") val mergeStatus: String? = null,
    @SerialName("head_pipeline") val pipeline: GlPipeline? = null,
    @SerialName("diff_refs") val diffRefs: GlDiffRefs? = null,
    val squash: Boolean = false,
    @SerialName("force_remove_source_branch") val removeSourceBranch: Boolean = false,
    /** Автор или другой участник уже попросил слить MR после проверок. */
    @SerialName("merge_when_pipeline_succeeds") val autoMerge: Boolean = false,
    val user: GlMrUser? = null,
)

/** Права текущего пользователя в MR. */
@Serializable
data class GlMrUser(@SerialName("can_merge") val canMerge: Boolean = false)

@Serializable
data class GlReferences(val full: String = "")

@Serializable
data class GlApprovals(
    @SerialName("approvals_required") val required: Int = 0,
    @SerialName("approvals_left") val left: Int = 0,
    @SerialName("approved_by") val approvedBy: List<GlApprover> = emptyList(),
    @SerialName("user_has_approved") val userHasApproved: Boolean = false,
    @SerialName("user_can_approve") val userCanApprove: Boolean = false,
    @SerialName("require_password_to_approve") val passwordRequired: Boolean = false,
)

@Serializable
data class GlApprover(val user: GlUser)

@Serializable
data class GlCommit(
    val id: String,
    @SerialName("short_id") val shortId: String = "",
    val title: String = "",
    val message: String = "",
    @SerialName("author_name") val authorName: String = "",
    @SerialName("authored_date") val authoredDate: String? = null,
    @SerialName("committed_date") val committedDate: String? = null,
    @SerialName("last_pipeline") val lastPipeline: GlPipeline? = null,
    @SerialName("web_url") val webUrl: String? = null,
)

@Serializable
data class GlDiff(
    @SerialName("old_path") val oldPath: String = "",
    @SerialName("new_path") val newPath: String = "",
    val diff: String = "",
    @SerialName("new_file") val newFile: Boolean = false,
    @SerialName("renamed_file") val renamedFile: Boolean = false,
    @SerialName("deleted_file") val deletedFile: Boolean = false,
    val collapsed: Boolean = false,
    @SerialName("too_large") val tooLarge: Boolean = false,
)

@Serializable
data class GlCompare(
    val diffs: List<GlDiff> = emptyList(),
    @SerialName("compare_timeout") val timeout: Boolean = false,
)

/** [capped] — коммитов не меньше [value], точное число не считалось. */
data class CommitCount(val value: Int, val capped: Boolean = false) {
    override fun toString() = if (capped) "$value+" else "$value"
}

/** Необязательные поля со значением null в запрос не попадают. */
@Serializable
data class ApproveRequest(val sha: String)

@Serializable
data class NewMergeRequest(
    @SerialName("source_branch") val source: String,
    @SerialName("target_branch") val target: String,
    val title: String,
    val description: String,
    @SerialName("remove_source_branch") val removeSourceBranch: Boolean,
)

@Serializable
data class UpdateMergeRequest(@SerialName("state_event") val stateEvent: String? = null, val title: String? = null)

@Serializable
data class MergeRequestBody(
    val sha: String,
    val squash: Boolean,
    @SerialName("should_remove_source_branch") val removeSourceBranch: Boolean,
    @SerialName("auto_merge") val autoMerge: Boolean?,
    /** Прежнее имя auto_merge: старый GitLab незнакомый параметр пропустит и сольёт MR сразу. */
    @SerialName("merge_when_pipeline_succeeds") val whenPipelineSucceeds: Boolean?,
)

@Serializable
data class NoteRequest(val body: String, val position: GlPosition? = null)

@Serializable
data class ResolveRequest(val resolved: Boolean)

@Serializable
data class PipelineRequest(val ref: String)

enum class LineKind { Hunk, Added, Removed, Context, Note }

/** [old] и [new] — номера строки в старой и новой версии файла. */
data class DiffLine(val kind: LineKind, val old: Int?, val new: Int?, val text: String)

enum class FileStatus(val letter: String, val label: String) {
    Added("A", "новый"),
    Modified("M", "изменён"),
    Deleted("D", "удалён"),
    Renamed("R", "переименован"),
}

data class FileDiff(
    val oldPath: String,
    val path: String,
    val status: FileStatus,
    val lines: List<DiffLine>,
    val added: Int,
    val removed: Int,
    /** Почему вместо изменений показано пояснение, например «двоичный файл». */
    val unavailable: String? = null,
)

private val HUNK = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

fun parseDiff(diff: String): List<DiffLine> {
    var old = 0
    var new = 0
    return diff.removeSuffix("\n").takeIf { it.isNotEmpty() }?.split('\n').orEmpty().map { line ->
        val hunk = HUNK.find(line)
        when {
            hunk != null -> {
                old = hunk.groupValues[1].toInt()
                new = hunk.groupValues[2].toInt()
                DiffLine(LineKind.Hunk, null, null, line)
            }
            line.startsWith("+") -> DiffLine(LineKind.Added, null, new++, line.drop(1))
            line.startsWith("-") -> DiffLine(LineKind.Removed, old++, null, line.drop(1))
            line.startsWith("\\") -> DiffLine(LineKind.Note, null, null, line.drop(1).trim())
            else -> DiffLine(LineKind.Context, old++, new++, line.drop(1))
        }
    }
}

/** Заменяет неизменённые строки пометкой с их количеством. */
fun foldContext(lines: List<DiffLine>): List<DiffLine> = buildList {
    var hidden = 0
    fun flush() {
        if (hidden > 0) add(DiffLine(LineKind.Note, null, null, "⋯ без изменений: $hidden"))
        hidden = 0
    }
    lines.forEach { line ->
        if (line.kind == LineKind.Context) {
            hidden++
        } else {
            flush()
            add(line)
        }
    }
    flush()
}

fun GlDiff.toFileDiff(): FileDiff {
    val binary = diff.startsWith("Binary files ")
    val parsed = if (binary) emptyList() else parseDiff(diff)
    return FileDiff(
        oldPath = oldPath,
        path = newPath,
        status = when {
            newFile -> FileStatus.Added
            deletedFile -> FileStatus.Deleted
            renamedFile -> FileStatus.Renamed
            else -> FileStatus.Modified
        },
        lines = parsed,
        added = parsed.count { it.kind == LineKind.Added },
        removed = parsed.count { it.kind == LineKind.Removed },
        unavailable = when {
            parsed.isNotEmpty() -> null
            tooLarge || collapsed -> "Изменения слишком большие, GitLab их не отдал"
            binary -> "Двоичный файл: построчных изменений нет"
            renamedFile -> "Файл переименован, содержимое не изменилось"
            else -> "GitLab не показал изменений: файл пустой, двоичный или изменились только права"
        },
    )
}
