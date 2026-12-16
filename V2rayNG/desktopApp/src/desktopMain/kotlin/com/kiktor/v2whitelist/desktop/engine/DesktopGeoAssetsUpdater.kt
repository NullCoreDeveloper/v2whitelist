package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthPolicy
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthHelper
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthTokens
import com.kiktor.v2whitelist.core.subscription.network.NetworkSecurityGuard
import java.io.File
import java.io.FileOutputStream
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale

data class GeoAssetsUpdateResult(
    val success: Boolean,
    val message: String,
    val updatedFiles: List<String> = emptyList(),
    val updatedAtMs: Long? = null
)

/**
 * Автоматическое и ручное обновление гео-баз (geosite.dat, geoip.dat) на Desktop
 * без прав администратора (сохранение в [DesktopBinaryResolver.getUserAssetsDir]).
 */
object DesktopGeoAssetsUpdater {

    const val MIN_VALID_GEO_SIZE_BYTES = 100_000L
    const val MAX_GEO_FILE_BYTES = 256L * 1024 * 1024
    const val DEFAULT_GEO_SOURCE = "runetfreedom/russia-v2ray-rules-dat"
    val GEO_SOURCES = listOf(
        "runetfreedom/russia-v2ray-rules-dat",
        "Loyalsoldier/v2ray-rules-dat",
        "Chocolate4U/Iran-v2ray-rules"
    )
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val GEO_FILE_NAMES = listOf("geosite.dat", "geoip.dat")

    fun normalizeSource(source: String?): String {
        val candidate = source?.trim().orEmpty()
        return if (candidate in GEO_SOURCES) candidate else DEFAULT_GEO_SOURCE
    }

    fun buildDownloadUrl(source: String?, fileName: String): String {
        return "https://github.com/${normalizeSource(source)}/releases/latest/download/$fileName"
    }

    fun isUpdateDue(intervalDays: Int, lastUpdatedMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (intervalDays <= 0) return false
        if (lastUpdatedMs <= 0L) return true
        val intervalMs = intervalDays.toLong() * 24L * 60L * 60L * 1000L
        return (nowMs - lastUpdatedMs) >= intervalMs
    }

    fun getEffectiveLastUpdatedMillis(storedTimestampMs: Long): Long {
        val dir = DesktopBinaryResolver.findAssetDirectory()
        val geositeMod = dir?.let { File(it, "geosite.dat").takeIf { f -> f.exists() }?.lastModified() } ?: 0L
        val geoipMod = dir?.let { File(it, "geoip.dat").takeIf { f -> f.exists() }?.lastModified() } ?: 0L
        return maxOf(storedTimestampMs, geositeMod, geoipMod)
    }

