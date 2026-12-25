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
)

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
)

@Serializable
data class GlReferences(val full: String = "")

@Serializable
data class GlPipeline(val status: String = "")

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
data class ApproveRequest(val sha: String)

enum class LineKind { Hunk, Added, Removed, Context, Note }

data class DiffLine(val kind: LineKind, val number: Int?, val text: String)

data class FileDiff(
    val path: String,
    val status: String?,
    val lines: List<DiffLine>,
    val added: Int,
    val removed: Int,
)

private val HUNK = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

/** Номер строки — в новой версии файла, для удалённых строк — в старой. */
fun parseDiff(diff: String): List<DiffLine> {
    var old = 0
    var new = 0
    return diff.removeSuffix("\n").takeIf { it.isNotEmpty() }?.split('\n').orEmpty().map { line ->
        val hunk = HUNK.find(line)
        when {
            hunk != null -> {
                old = hunk.groupValues[1].toInt()
                new = hunk.groupValues[2].toInt()
                DiffLine(LineKind.Hunk, null, line)
            }
            line.startsWith("+") -> DiffLine(LineKind.Added, new++, line.drop(1))
            line.startsWith("-") -> DiffLine(LineKind.Removed, old++, line.drop(1))
            line.startsWith("\\") -> DiffLine(LineKind.Note, null, line.drop(1).trim())
            else -> {
                old++
                DiffLine(LineKind.Context, new++, line.drop(1))
            }
        }
    }
}

fun GlDiff.toFileDiff(): FileDiff {
    val parsed = parseDiff(diff)
    val lines = parsed.ifEmpty {
        val note = when {
            tooLarge || collapsed -> "Изменения слишком большие, GitLab их не отдал. Откройте MR в браузере."
            renamedFile -> "Файл переименован без изменений"
            else -> "Нет текстовых изменений: пустой или двоичный файл либо смена прав"
        }
        listOf(DiffLine(LineKind.Note, null, note))
    }
    return FileDiff(
        path = if (renamedFile && oldPath != newPath) "$oldPath → $newPath" else newPath,
        status = when {
            newFile -> "новый"
            deletedFile -> "удалён"
            renamedFile -> "переименован"
            else -> null
        },
        lines = lines,
        added = parsed.count { it.kind == LineKind.Added },
        removed = parsed.count { it.kind == LineKind.Removed },
    )
}
