package dev.aidashboard

import dev.aidashboard.data.GitLabTarget
import dev.aidashboard.data.LinkResult
import dev.aidashboard.data.MrTab
import dev.aidashboard.data.ProjectTab
import dev.aidashboard.data.RefTab
import dev.aidashboard.data.parseGitLabLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitLabLinkTest {
    private val sha = "0123456789abcdef0123456789abcdef01234567"

    private fun parse(text: String) = parseGitLabLink(text, "https://gitlab.com/")

    private fun target(path: String) = (parse("https://gitlab.com/$path") as? LinkResult.Open)?.target

    @Test
    fun `merge request links with nested groups, tabs, query and fragment`() {
        assertEquals(GitLabTarget.MergeRequest("g/sub/app", 123), target("g/sub/app/-/merge_requests/123"))
        assertEquals(GitLabTarget.MergeRequest("g/app", 1, MrTab.Discussions), target("g/app/-/merge_requests/1/?a=b#note_5"))
        assertEquals(GitLabTarget.MergeRequest("g/app", 1, MrTab.Changes), target("g/app/-/merge_requests/1/diffs"))
        assertEquals(GitLabTarget.MergeRequest("g/app", 1, MrTab.Commits), target("g/app/-/merge_requests/1/commits"))
        assertEquals(GitLabTarget.Commit("g/app", sha), target("g/app/-/merge_requests/1/diffs?commit_id=$sha"))
    }

    @Test
    fun `project, commit and branch links`() {
        assertEquals(GitLabTarget.Project("g/sub/app"), target("g/sub/app/"))
        assertEquals(GitLabTarget.Commit("g/app", sha), target("g/app/-/commit/$sha"))
        assertEquals(GitLabTarget.Ref("g/app", "feature/x"), target("g/app/-/tree/feature/x?ref_type=heads"))
        assertEquals(GitLabTarget.Ref("g/app", "fix #1"), target("g/app/-/commits/fix%20%231"))
    }

    @Test
    fun `link is taken out of a message`() {
        val expected = LinkResult.Open(GitLabTarget.MergeRequest("g/app", 7))
        assertEquals(expected, parse("Глянь (https://gitlab.com/g/app/-/merge_requests/7)."))
        assertEquals(expected, parse("https://t.me/x и\nhttps://gitlab.com/g/app/-/merge_requests/7, срочно"))
        assertEquals(expected, parse(" gitlab.com/g/app/-/merge_requests/7 "))
    }

    @Test
    fun `other hosts and schemes are not opened`() {
        listOf(
            "https://gitlab.com.evil.example/g/a/-/merge_requests/1",
            "https://gitlab.com@evil.example/g/a/-/merge_requests/1",
            "https://user@gitlab.com/g/a/-/merge_requests/1",
            "http://gitlab.com/g/a/-/merge_requests/1",
            "https://gitlab.com:8443/g/a/-/merge_requests/1",
        ).forEach { assertTrue(it, parse(it) is LinkResult.OtherServer) }
        assertEquals(LinkResult.NotFound, parse("просто текст"))
        assertEquals(LinkResult.NotFound, parse(""))
    }

    @Test
    fun `pages without a screen are recognised`() {
        listOf("", "g", "users/sign_in", "groups/g/sub", "-/profile/x", "g/a/-/merge_requests/x", "g/a/-/commit/zz", "g/a/-/issues/1", "g/a/-/pipelines/new", "g/a/-/jobs")
            .forEach { assertTrue(it, parse("https://gitlab.com/$it") is LinkResult.NoScreen) }
        assertTrue(parse("https://gitlab.com/g%2Fb/a/-/merge_requests/1") is LinkResult.NoScreen)
    }

    @Test
    fun `ci, branch list and tag links`() {
        assertEquals(GitLabTarget.Pipeline("g/a", 5), target("g/a/-/pipelines/5/failures"))
        assertEquals(GitLabTarget.Job("g/a", 6), target("g/a/-/jobs/6#L20"))
        assertEquals(GitLabTarget.Project("g/a", ProjectTab.Pipelines), target("g/a/-/pipelines"))
        assertEquals(GitLabTarget.Ref("g/a", "feature/x", RefTab.Pipelines), target("g/a/-/pipelines?ref=feature/x"))
        assertEquals(GitLabTarget.MergeRequest("g/a", 1, MrTab.Pipelines), target("g/a/-/merge_requests/1/pipelines"))
        assertEquals(GitLabTarget.Project("g/a", ProjectTab.Branches), target("g/a/-/branches/all"))
        assertEquals(GitLabTarget.Project("g/a", ProjectTab.Tags), target("g/a/-/tags"))
        assertEquals(GitLabTarget.Ref("g/a", "v1.0"), target("g/a/-/tags/v1.0"))
    }

    @Test
    fun `compare links keep base and head, forks and direct diffs go to the browser`() {
        assertEquals(GitLabTarget.Compare("g/a", "dev", "feature/x"), target("g/a/-/compare/dev...feature%2Fx"))
        assertEquals(GitLabTarget.Compare("g/a", "dev", "feature/x"), target("g/a/-/compare/dev...feature/x?view=inline"))
        listOf("dev..x", "dev...user:x", "dev...", "dev...x?from_project_id=7", "dev...x?straight=true", "")
            .forEach { assertTrue(it, parse("https://gitlab.com/g/a/-/compare/$it") is LinkResult.NoScreen) }
    }
}