    fun isValidGeoFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < MIN_VALID_GEO_SIZE_BYTES) {
            return false
        }
        val header = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(128)
                val read = input.read(buf)
                if (read <= 0) "" else String(buf, 0, read, Charsets.UTF_8).trimStart().lowercase()
            }
        }.getOrDefault("")
        return !(header.startsWith("<!doctype") || header.startsWith("<html"))
    }

    fun updateNow(
        httpProxyPort: Int? = null,
        proxyUser: String? = null,
        proxyPass: String? = null,
        source: String = DEFAULT_GEO_SOURCE,
        gitTokens: GitHostAuthTokens = GitHostAuthTokens(),
        routePolicy: com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy =
            com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.AUTO
    ): GeoAssetsUpdateResult {
        val targetDir = DesktopBinaryResolver.getUserAssetsDir()
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            return GeoAssetsUpdateResult(
                success = false,
                message = "Не удалось создать папку ${targetDir.absolutePath}"
            )
        }

        val effectiveSource = normalizeSource(source)
        val hasProxy = httpProxyPort != null && httpProxyPort > 0
        val portsToTry: List<Int?> = when (routePolicy) {
            com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY ->
                if (hasProxy) listOf(httpProxyPort) else emptyList()
            com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.DIRECT_ONLY ->
                listOf(null)
            com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.AUTO ->
                buildList {
                    if (hasProxy) add(httpProxyPort)
                    add(null)
                }
        }
        if (portsToTry.isEmpty()) {
            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.GEO_ASSETS,
                hostOrUrl = "github.com/$effectiveSource",
                route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.BLOCKED,
                status = com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.BLOCKED_BY_POLICY,
                detail = "VPN_ONLY without active VPN"
            )
            return GeoAssetsUpdateResult(
                success = false,
                message = "Заблокировано Контролем сети: требуется активный VPN"
            )
        }

        val updated = mutableListOf<String>()
        val failed = mutableListOf<String>()

        for (fileName in GEO_FILE_NAMES) {
            val url = buildDownloadUrl(effectiveSource, fileName)
            var downloaded = false
            for (proxyPort in portsToTry) {
                val ok = downloadSingleFile(url, File(targetDir, fileName), proxyPort, proxyUser, proxyPass, gitTokens)
                com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                    module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.GEO_ASSETS,
                    hostOrUrl = url,
                    route = if (proxyPort != null && proxyPort > 0) {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.VPN
                    } else {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.DIRECT
                    },
                    status = if (ok) {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
                    } else {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
                    },
                    detail = fileName
                )
                if (ok) {
                    downloaded = true
                    break
                }
            }
            if (downloaded) {
                updated.add(fileName)
            } else {
                failed.add(fileName)
            }
        }

        return if (failed.isEmpty()) {
            val now = System.currentTimeMillis()
            GeekModeLogger.log("GeoAssets", "Базы geoip.dat и geosite.dat ($effectiveSource) успешно обновлены в ${targetDir.absolutePath}")
            GeoAssetsUpdateResult(
                success = true,
                message = "Базы geoip.dat и geosite.dat обновлены",
                updatedFiles = updated,
                updatedAtMs = now
            )
        } else {
            GeekModeLogger.log("GeoAssets", "Ошибка обновления гео-баз ($effectiveSource): не удалось скачать ${failed.joinToString(", ")}")
            GeoAssetsUpdateResult(
                success = false,
                message = "Не удалось скачать: ${failed.joinToString(", ")}",
                updatedFiles = updated
            )
        }
    }

    private fun downloadSingleFile(
        url: String,
        target: File,
        httpProxyPort: Int?,
        proxyUser: String?,
        proxyPass: String?,
        gitTokens: GitHostAuthTokens = GitHostAuthTokens()
    ): Boolean {
        val tempFile = File(target.parentFile, "${target.name}.tmp")
        return try {
            val builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER)
            if (httpProxyPort != null && httpProxyPort > 0) {
                builder.proxy(ProxySelector.of(InetSocketAddress("127.0.0.1", httpProxyPort)))
                if (!proxyUser.isNullOrEmpty() && !proxyPass.isNullOrEmpty()) {
                    builder.authenticator(object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication? {
                            val allowed = requestorType == RequestorType.PROXY && LoopbackProxyAuthPolicy.shouldAuthenticate(
                                protocol = requestingProtocol,
                                host = requestingHost,
                                siteIsLoopback = requestingSite?.isLoopbackAddress == true,
                                port = requestingPort,
                                allowedPorts = setOf(httpProxyPort)
                            )
                            return if (allowed) PasswordAuthentication(proxyUser, proxyPass.toCharArray()) else null
                        }
                    })
                }
            }
            val client = builder.build()
            val response = sendWithSafeRedirects(
                client = client,
                url = url,
                gitTokens = gitTokens,
                timeout = Duration.ofSeconds(180),
                bodyHandler = HttpResponse.BodyHandlers.ofInputStream()
            ) ?: return false

            val expectedHash = fetchExpectedSha256(client, "$url.sha256sum", target.name, gitTokens)
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L

            response.body().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        totalBytes += read
                        if (totalBytes > MAX_GEO_FILE_BYTES) {
                            tempFile.delete()
                            GeekModeLogger.log("GeoAssets", "Файл ${target.name} превышает лимит $MAX_GEO_FILE_BYTES байт")
                            return false
                        }
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                }
            }

            if (!isValidGeoFile(tempFile)) {
                tempFile.delete()
                return false
            }

            if (expectedHash != null) {
                val actualHash = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                    tempFile.delete()
                    GeekModeLogger.log("GeoAssets", "Несовпадение SHA-256 для ${target.name}")
                    return false
                }
            }

            if (target.exists() && !target.delete()) {
                // В Windows существующий файл мог быть открыт только на запись или заблокирован
                val backup = File(target.parentFile, "${target.name}.bak")
                backup.delete()
                target.renameTo(backup)
            }
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                tempFile.delete()
            }
            true
        } catch (e: Exception) {
            GeekModeLogger.log("GeoAssets", "Ошибка скачивания ${target.name} (proxy=${httpProxyPort ?: "direct"}): ${e.message}")
            runCatching { tempFile.delete() }
            false
        }
    }

    private fun <T> sendWithSafeRedirects(
        client: HttpClient,
        url: String,
        gitTokens: GitHostAuthTokens,
        timeout: Duration,
        bodyHandler: HttpResponse.BodyHandler<T>
    ): HttpResponse<T>? {
        var currentUrl = NetworkSecurityGuard.validateExternalUrl(url, allowHttp = false) ?: return null
        repeat(NetworkSecurityGuard.MAX_REDIRECTS + 1) {
            val reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(currentUrl.toString()))
                .timeout(timeout)
                .header("User-Agent", "v2whitelist-desktop")
            GitHostAuthHelper.authHeadersForUrl(currentUrl.toString(), gitTokens).forEach { (k, v) ->
                reqBuilder.header(k, v)
            }
            val resp = client.send(reqBuilder.GET().build(), bodyHandler)
            val code = resp.statusCode()
            if (code in setOf(301, 302, 303, 307, 308)) {
                val body = resp.body()
                if (body is java.io.Closeable) runCatching { body.close() }
                val location = resp.headers().firstValue("Location").orElse(null)
                currentUrl = NetworkSecurityGuard.validateRedirect(currentUrl, location, allowHttp = false)
                return@repeat
            }
            if (code !in 200..299) {
                val body = resp.body()
                if (body is java.io.Closeable) runCatching { body.close() }
                return null
            }
            return resp
        }
        return null
    }

    private fun fetchExpectedSha256(
        client: HttpClient,
        shaUrl: String,
        fileName: String,
        gitTokens: GitHostAuthTokens = GitHostAuthTokens()
    ): String? {
        return runCatching {
            val resp = sendWithSafeRedirects(
                client = client,
                url = shaUrl,
                gitTokens = gitTokens,
                timeout = Duration.ofSeconds(25),
                bodyHandler = HttpResponse.BodyHandlers.ofString()
            ) ?: return@runCatching null
            for (line in resp.body().lines()) {
                val parts = line.trim().split(Regex("\\s+"), limit = 2)
                if (parts.size == 2 && SHA256_REGEX.matches(parts[0])) {
                    val entry = parts[1].trim().removePrefix("*").substringAfterLast('/')
                    if (entry == fileName) return@runCatching parts[0].lowercase()
                }
            }
            null
        }.getOrNull()
    }
}
