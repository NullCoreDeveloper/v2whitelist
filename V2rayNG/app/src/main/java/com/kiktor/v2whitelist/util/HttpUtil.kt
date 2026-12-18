package com.kiktor.v2whitelist.util

import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.LOOPBACK
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthHelper
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthTokens
import com.kiktor.v2whitelist.core.subscription.network.HwidException
import com.kiktor.v2whitelist.core.subscription.network.HwidResponseError
import com.kiktor.v2whitelist.core.subscription.network.HwidSupport
import com.kiktor.v2whitelist.core.subscription.network.NetworkSecurityGuard
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.util.Utils.encode
import com.kiktor.v2whitelist.util.Utils.urlDecode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MalformedURLException
import java.net.Proxy
import java.net.URI
import java.net.URL

object HttpUtil {

    /**
     * Converts the domain part of a URL string to its IDN (Punycode, ASCII Compatible Encoding) format.
     *
     * For example, a URL like "https://例子.中国/path" will be converted to "https://xn--fsqu00a.xn--fiqs8s/path".
     *
     * @param str The URL string to convert (can contain non-ASCII characters in the domain).
     * @return The URL string with the domain part converted to ASCII-compatible (Punycode) format.
     */
    fun toIdnUrl(str: String): String {
        val url = URL(str)
        val host = url.host
        val asciiHost = IDN.toASCII(url.host, IDN.ALLOW_UNASSIGNED)
        if (host != asciiHost) {
            return str.replace(host, asciiHost)
        } else {
            return str
        }
    }

    /**
     * Converts a Unicode domain name to its IDN (Punycode, ASCII Compatible Encoding) format.
     * If the input is an IP address or already an ASCII domain, returns the original string.
     *
     * @param domain The domain string to convert (can include non-ASCII internationalized characters).
     * @return The domain in ASCII-compatible (Punycode) format, or the original string if input is an IP or already ASCII.
     */
    fun toIdnDomain(domain: String): String {
        // Return as is if it's a pure IP address (IPv4 or IPv6)
        if (Utils.isPureIpAddress(domain)) {
            return domain
        }

        // Return as is if already ASCII (English domain or already punycode)
        if (domain.all { it.code < 128 }) {
            return domain
        }

        // Otherwise, convert to ASCII using IDN
        return IDN.toASCII(domain, IDN.ALLOW_UNASSIGNED)
    }

    /**
     * Resolves a hostname to an IP address, returns original input if it's already an IP
     *
     * @param host The hostname or IP address to resolve
     * @param ipv6Preferred Whether to prefer IPv6 addresses, defaults to false
     * @return The resolved IP address or the original input (if it's already an IP or resolution fails)
     */
    fun resolveHostToIP(host: String, ipv6Preferred: Boolean = false): List<String>? {
        try {
            // If it's already an IP address, return it as a list
            if (Utils.isPureIpAddress(host)) {
                return null
            }

            // Get all IP addresses
            val addresses = InetAddress.getAllByName(host)
            if (addresses.isEmpty()) {
                return null
            }

            // Sort addresses based on preference
            val sortedAddresses = if (ipv6Preferred) {
                addresses.sortedWith(compareByDescending { it is Inet6Address })
            } else {
                addresses.sortedWith(compareBy { it is Inet6Address })
            }

            val ipList = sortedAddresses.mapNotNull { it.hostAddress }

            Log.i(AppConfig.TAG, "Resolved IPs for $host: ${ipList.joinToString()}")

            return ipList
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to resolve host to IP", e)
            return null
        }
    }


    fun isLocalOrRestrictedAddress(address: InetAddress): Boolean =
        address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress

    @Throws(IOException::class)
    fun readStreamLimited(
        input: InputStream,
        maxBytes: Long = NetworkSecurityGuard.MAX_RESPONSE_BYTES
    ): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response exceeds size limit ($maxBytes bytes)")
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /**
     * Retrieves the content of a URL as a string.
     *
     * @param url The URL to fetch content from.
     * @param timeout The timeout value in milliseconds.
     * @param httpPort The HTTP port to use.
     * @return The content of the URL as a string.
     */
    fun getUrlContent(url: String, timeout: Int, httpPort: Int = 0): String? {
        val conn = createProxyConnection(url, httpPort, timeout, timeout) ?: return null
        try {
            return conn.inputStream.use { readStreamLimited(it) }
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }
        return null
    }

    /**
     * Retrieves the content of a URL as a string with a custom User-Agent header.
     */
    @Throws(IOException::class)
    fun getUrlContentWithUserAgent(
        url: String?,
        userAgent: String?,
        timeout: Int = 15000,
        httpPort: Int = 0,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        return fetchUrlWithRedirects(
            url = url,
            userAgent = userAgent,
            timeout = timeout,
            proxyPort = httpPort,
            proxyType = Proxy.Type.HTTP,
            allowCustomUserAgent = true,
            extraHeaders = extraHeaders
        )
    }

