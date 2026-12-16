package com.kiktor.v2whitelist.core.subscription.network

/**
 * Необязательные пользовательские токены доступа к Git-хостингам
 * для увеличения лимита запросов (API/raw) или чтения приватных источников.
 */
data class GitHostAuthTokens(
    val githubToken: String = "",
    val gitlabToken: String = "",
    val codebergToken: String = ""
) {
    fun isEmpty(): Boolean =
        githubToken.isBlank() && gitlabToken.isBlank() && codebergToken.isBlank()
}

/**
 * Формирует заголовки авторизации строго по хосту и только для HTTPS-запросов,
 * чтобы токен одного сервиса никогда не передавался на сторонние домены или при редиректах.
 */
object GitHostAuthHelper {

    private val GITHUB_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "raw.githubusercontent.com"
    )
    private val GITLAB_HOSTS = setOf("gitlab.com")
    private val CODEBERG_HOSTS = setOf("codeberg.org")

    fun authHeadersForUrl(url: String?, tokens: GitHostAuthTokens): Map<String, String> {
        if (url.isNullOrBlank() || tokens.isEmpty()) return emptyMap()
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return emptyMap()

        val withoutScheme = trimmed.substring(8)
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || '@' in authority) return emptyMap()
        val host = authority.substringBefore(':').lowercase().trimEnd('.')

        return when {
            host in GITHUB_HOSTS && tokens.githubToken.isNotBlank() ->
                mapOf("Authorization" to "Bearer ${tokens.githubToken.trim()}")
            host in GITLAB_HOSTS && tokens.gitlabToken.isNotBlank() ->
                mapOf("PRIVATE-TOKEN" to tokens.gitlabToken.trim())
            host in CODEBERG_HOSTS && tokens.codebergToken.isNotBlank() ->
                mapOf("Authorization" to "token ${tokens.codebergToken.trim()}")
            else -> emptyMap()
        }
    }
}
