package com.kiktor.v2whitelist.core.config.xray

import com.kiktor.v2whitelist.core.config.UniversalConfigParser
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.ProfileItem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

data class XrayGeneratorOptions(
    val socksPort: Int = 10808,
    val httpPort: Int = 10809,
    val listenAddress: String = "127.0.0.1",
    val enableHttpInbound: Boolean = true,
    val logLevel: String = "warning",
    val allowInsecureDefault: Boolean = false,
    val dnsServers: List<String> = listOf("1.1.1.1", "8.8.8.8"),
    val bypassPrivateIps: Boolean = true,
    val scenario: com.kiktor.v2whitelist.core.model.AppScenario = com.kiktor.v2whitelist.core.model.AppScenario.AUTO,
    val customDirectDomains: List<String> = emptyList(),
    val customDirectIps: List<String> = emptyList(),
    val customProxyDomains: List<String> = emptyList(),
    val domainWhitelistMode: Boolean = false,
    val upstreamProxyHost: String? = null,
    val upstreamProxyPort: Int? = null,
    val upstreamProxyType: String? = null,
    val customEndpointUrl: String? = null,
    val bypassRussianServices: Boolean = true,
    val sniffingEnabled: Boolean = true,
    val routeOnly: Boolean = false,
    val muxEnabled: Boolean = false,
    val muxConcurrency: Int = 8,
    val muxXudpConcurrency: Int = 8,
    val socksUsername: String? = null,
    val socksPassword: String? = null,
    val remoteDns: String? = null,
    val internalDns: String? = null,
    val dnsHosts: String? = null,
    val preferIpv6: Boolean = false,
    val fragmentEnabled: Boolean = false,
    val fragmentPackets: String = "tlshello",
    val fragmentLength: String = "50-100",
    val fragmentInterval: String = "10-20",
    // Имя физического адаптера: исходящие сокеты Xray привязываются к нему (IP_UNICAST_IF),
    // чтобы трафик ядра не заворачивался обратно в TUN (петля маршрутизации).
    val bindInterface: String? = null,
    val useFakeDns: Boolean = false,
    val interceptDnsPort53: Boolean = false,
    val multiTunnelEnabled: Boolean = false,
    val apiPort: Int? = null
)

object XrayConfigGenerator {

