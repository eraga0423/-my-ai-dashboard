package dev.aidashboard

import dev.aidashboard.data.DataException
import dev.aidashboard.data.FileStatus
import dev.aidashboard.data.GitInfo
import dev.aidashboard.data.LineKind
import dev.aidashboard.data.LocalCommit
import dev.aidashboard.data.parseGitDiff
import dev.aidashboard.data.toWorkspace
import dev.aidashboard.data.unquote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Примеры получены настоящими командами git. */
class WorkspaceGitTest {
    private val status = """
 M bin
 D del.txt
 M m.txt
MM mm.txt
 M mode.sh
R  ren.txt -> new.txt
A  st.txt
 M "with space.txt"
 M "\321\204\320\260\320\271\320\273.txt"
?? d/
?? un.txt
""".drop(1)
    private val diff = """
diff --git a/bin b/bin
index bdc955b..8835708 100644
Binary files a/bin and b/bin differ
diff --git a/del.txt b/del.txt
deleted file mode 100644
index 587be6b..0000000
--- a/del.txt
+++ /dev/null
@@ -1 +0,0 @@
-x
diff --git a/m.txt b/m.txt
index de98044..36ef1ba 100644
--- a/m.txt
+++ b/m.txt
@@ -1,3 +1,3 @@
 a
--- b/not a header
-c
+diff --git a/x b/x
+c
\ No newline at end of file
diff --git a/mm.txt b/mm.txt
index 655c6e6..5e28b27 100644
--- a/mm.txt
+++ b/mm.txt
@@ -1 +1 @@
-s1
+s2
diff --git a/mode.sh b/mode.sh
old mode 100644
new mode 100755
diff --git a/with space.txt b/with space.txt
index bca70f3..73c52c3 100644
--- a/with space.txt${'\t'}
+++ b/with space.txt${'\t'}
@@ -1 +1 @@
-q
+Q
diff --git "a/\321\204\320\260\320\271\320\273.txt" "b/\321\204\320\260\320\271\320\273.txt"
index 90e3dba..0148989 100644
--- "a/\321\204\320\260\320\271\320\273.txt"
+++ "b/\321\204\320\260\320\271\320\273.txt"
@@ -1 +1 @@
-й
+к
""".drop(1)

    @Test
    fun `status and diff become one list of files`() {
        val files = GitInfo(status, "3f04e08 First: init\n", diff).toWorkspace().also {
            assertEquals(listOf(LocalCommit("3f04e08", "First: init")), it.commits)
        }.files
        assertEquals(
            listOf("bin", "del.txt", "m.txt", "mm.txt", "mode.sh", "new.txt", "st.txt", "with space.txt", "файл.txt", "d/", "un.txt"),
            files.map { it.path },
        )
        val byPath = files.associateBy { it.path }
        fun reason(path: String) = byPath.getValue(path).unavailable.orEmpty()
        assertTrue(reason("bin").startsWith("Двоичный"))
        assertTrue(reason("mode.sh").endsWith("100644 → 100755"))
        assertTrue(reason("new.txt").contains("staged"))
        assertTrue(reason("st.txt").contains("staged"))
        assertTrue(reason("d/").startsWith("Новая папка"))
        assertTrue(reason("un.txt").startsWith("Новый файл"))
        assertEquals(FileStatus.Deleted, byPath.getValue("del.txt").status)
        assertEquals("ren.txt", byPath.getValue("new.txt").oldPath)
        assertEquals(LineKind.Note, byPath.getValue("mm.txt").lines.first().kind)
        val m = byPath.getValue("m.txt")
        assertNull(m.unavailable)
        assertEquals(2 to 2, m.added to m.removed)
        assertEquals(1 to 1, byPath.getValue("файл.txt").let { it.added to it.removed })
    }

    @Test
    fun `truncated diff is marked and missing files explain why`() {
        val cut = diff.substringBefore("+c\n") + "\n\n... [DIFF TRUNCATED]"
        val parsed = parseGitDiff(cut, truncated = true)
        assertEquals("Дальше diff обрезан сервером", parsed.last().lines.last().text)
        val files = GitInfo(status, "", cut, truncated = true).toWorkspace().files.associateBy { it.path }
        assertTrue(files.getValue("with space.txt").unavailable.orEmpty().startsWith("Не поместился"))
    }

    @Test
    fun `conflict is not shown as an ordinary diff`() {
        val conflict = "diff --cc m.txt\nindex b680253,13e7564..0000000\n--- a/m.txt\n+++ b/m.txt\n@@@ -1,1 -1,1 +1,5 @@@\n++<<<<<<< HEAD\n +z\n"
        val file = GitInfo("UU m.txt\n", "", conflict).toWorkspace().files.single()
        assertTrue(file.unavailable.orEmpty().startsWith("Конфликт"))
    }

    @Test
    fun `git error is not an empty result`() {
        assertThrows(DataException::class.java) { GitInfo(error = "fatal: not a git repository").toWorkspace() }
        assertEquals("warning: x", GitInfo(" M a\n", error = "warning: x").toWorkspace().warning)
        assertTrue(GitInfo().toWorkspace().files.isEmpty())
    }

    @Test
    fun `quoted names are decoded`() {
        assertEquals("a\"b\\c\td", unquote(""""a\"b\\c\td""""))
        assertEquals("файл 1", unquote(""""\321\204\320\260\320\271\320\273 1""""))
        assertEquals("plain", unquote("plain"))
    }
}
