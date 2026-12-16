package com.kiktor.v2whitelist.core.subscription.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GitHostAuthHelperTest {

    private val tokens = GitHostAuthTokens(
        githubToken = "ghp_secret123",
        gitlabToken = "glpat_secret456",
        codebergToken = "cb_secret789"
    )

    @Test
    fun `returns github bearer header for supported github https hosts`() {
        assertEquals(
            mapOf("Authorization" to "Bearer ghp_secret123"),
            GitHostAuthHelper.authHeadersForUrl("https://api.github.com/repos/a/b/releases", tokens)
        )
        assertEquals(
            mapOf("Authorization" to "Bearer ghp_secret123"),
            GitHostAuthHelper.authHeadersForUrl("https://raw.githubusercontent.com/user/repo/main/sub.txt", tokens)
        )
        assertEquals(
            mapOf("Authorization" to "Bearer ghp_secret123"),
            GitHostAuthHelper.authHeadersForUrl("https://github.com/user/repo/releases/latest/download/geosite.dat", tokens)
        )
    }

    @Test
    fun `returns gitlab and codeberg headers for their hosts`() {
        assertEquals(
            mapOf("PRIVATE-TOKEN" to "glpat_secret456"),
            GitHostAuthHelper.authHeadersForUrl("https://gitlab.com/user/repo/-/raw/main/sub.txt", tokens)
        )
        assertEquals(
            mapOf("Authorization" to "token cb_secret789"),
            GitHostAuthHelper.authHeadersForUrl("https://codeberg.org/user/repo/raw/branch/main/sub.txt", tokens)
        )
    }

    @Test
    fun `never attaches tokens over plain http or on redirect hosts or unknown domains`() {
        assertTrue(GitHostAuthHelper.authHeadersForUrl("http://api.github.com/repos/a/b", tokens).isEmpty())
        assertTrue(GitHostAuthHelper.authHeadersForUrl("https://objects.githubusercontent.com/artifact", tokens).isEmpty())
        assertTrue(GitHostAuthHelper.authHeadersForUrl("https://evil.example.com/sub.txt", tokens).isEmpty())
        assertTrue(GitHostAuthHelper.authHeadersForUrl("https://user@api.github.com/repos", tokens).isEmpty())
    }

    @Test
    fun `returns empty map when token for host is blank`() {
        val onlyGitlab = GitHostAuthTokens(gitlabToken = "glpat_only")
        assertTrue(GitHostAuthHelper.authHeadersForUrl("https://api.github.com/repos", onlyGitlab).isEmpty())
        assertEquals(
            mapOf("PRIVATE-TOKEN" to "glpat_only"),
            GitHostAuthHelper.authHeadersForUrl("https://gitlab.com/a/b", onlyGitlab)
        )
    }
}