    private val BYPASS_RU_DOMAINS = listOf(
        "geosite:category-ru",
        "geosite:category-gov-ru",
        "domain:ru",
        "domain:su",
        "domain:xn--p1ai",
        "domain:gosuslugi.ru",
        "domain:sber.ru",
        "domain:sberbank.ru",
        "domain:tbank.ru",
        "domain:tinkoff.ru",
        "domain:ozon.ru",
        "domain:wildberries.ru",
        "domain:wb.ru",
        "domain:avito.ru",
        "domain:yandex.ru",
        "domain:ya.ru",
        "domain:vk.com",
        "domain:mail.ru"
    )

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        encodeDefaults = false
        prettyPrint = true
        isLenient = true
        ignoreUnknownKeys = true
    }

    /**
     * Builds an XrayConfig object from a ProfileItem and options.
     */
    fun buildConfig(profile: ProfileItem, options: XrayGeneratorOptions = XrayGeneratorOptions()): XrayConfig {
        val inbounds = mutableListOf<XrayInbound>()

        // Mixed inbound (поддерживает одновременно SOCKS5 и HTTP-прокси для браузеров и расширений)
        val socksSettings = if (!options.socksUsername.isNullOrBlank() && !options.socksPassword.isNullOrBlank()) {
            InboundSettings(
                auth = "password",
                udp = true,
                accounts = listOf(SocksAccount(user = options.socksUsername, pass = options.socksPassword))
            )
        } else {
            InboundSettings(auth = "noauth", udp = true)
        }

        val socksDestOverrides = if (options.useFakeDns) {
            listOf("http", "tls", "quic", "fakedns")
        } else {
            listOf("http", "tls", "quic")
        }
        inbounds.add(
            XrayInbound(
                tag = "socks-in",
                port = options.socksPort,
                protocol = "mixed",
                listen = options.listenAddress,
                settings = socksSettings,
                sniffing = if (options.sniffingEnabled) {
                    InboundSniffing(enabled = true, destOverride = socksDestOverrides, routeOnly = options.routeOnly)
                } else null
            )
        )

        // HTTP / Mixed inbound на дополнительном порту
        if (options.enableHttpInbound && options.httpPort > 0) {
            val httpSettings = if (!options.socksUsername.isNullOrBlank() && !options.socksPassword.isNullOrBlank()) {
                InboundSettings(
                    auth = "password",
                    udp = false,
                    accounts = listOf(SocksAccount(user = options.socksUsername, pass = options.socksPassword))
                )
            } else {
                null
            }
            inbounds.add(
                XrayInbound(
                    tag = "http-in",
                    port = options.httpPort,
                    protocol = "mixed",
                    listen = options.listenAddress,
                    settings = httpSettings,
                    sniffing = if (options.sniffingEnabled) {
                        InboundSniffing(enabled = true, destOverride = listOf("http", "tls", "quic"), routeOnly = options.routeOnly)
                    } else null
                )
            )
        }

        // Outbounds: [proxy, direct, block] (+ optional custom endpoint chain, + optional upstream proxy)
        val rawProxyOutbound = buildProxyOutbound(profile, options)
        val endpointProfile = if (!options.customEndpointUrl.isNullOrBlank()) {
            UniversalConfigParser.parse(options.customEndpointUrl)
        } else null

        val isMultiTunnel = options.multiTunnelEnabled
        val outbounds = mutableListOf<XrayOutbound>()

        val isTlsOrReality = profile.security?.lowercase().let { it == "tls" || it == "reality" }
        val perProfileFrag = profile.fragmentEnabled == true
        val useFragment = (options.fragmentEnabled || perProfileFrag) && isTlsOrReality
        val fragmentTag = "fragment"
        val hasUpstream = !options.upstreamProxyHost.isNullOrBlank() && (options.upstreamProxyPort ?: 0) > 0
        val upstreamTag = "upstream-proxy"

        if (endpointProfile != null) {
            val nextHopTag = when {
                useFragment -> fragmentTag
                hasUpstream -> upstreamTag
                else -> null
            }
            val transitTag = if (isMultiTunnel) "transit-0" else "proxy1"
            val chainTag = if (isMultiTunnel) "chain-0" else "proxy"
            val (endpointOutbound, sanitizedSmartOutbound) = buildChainedPair(
                rawTransitOutbound = rawProxyOutbound,
                endpointProfile = endpointProfile,
                transitTag = transitTag,
                chainTag = chainTag,
                nextHopTag = nextHopTag,
                options = options
            )
            outbounds.add(endpointOutbound)
            outbounds.add(sanitizedSmartOutbound)
            if (hasUpstream) {
                val upProto = if (options.upstreamProxyType?.equals("http", ignoreCase = true) == true) "http" else "socks"
                outbounds.add(
                    XrayOutbound(
                        tag = upstreamTag,
                        protocol = upProto,
                        settings = OutboundSettings(
                            servers = listOf(ServerEntry(address = options.upstreamProxyHost.orEmpty(), port = options.upstreamProxyPort ?: 0))
                        )
                    )
                )
            }
        } else {
            val nextHopTag = when {
                useFragment -> fragmentTag
                hasUpstream -> upstreamTag
                else -> null
            }
            val taggedProxy = if (isMultiTunnel) rawProxyOutbound.copy(tag = "chain-0") else rawProxyOutbound
            val proxyOutbound = if (nextHopTag != null) {
                val currentStream = taggedProxy.streamSettings ?: XrayStreamSettings()
                val chainedStream = currentStream.copy(
                    sockopt = (currentStream.sockopt ?: SockoptSettings()).copy(dialerProxy = nextHopTag)
                )
                taggedProxy.copy(
                    streamSettings = chainedStream
                )
            } else {
                taggedProxy
            }
            outbounds.add(proxyOutbound)
            if (hasUpstream) {
                val upProto = if (options.upstreamProxyType?.equals("http", ignoreCase = true) == true) "http" else "socks"
                outbounds.add(
                    XrayOutbound(
                        tag = upstreamTag,
                        protocol = upProto,
                        settings = OutboundSettings(
                            servers = listOf(ServerEntry(address = options.upstreamProxyHost.orEmpty(), port = options.upstreamProxyPort ?: 0))
                        )
                    )
                )
            }
        }

        if (useFragment) {
            var packets = when {
                perProfileFrag && !profile.fragmentPackets.isNullOrBlank() -> profile.fragmentPackets!!
                else -> options.fragmentPackets.ifBlank { "tlshello" }
            }
            val length = when {
                perProfileFrag && !profile.fragmentLength.isNullOrBlank() -> profile.fragmentLength!!
                else -> options.fragmentLength.ifBlank { "50-100" }
            }
            val interval = when {
                perProfileFrag && !profile.fragmentInterval.isNullOrBlank() -> profile.fragmentInterval!!
                else -> options.fragmentInterval.ifBlank { "10-20" }
            }

            if (profile.security?.lowercase() == "reality" && packets == "tlshello") {
                packets = "1-3"
            } else if (profile.security?.lowercase() == "tls" && packets != "tlshello" && !perProfileFrag) {
                packets = "tlshello"
            }
            val fragmentOutbound = XrayOutbound(
                tag = fragmentTag,
                protocol = "freedom",
                settings = OutboundSettings(
                    domainStrategy = "AsIs",
                    fragment = FragmentSettings(
                        packets = packets,
                        length = length,
                        interval = interval
                    )
                ),
                streamSettings = XrayStreamSettings(
                    sockopt = SockoptSettings(
                        dialerProxy = if (hasUpstream) upstreamTag else null
                    )
                )
            )
            outbounds.add(fragmentOutbound)
        }

        val directOutbound = XrayOutbound(
            tag = "direct",
            protocol = "freedom",
            streamSettings = XrayStreamSettings(
                sockopt = SockoptSettings(domainStrategy = "UseIP")
            )
        )
        val blockOutbound = XrayOutbound(
            tag = "block",
            protocol = "blackhole",
            settings = OutboundSettings(response = BlackholeResponse("http"))
        )

        outbounds.add(directOutbound)
        outbounds.add(blockOutbound)
        if (options.interceptDnsPort53) {
            outbounds.add(XrayOutbound(tag = "dns-out", protocol = "dns"))
        }

        if (!options.bindInterface.isNullOrBlank()) {
            for (i in outbounds.indices) {
                val ob = outbounds[i]
                if (ob.protocol == "blackhole" || ob.protocol == "dns") continue
                val ss = ob.streamSettings ?: XrayStreamSettings()
                val sk = (ss.sockopt ?: SockoptSettings()).copy(bindInterface = options.bindInterface)
                outbounds[i] = ob.copy(streamSettings = ss.copy(sockopt = sk))
            }
        }

        val apiPort = options.apiPort?.takeIf { isMultiTunnel && it > 0 }
        val apiConfig = if (apiPort != null) {
            inbounds.add(
                XrayInbound(
                    tag = "api",
                    port = apiPort,
                    protocol = "dokodemo-door",
                    listen = "127.0.0.1",
                    settings = InboundSettings(address = "127.0.0.1")
                )
            )
            XrayApiConfig(
                tag = "api",
                services = listOf("HandlerService", "RoutingService")
            )
        } else null

        // Routing rules
        val rules = mutableListOf<XrayRule>()
        if (apiConfig != null) {
            rules.add(
                XrayRule(
                    inboundTag = listOf("api"),
                    outboundTag = "api"
                )
            )
        }

        val internalDnsRaw = options.internalDns?.trim()?.takeIf { it.isNotEmpty() }
        val remoteDnsRaw = options.remoteDns?.trim()?.takeIf { it.isNotEmpty() }
        val ruDnsAddress = internalDnsRaw ?: "77.88.8.8"
        val ruDnsIp = extractIpLiteral(ruDnsAddress)

        if (options.interceptDnsPort53) {
            // Перехват DNS-запросов, приходящих из TUN (socks-in), в встроенный модуль dns-out.
            // Указание inboundTag предотвращает зацикливание собственных запросов модуля dns.
            rules.add(
                XrayRule(
                    outboundTag = "dns-out",
                    inboundTag = listOf("socks-in"),
                    port = "53"
                )
            )
            if (ruDnsIp != null && (options.bypassRussianServices || internalDnsRaw != null)) {
                rules.add(
                    XrayRule(
                        outboundTag = "direct",
                        ip = listOf(ruDnsIp),
                        port = "53"
                    )
                )
            }
        }

        // Direct for private IPs
        if (options.bypassPrivateIps) {
            rules.add(
                XrayRule(
                    outboundTag = "direct",
                    ip = listOf("geoip:private")
                )
            )
        }

        fun isIpOrCidrRule(entry: String): Boolean {
            if (entry.startsWith("geoip:", ignoreCase = true)) return true
            val host = entry.substringBefore('/')
            val parts = host.split('.')
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) return true
            return host.contains(':') && !host.startsWith("domain:", ignoreCase = true) &&
                !host.startsWith("geosite:", ignoreCase = true) &&
                !host.startsWith("full:", ignoreCase = true) &&
                !host.startsWith("keyword:", ignoreCase = true) &&
                !host.startsWith("regexp:", ignoreCase = true)
        }

        fun formatDomainRule(entry: String): String {
            return if (entry.startsWith("domain:") || entry.startsWith("geosite:") || entry.startsWith("full:") || entry.startsWith("keyword:") || entry.startsWith("regexp:")) {
                entry
            } else {
                "domain:$entry"
            }
        }

        fun proxyRule(
            domain: List<String>? = null,
            ip: List<String>? = null,
            network: String? = null
        ): XrayRule = if (isMultiTunnel) {
            XrayRule(
                outboundTag = null,
                balancerTag = "multi-tunnel",
                domain = domain,
                ip = ip,
                network = network
            )
        } else {
            XrayRule(
                outboundTag = "proxy",
                domain = domain,
                ip = ip,
                network = network
            )
        }

        // Custom proxy domains / IPs (наивысший пользовательский приоритет — выше bypassRussianServices и whitelist)
        if (options.customProxyDomains.isNotEmpty()) {
            val (ipEntries, domainEntries) = options.customProxyDomains.partition(::isIpOrCidrRule)
            if (domainEntries.isNotEmpty()) {
                rules.add(proxyRule(domain = domainEntries.map(::formatDomainRule)))
            }
            if (ipEntries.isNotEmpty()) {
                rules.add(proxyRule(ip = ipEntries))
            }
        }

        // Банки, Госуслуги, Ozon, WB и сервисы РФ вне VPN (гранулярный роутинг).
        // Важно: domain и ip в одном XrayRule работают по логике AND, поэтому должны быть разными правилами (OR).
        if (options.bypassRussianServices) {
            rules.add(
                XrayRule(
                    outboundTag = "direct",
                    domain = BYPASS_RU_DOMAINS
                )
            )
            rules.add(
                XrayRule(
                    outboundTag = "direct",
                    ip = listOf("geoip:ru")
                )
            )
        }

        if (options.domainWhitelistMode) {
            // Режим белого списка: через прокси идут только customProxyDomains, остальной трафик — напрямую
            rules.add(
                XrayRule(
                    outboundTag = "direct",
                    network = "tcp,udp"
                )
            )
        } else {
            // Custom direct domains / IPs (раздельное туннелирование)
            if (options.customDirectDomains.isNotEmpty()) {
                val (ipEntries, domainEntries) = options.customDirectDomains.partition(::isIpOrCidrRule)
                if (domainEntries.isNotEmpty()) {
                    rules.add(
                        XrayRule(
                            outboundTag = "direct",
                            domain = domainEntries.map(::formatDomainRule)
                        )
                    )
                }
                if (ipEntries.isNotEmpty()) {
                    rules.add(
                        XrayRule(
                            outboundTag = "direct",
                            ip = ipEntries
                        )
                    )
                }
            }
            if (options.customDirectIps.isNotEmpty()) {
                rules.add(
                    XrayRule(
                        outboundTag = "direct",
                        ip = options.customDirectIps
                    )
                )
            }
        }

        if (!options.domainWhitelistMode) {
            // По умолчанию весь интернет направляется через proxy (или балансер multi-tunnel)
            rules.add(proxyRule(network = "tcp,udp"))
        }

        val balancers = if (isMultiTunnel) {
            listOf(
                XrayBalancer(
                    tag = "multi-tunnel",
                    selector = listOf("chain-"),
                    strategy = XrayBalancerStrategy(type = "random")
                )
            )
        } else null

        val routing = XrayRouting(
            domainStrategy = "IPIfNonMatch",
            rules = rules,
            balancers = balancers
        )

        val dnsServerElements = mutableListOf<JsonElement>()
        if (options.bypassRussianServices && (options.interceptDnsPort53 || internalDnsRaw != null)) {
            val (addr, port) = splitIpAndPort(ruDnsAddress)
            dnsServerElements.add(
                json.encodeToJsonElement(
                    XrayDnsServerObject.serializer(),
                    XrayDnsServerObject(
                        address = addr,
                        port = port,
                        domains = BYPASS_RU_DOMAINS
                    )
                )
            )
        }
        if (options.useFakeDns) {
            dnsServerElements.add(JsonPrimitive("fakedns"))
        }
        if (remoteDnsRaw != null) {
            dnsServerElements.add(JsonPrimitive(remoteDnsRaw))
        } else {
            options.dnsServers.forEach { srv ->
                val trimmed = srv.trim()
                if (trimmed.isNotEmpty()) dnsServerElements.add(JsonPrimitive(trimmed))
            }
        }
        if (internalDnsRaw != null) {
            val alreadyPresent = dnsServerElements.any { el ->
                el is JsonPrimitive && el.isString && el.content == internalDnsRaw
            }
            if (!alreadyPresent) {
                dnsServerElements.add(JsonPrimitive(internalDnsRaw))
            }
        }
        if (!options.interceptDnsPort53) {
            val hasLocalhost = dnsServerElements.any { el ->
                el is JsonPrimitive && el.isString && el.content == "localhost"
            }
            if (!hasLocalhost) {
                dnsServerElements.add(JsonPrimitive("localhost"))
            }
        }

        val fakeDnsEntries = if (options.useFakeDns) {
            listOf(XrayFakeDnsEntry(ipPool = "198.18.0.0/15", poolSize = 65535))
        } else null

        return XrayConfig(
            log = XrayLog(loglevel = options.logLevel),
            api = apiConfig,
            inbounds = inbounds,
            outbounds = outbounds,
            routing = routing,
            dns = XrayDns(
                hosts = parseDnsHosts(options.dnsHosts),
                servers = dnsServerElements
            ),
            fakedns = fakeDnsEntries
        )
    }

    /**
     * Генерирует JSON вида `{"outbounds": [transit-N, chain-N]}` (при активном Конечном узле)
     * или `{"outbounds": [chain-N]}` (без Конечного узла) для динамического добавления слота в работающий Xray.
     */
    fun generateMultiTunnelSlotOutboundsJson(
        transitProfile: ProfileItem,
        slotIndex: Int,
        options: XrayGeneratorOptions = XrayGeneratorOptions()
    ): String? {
        val endpointUrl = options.customEndpointUrl?.takeIf { it.isNotBlank() }
        val endpointProfile = endpointUrl?.let { UniversalConfigParser.parse(it) }
        if (endpointUrl != null && endpointProfile == null) return null

        val rawTransitOutbound = buildProxyOutbound(transitProfile, options)
        val isTlsOrReality = transitProfile.security?.lowercase().let { it == "tls" || it == "reality" }
        val perProfileFrag = transitProfile.fragmentEnabled == true
        val useFragment = (options.fragmentEnabled || perProfileFrag) && isTlsOrReality
        val hasUpstream = !options.upstreamProxyHost.isNullOrBlank() && (options.upstreamProxyPort ?: 0) > 0
        val nextHopTag = when {
            useFragment -> "fragment"
            hasUpstream -> "upstream-proxy"
            else -> null
        }

        val rawSlotOutbounds = if (endpointProfile != null) {
            val (endpointOutbound, sanitizedTransitOutbound) = buildChainedPair(
                rawTransitOutbound = rawTransitOutbound,
                endpointProfile = endpointProfile,
                transitTag = "transit-$slotIndex",
                chainTag = "chain-$slotIndex",
                nextHopTag = nextHopTag,
                options = options
            )
            listOf(sanitizedTransitOutbound, endpointOutbound)
        } else {
            val baseSlot = rawTransitOutbound.copy(tag = "chain-$slotIndex")
            val slotOutbound = if (nextHopTag != null) {
                val ss = baseSlot.streamSettings ?: XrayStreamSettings()
                baseSlot.copy(
                    streamSettings = ss.copy(
                        sockopt = (ss.sockopt ?: SockoptSettings()).copy(dialerProxy = nextHopTag)
                    )
                )
            } else {
                baseSlot
            }
            listOf(slotOutbound)
        }

        val outbounds = rawSlotOutbounds.map { ob ->
            if (!options.bindInterface.isNullOrBlank()) {
                val ss = ob.streamSettings ?: XrayStreamSettings()
                val sk = (ss.sockopt ?: SockoptSettings()).copy(bindInterface = options.bindInterface)
                ob.copy(streamSettings = ss.copy(sockopt = sk))
            } else {
                ob
            }
        }
        return json.encodeToString(
            MultiTunnelOutboundsPayload.serializer(),
            MultiTunnelOutboundsPayload(outbounds = outbounds)
        )
    }

    private fun buildChainedPair(
        rawTransitOutbound: XrayOutbound,
        endpointProfile: ProfileItem,
        transitTag: String,
        chainTag: String,
        nextHopTag: String?,
        options: XrayGeneratorOptions
    ): Pair<XrayOutbound, XrayOutbound> {
        val baseSmartOutbound = if (nextHopTag != null) {
            val sStream = rawTransitOutbound.streamSettings ?: XrayStreamSettings()
            rawTransitOutbound.copy(
                tag = transitTag,
                streamSettings = sStream.copy(
                    sockopt = (sStream.sockopt ?: SockoptSettings()).copy(dialerProxy = nextHopTag)
                )
            )
        } else {
            rawTransitOutbound.copy(tag = transitTag)
        }

        val baseEndpointOutbound = buildProxyOutbound(endpointProfile, options)
        val currentStream = baseEndpointOutbound.streamSettings ?: XrayStreamSettings()
        val chainedStream = currentStream.copy(
            sockopt = (currentStream.sockopt ?: SockoptSettings()).copy(dialerProxy = transitTag)
        )
        val endpointOutbound = baseEndpointOutbound.copy(
            tag = chainTag,
            streamSettings = chainedStream
        )
        return endpointOutbound to baseSmartOutbound
    }

    /**
     * Converts a ProfileItem to the primary proxy XrayOutbound.
     */
    fun buildProxyOutbound(profile: ProfileItem, options: XrayGeneratorOptions): XrayOutbound {
        val serverAddr = profile.server.orEmpty()
        val port = profile.serverPort?.toIntOrNull() ?: 443
        val mux = if (options.muxEnabled) {
            XrayMux(
                enabled = true,
                concurrency = options.muxConcurrency,
                xudpConcurrency = options.muxXudpConcurrency,
                xudpProxyUDP443 = "reject"
            )
        } else null

        return when (profile.configType) {
            EConfigType.VLESS -> {
                val effectiveEncryption = when {
                    profile.method.isNullOrBlank() ||
                    profile.method.equals("none", ignoreCase = true) ||
                    profile.method.equals("auto", ignoreCase = true) ||
                    profile.method.equals("null", ignoreCase = true) -> "none"
                    else -> profile.method!!
                }
                val network = profile.network?.lowercase() ?: "tcp"
                val effectiveFlow = profile.flow?.takeIf {
                    it.isNotBlank() && !it.equals("none", ignoreCase = true) && !it.equals("null", ignoreCase = true) && (network == "tcp" || network.isBlank())
                }
                XrayOutbound(
                    tag = "proxy",
                    protocol = "vless",
                    settings = OutboundSettings(
                        vnext = listOf(
                            VnextServer(
                                address = serverAddr,
                                port = port,
                                users = listOf(
                                    VnextUser(
                                        id = profile.password.orEmpty(),
                                        encryption = effectiveEncryption,
                                        flow = effectiveFlow
                                    )
                                )
                            )
                        )
                    ),
                    streamSettings = buildStreamSettings(profile, options),
                    mux = mux
                )
            }

            EConfigType.VMESS -> {
                XrayOutbound(
                    tag = "proxy",
                    protocol = "vmess",
                    settings = OutboundSettings(
                        vnext = listOf(
                            VnextServer(
                                address = serverAddr,
                                port = port,
                                users = listOf(
                                    VnextUser(
                                        id = profile.password.orEmpty(),
                                        alterId = 0,
                                        security = profile.method ?: "auto"
                                    )
                                )
                            )
                        )
                    ),
                    streamSettings = buildStreamSettings(profile, options),
                    mux = mux
                )
            }

            EConfigType.TROJAN -> {
                val network = profile.network?.lowercase() ?: "tcp"
                val effectiveFlow = profile.flow?.takeIf {
                    it.isNotBlank() && !it.equals("none", ignoreCase = true) && !it.equals("null", ignoreCase = true) && (network == "tcp" || network.isBlank())
                }
                XrayOutbound(
                    tag = "proxy",
                    protocol = "trojan",
                    settings = OutboundSettings(
                        servers = listOf(
                            ServerEntry(
                                address = serverAddr,
                                port = port,
                                password = profile.password.orEmpty(),
                                flow = effectiveFlow
                            )
                        )
                    ),
                    streamSettings = buildStreamSettings(profile, options),
                    mux = mux
                )
            }

            EConfigType.SHADOWSOCKS -> {
                XrayOutbound(
                    tag = "proxy",
                    protocol = "shadowsocks",
                    settings = OutboundSettings(
                        servers = listOf(
                            ServerEntry(
                                address = serverAddr,
                                port = port,
                                method = profile.method.orEmpty(),
                                password = profile.password.orEmpty()
                            )
                        )
                    ),
                    streamSettings = if (profile.headerType == "http") {
                        XrayStreamSettings(
                            network = "tcp",
                            tcpSettings = TcpSettings(
                                header = HeaderTypeSettings(
                                    type = "http",
                                    request = HttpRequestSettings(
                                        path = listOf(profile.path ?: "/"),
                                        headers = if (!profile.host.isNullOrEmpty()) mapOf("Host" to listOf(profile.host!!)) else null
                                    )
                                )
                            )
                        )
                    } else null,
                    mux = mux
                )
            }

            EConfigType.HYSTERIA2 -> {
                XrayOutbound(
                    tag = "proxy",
                    protocol = "hysteria",
                    settings = OutboundSettings(
                        version = 2,
                        address = serverAddr,
                        port = port,
                        auth = profile.password.orEmpty(),
                        up = profile.bandwidthUp?.ifEmpty { "0" },
                        down = profile.bandwidthDown?.ifEmpty { "0" }
                    ),
                    streamSettings = buildStreamSettings(profile, options),
                    mux = null
                )
            }

            EConfigType.SOCKS -> {
                XrayOutbound(
                    tag = "proxy",
                    protocol = "socks",
                    settings = OutboundSettings(
                        servers = listOf(
                            ServerEntry(
                                address = serverAddr,
                                port = port,
                                password = profile.password
                            )
                        )
                    ),
                    mux = mux
                )
            }

            EConfigType.HTTP -> {
                XrayOutbound(
                    tag = "proxy",
                    protocol = "http",
                    settings = OutboundSettings(
                        servers = listOf(
                            ServerEntry(
                                address = serverAddr,
                                port = port,
                                password = profile.password
                            )
                        )
                    ),
                    mux = mux
                )
            }

            else -> {
                XrayOutbound(tag = "proxy", protocol = "freedom")
            }
        }
    }

    private fun isPrivateAddress(addr: String?): Boolean {
        if (addr.isNullOrBlank()) return true
        if (addr.equals("localhost", ignoreCase = true) || addr == "127.0.0.1" || addr == "::1") return true
        if (addr.startsWith("10.") || addr.startsWith("192.168.") || addr.startsWith("172.16.") || addr.startsWith("172.17.") ||
            addr.startsWith("172.18.") || addr.startsWith("172.19.") || addr.startsWith("172.2") || addr.startsWith("172.30.") || addr.startsWith("172.31.")) {
            return true
        }
        return false
    }

    private fun buildStreamSettings(profile: ProfileItem, options: XrayGeneratorOptions): XrayStreamSettings {
        val isHysteria = profile.configType == EConfigType.HYSTERIA2 || profile.configType == EConfigType.HYSTERIA
        val network = if (isHysteria) "hysteria" else (profile.network?.lowercase() ?: "tcp")
        val sec = profile.security?.lowercase()?.trim()
        val sni = profile.sni?.takeIf { it.isNotBlank() }
            ?: profile.host?.takeIf { it.isNotBlank() }
            ?: profile.server

        val security = when {
            isHysteria -> "tls"
            sec == "tls" || sec == "reality" -> sec
            sec.isNullOrBlank() || sec == "none" || sec == "null" -> {
                when {
                    !profile.publicKey.isNullOrBlank() -> "reality"
                    profile.serverPort == "443" || !profile.sni.isNullOrBlank() || !profile.fingerPrint.isNullOrBlank() || !profile.alpn.isNullOrBlank() -> "tls"
                    profile.configType == EConfigType.VLESS && !isPrivateAddress(profile.server) -> "tls"
                    profile.configType == EConfigType.TROJAN && !isPrivateAddress(profile.server) -> "tls"
                    else -> null
                }
            }
            else -> sec
        }

        val tlsSettings = if (security == "tls") {
            val alpnList = if (isHysteria) {
                listOf("h3")
            } else {
                profile.alpn?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            }
            TlsSettings(
                serverName = sni,
                alpn = alpnList,
                fingerprint = profile.fingerPrint?.takeIf { it.isNotBlank() } ?: (if (isHysteria) "chrome" else null),
                pinnedPeerCertSha256 = profile.pinnedCA256
            )
        } else null

        val realitySettings = if (security == "reality") {
            RealitySettings(
                serverName = sni,
                fingerprint = profile.fingerPrint,
                publicKey = profile.publicKey,
                shortId = profile.shortId,
                spiderX = profile.spiderX
            )
        } else null

        val wsSettings = if (network == "ws") {
            WsSettings(
                path = profile.path ?: "/",
                headers = if (!profile.host.isNullOrBlank()) mapOf("Host" to profile.host!!) else null
            )
        } else null

        val grpcSettings = if (network == "grpc") {
            GrpcSettings(
                serviceName = profile.serviceName,
                multiMode = profile.mode == "multi",
                authority = profile.authority ?: sni
            )
        } else null

        val httpUpgradeSettings = if (network == "httpupgrade") {
            HttpUpgradeSettings(
                host = profile.host ?: sni,
                path = profile.path ?: "/"
            )
        } else null

        val xhttpSettings = if (network == "xhttp" || network == "splithttp") {
            val extraJson = profile.xhttpExtra?.let {
                try {
                    Json.parseToJsonElement(it)
                } catch (_: Exception) {
                    null
                }
            }
            XhttpSettings(
                host = profile.host ?: sni,
                path = profile.path ?: "/",
                mode = profile.xhttpMode ?: profile.mode ?: "auto",
                extra = extraJson
            )
        } else null

        val hysteriaSettings = if (network == "hysteria" || isHysteria) {
            val udphop = profile.portHopping?.let {
                HysteriaUdpHop(
                    port = it,
                    interval = profile.portHoppingInterval?.toIntOrNull() ?: 30
                )
            }
            HysteriaSettings(
                version = 2,
                auth = profile.password,
                udphop = udphop
            )
        } else null

        val finalmask = if (isHysteria && !profile.obfsPassword.isNullOrBlank()) {
            XrayFinalMask(
                udp = listOf(
                    XrayFinalMaskEntry(
                        type = "salamander",
                        settings = XrayFinalMaskSettings(password = profile.obfsPassword)
                    )
                )
            )
        } else null

        return XrayStreamSettings(
            network = network,
            security = security,
            wsSettings = wsSettings,
            grpcSettings = grpcSettings,
            httpupgradeSettings = httpUpgradeSettings,
            xhttpSettings = xhttpSettings,
            tlsSettings = tlsSettings,
            realitySettings = realitySettings,
            hysteriaSettings = hysteriaSettings,
            finalmask = finalmask
        )
    }

    /**
     * Converts a ProfileItem directly into the complete Xray config.json string.
     */
    fun generateJson(profile: ProfileItem, options: XrayGeneratorOptions = XrayGeneratorOptions()): String {
        val config = buildConfig(profile, options)
        return json.encodeToString(XrayConfig.serializer(), config)
    }

    private fun parseDnsHosts(raw: String?): Map<String, String>? {
        if (raw.isNullOrBlank()) return null
        val hosts = linkedMapOf<String, String>()
        raw.split('\n', ',', ';').forEach { chunk ->
            val line = chunk.substringBefore('#').trim()
            if (line.isEmpty()) return@forEach
            val tokens = if ('=' in line) {
                line.split('=').map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                line.split(Regex("\\s+")).filter { it.isNotEmpty() }
            }
            if (tokens.size < 2) return@forEach
            val ipToken = tokens.firstOrNull(::isPlainIpLiteral) ?: return@forEach
            tokens.filter { it != ipToken && !isPlainIpLiteral(it) }.forEach { host ->
                hosts[host.lowercase()] = ipToken
            }
        }
        return hosts.ifEmpty { null }
    }

    private fun isPlainIpLiteral(value: String): Boolean {
        val trimmed = value.trim().removeSurrounding("[", "]")
        val ipv4Parts = trimmed.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.toIntOrNull() in 0..255 }) return true
        return ':' in trimmed && !trimmed.contains("://") && !trimmed.startsWith("domain:")
    }

    private fun splitIpAndPort(raw: String): Pair<String, Int?> {
        val trimmed = raw.trim()
        if (trimmed.contains("://")) return trimmed to null
        val lastColon = trimmed.lastIndexOf(':')
        if (lastColon > 0 && trimmed.count { it == ':' } == 1) {
            val hostPart = trimmed.substring(0, lastColon)
            val portPart = trimmed.substring(lastColon + 1).toIntOrNull()
            if (portPart != null && isPlainIpLiteral(hostPart)) {
                return hostPart to portPart
            }
        }
        return trimmed to null
    }

    private fun extractIpLiteral(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val (addr, _) = splitIpAndPort(raw)
        return addr.takeIf(::isPlainIpLiteral)
    }
}