    /**
     * Creates an HttpURLConnection object connected through a proxy.
     *
     * @param urlStr The target URL address.
     * @param port The port of the proxy server.
     * @param connectTimeout The connection timeout in milliseconds (default is 15000 ms).
     * @param readTimeout The read timeout in milliseconds (default is 15000 ms).
     * @param needStream Whether the connection needs to support streaming.
     * @param proxyType The type of proxy to use (HTTP or SOCKS). Default is HTTP.
     * @return Returns a configured HttpURLConnection object, or null if it fails.
     */
    fun createProxyConnection(
        urlStr: String,
        port: Int,
        connectTimeout: Int = 15000,
        readTimeout: Int = 15000,
        needStream: Boolean = false,
        proxyType: Proxy.Type = Proxy.Type.HTTP
    ): HttpURLConnection? {

        var conn: HttpURLConnection? = null
        try {
            val validated = NetworkSecurityGuard.validateExternalUrlString(urlStr, allowHttp = true)
                ?: throw SecurityException("Blocked or invalid external URL")
            val url = URL(validated)

            // При прямом подключении защищаемся от DNS Rebinding на локальные/служебные IP
            if (port == 0 && !NetworkSecurityGuard.isBlockedHost(url.host)) {
                val resolved = InetAddress.getAllByName(url.host)
                if (resolved.isEmpty() || resolved.any(::isLocalOrRestrictedAddress)) {
                    throw SecurityException("Host resolved to a local or restricted address")
                }
            }

            // Create a connection
            conn = if (port == 0) {
                url.openConnection()
            } else {
                url.openConnection(
                    Proxy(
                        proxyType,
                        InetSocketAddress(LOOPBACK, port)
                    )
                )
            } as HttpURLConnection

            // Set connection and read timeouts
            conn.connectTimeout = connectTimeout
            conn.readTimeout = readTimeout
            if (!needStream) {
                // Set request headers
                conn.setRequestProperty("Connection", "close")
                // Disable automatic redirects
                conn.instanceFollowRedirects = false
                // Disable caching
                conn.useCaches = false
            }

            //Add Basic Authorization for URL
            url.userInfo?.let {
                conn.setRequestProperty(
                    "Authorization",
                    "Basic ${encode(urlDecode(it))}"
                )
            }

            //Add Proxy Authorization if port > 0
            if (port > 0) {
                val socksUser = com.kiktor.v2whitelist.handler.SettingsManager.getSocksUser()
                val socksPass = com.kiktor.v2whitelist.handler.SettingsManager.getSocksPass()
                if (socksUser.isNotEmpty() && socksPass.isNotEmpty()) {
                    com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.install(
                        userProvider = { com.kiktor.v2whitelist.handler.SettingsManager.getSocksUser() },
                        passProvider = { com.kiktor.v2whitelist.handler.SettingsManager.getSocksPass() },
                        allowedPortsProvider = {
                            setOf(
                                com.kiktor.v2whitelist.handler.SettingsManager.getSocksPort(),
                                com.kiktor.v2whitelist.handler.SettingsManager.getHttpPort(),
                                port
                            )
                        }
                    )
                    if (proxyType == Proxy.Type.HTTP) {
                        conn.setRequestProperty(
                            "Proxy-Authorization",
                            "Basic ${encode("$socksUser:$socksPass")}"
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to create proxy connection", e)
            // If an exception occurs, close the connection and return null
            conn?.disconnect()
            return null
        }
        return conn
    }

    /**
     * Загружает содержимое URL через SOCKS5 прокси.
     * Используется для обновления подписок когда VPN активен.
     *
     * @param url URL для загрузки.
     * @param userAgent User-Agent заголовок.
     * @param timeout Таймаут в миллисекундах.
     * @param socksPort Порт SOCKS5 прокси (обычно 10808).
     */
    @Throws(IOException::class)
    fun getUrlContentViaSocks(
        url: String?,
        userAgent: String?,
        timeout: Int = 10000,
        socksPort: Int,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        return fetchUrlWithRedirects(
            url = url,
            userAgent = userAgent,
            timeout = timeout,
            proxyPort = socksPort,
            proxyType = Proxy.Type.SOCKS,
            allowCustomUserAgent = false,
            extraHeaders = extraHeaders
        )
    }

    fun getGitHostAuthTokens(): GitHostAuthTokens = GitHostAuthTokens(
        githubToken = MmkvManager.decodeSettingsString(AppConfig.PREF_TOKEN_GITHUB).orEmpty(),
        gitlabToken = MmkvManager.decodeSettingsString(AppConfig.PREF_TOKEN_GITLAB).orEmpty(),
        codebergToken = MmkvManager.decodeSettingsString(AppConfig.PREF_TOKEN_CODEBERG).orEmpty()
    )

    fun openStreamWithSafeRedirects(
        urlStr: String,
        port: Int,
        connectTimeout: Int = 20000,
        readTimeout: Int = 120000
    ): HttpURLConnection? {
        var current = NetworkSecurityGuard.validateExternalUrlString(urlStr, allowHttp = false) ?: return null
        val tokens = getGitHostAuthTokens()

        repeat(NetworkSecurityGuard.MAX_REDIRECTS + 1) {
            val conn = createProxyConnection(
                urlStr = current,
                port = port,
                connectTimeout = connectTimeout,
                readTimeout = readTimeout,
                needStream = false
            ) ?: return null
            conn.setRequestProperty("User-Agent", "v2whitelist-android")
            if (runCatching { URI(current).userInfo }.getOrNull().isNullOrBlank()) {
                GitHostAuthHelper.authHeadersForUrl(current, tokens).forEach { (k, v) ->
                    conn.setRequestProperty(k, v)
                }
            }
            conn.connect()
            val code = conn.responseCode
            if (code in 300..399) {
                val location = resolveLocation(conn)
                conn.disconnect()
                current = try {
                    NetworkSecurityGuard.validateRedirectString(current, location, allowHttp = false)
                } catch (_: IllegalArgumentException) {
                    return null
                }
            } else {
                return conn
            }
        }
        return null
    }

    @Throws(IOException::class)
    private fun fetchUrlWithRedirects(
        url: String?,
        userAgent: String?,
        timeout: Int,
        proxyPort: Int,
        proxyType: Proxy.Type,
        allowCustomUserAgent: Boolean,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        var current = NetworkSecurityGuard.validateExternalUrlString(url, allowHttp = true)
            ?: throw IOException("Invalid or blocked URL")
        val gitTokens = getGitHostAuthTokens()

        repeat(NetworkSecurityGuard.MAX_REDIRECTS + 1) {
            val conn = createProxyConnection(
                urlStr = current,
                port = proxyPort,
                connectTimeout = timeout,
                readTimeout = timeout,
                proxyType = proxyType
            ) ?: throw IOException("Unable to create proxy connection")

            val customUserAgent = if (allowCustomUserAgent) {
                MmkvManager.decodeSettingsString("pref_custom_user_agent", "")
            } else {
                null
            }
            val finalUserAgent = when {
                !customUserAgent.isNullOrBlank() -> customUserAgent
                !userAgent.isNullOrBlank() -> userAgent
                else -> "v2rayNG/${BuildConfig.VERSION_NAME}"
            }
            conn.setRequestProperty("User-agent", finalUserAgent)
            extraHeaders.forEach { (k, v) ->
                conn.setRequestProperty(k, v)
            }
            if (runCatching { URI(current).userInfo }.getOrNull().isNullOrBlank()) {
                GitHostAuthHelper.authHeadersForUrl(current, gitTokens).forEach { (k, v) ->
                    conn.setRequestProperty(k, v)
                }
            }
            conn.connect()

            val responseCode = conn.responseCode
            val hwidHeaders = buildMap {
                conn.getHeaderField(HwidSupport.HEADER_RESP_MAX_DEVICES)?.let {
                    put(HwidSupport.HEADER_RESP_MAX_DEVICES, it)
                }
                conn.getHeaderField(HwidSupport.HEADER_RESP_NOT_SUPPORTED)?.let {
                    put(HwidSupport.HEADER_RESP_NOT_SUPPORTED, it)
                }
            }
            val hwidErr = HwidSupport.detectResponseError(hwidHeaders)
            if (hwidErr != null) {
                conn.disconnect()
                throw HwidException(hwidErr, hwidErr.name)
            }
            when (responseCode) {
                in 300..399 -> {
                    val location = resolveLocation(conn)
                    conn.disconnect()
                    current = try {
                        NetworkSecurityGuard.validateRedirectString(current, location, allowHttp = true)
                    } catch (e: IllegalArgumentException) {
                        throw IOException(e.message ?: "Unsafe redirect blocked", e)
                    }
                }

                in 400..599 -> {
                    val errMsg = conn.responseMessage?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                    conn.disconnect()
                    throw IOException("HTTP $responseCode$errMsg")
                }

                else -> try {
                    val contentLen = conn.contentLengthLong
                    if (contentLen > NetworkSecurityGuard.MAX_RESPONSE_BYTES) {
                        throw IOException("Response exceeds size limit")
                    }
                    return conn.inputStream.use { readStreamLimited(it) }
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw IOException("Too many redirects")
    }

    // Returns absolute URL string location header sets
    fun resolveLocation(conn: HttpURLConnection): String? {
        val raw = conn.getHeaderField("Location")?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        // Try check url is relative or absolute
        return try {
            val locUri = URI(raw)
            val baseUri = conn.url.toURI()
            val resolved = if (locUri.isAbsolute) locUri else baseUri.resolve(locUri)
            resolved.toURL().toString()
        } catch (_: Exception) {
            // Fallback: url resolver, also should handles //host/...
            try {
                URL(raw).toString() // absolute with protocol
            } catch (_: MalformedURLException) {
                try {
                    URL(conn.url, raw).toString()
                } catch (_: MalformedURLException) {
                    null
                }
            }
        }
    }
}

