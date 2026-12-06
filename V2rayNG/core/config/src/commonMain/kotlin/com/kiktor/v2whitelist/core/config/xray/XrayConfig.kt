package com.kiktor.v2whitelist.core.config.xray

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayApiConfig(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val tag: String = "api",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val services: List<String> = listOf("HandlerService", "RoutingService")
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayConfig(
    val log: XrayLog = XrayLog(),
    val api: XrayApiConfig? = null,
    val inbounds: List<XrayInbound> = emptyList(),
    val outbounds: List<XrayOutbound> = emptyList(),
    val routing: XrayRouting = XrayRouting(),
    val dns: XrayDns? = null,
    val fakedns: List<XrayFakeDnsEntry>? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayFakeDnsEntry(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val ipPool: String = "198.18.0.0/15",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val poolSize: Int = 65535
)

@Serializable
data class XrayLog(
    val loglevel: String = "warning"
)

@Serializable
data class XrayInbound(
    val tag: String,
    val port: Int,
    val protocol: String,
    val listen: String = "127.0.0.1",
    val settings: InboundSettings? = null,
    val sniffing: InboundSniffing? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class InboundSettings(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val auth: String = "noauth",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val udp: Boolean = true,
    val accounts: List<SocksAccount>? = null,
    val address: String? = null
)

@Serializable
data class SocksAccount(
    val user: String,
    val pass: String
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class InboundSniffing(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val enabled: Boolean = true,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val destOverride: List<String> = listOf("http", "tls", "quic", "fakedns"),
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val routeOnly: Boolean = false
)

@Serializable
data class OutboundProxySettings(
    val tag: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayOutbound(
    @EncodeDefault val tag: String = "proxy",
    val protocol: String,
    val settings: OutboundSettings? = null,
    val streamSettings: XrayStreamSettings? = null,
    val proxySettings: OutboundProxySettings? = null,
    val mux: XrayMux? = null
)

@Serializable
data class OutboundSettings(
    // VLESS / VMess
    val vnext: List<VnextServer>? = null,
    // Trojan / Shadowsocks / Socks / HTTP
    val servers: List<ServerEntry>? = null,
    // Freedom (direct)
    val domainStrategy: String? = null,
    // Blackhole (block)
    val response: BlackholeResponse? = null,
    // Hysteria 2 / Single server outbound
    val address: String? = null,
    val port: Int? = null,
    val version: Int? = null,
    val auth: String? = null,
    val up: String? = null,
    val down: String? = null,
    // Fragment
    val fragment: FragmentSettings? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FragmentSettings(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val packets: String = "tlshello",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val length: String = "50-100",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val interval: String = "10-20"
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BlackholeResponse(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: String = "http"
)

@Serializable
data class VnextServer(
    val address: String,
    val port: Int,
    val users: List<VnextUser>
)

@Serializable
data class VnextUser(
    val id: String,
    val encryption: String? = null,
    val flow: String? = null,
    val alterId: Int? = null,
    val security: String? = null
)

@Serializable
data class ServerEntry(
    val address: String,
    val port: Int,
    val password: String? = null,
    val method: String? = null,
    val flow: String? = null
)

@Serializable
data class SockoptSettings(
    val dialerProxy: String? = null,
    val tcpKeepAliveInterval: Int? = null,
    val mark: Int? = null,
    @SerialName("interface") val bindInterface: String? = null,
    val domainStrategy: String? = null
)

@Serializable
data class XrayStreamSettings(
    val network: String = "tcp",
    val security: String? = null,
    val tcpSettings: TcpSettings? = null,
    val wsSettings: WsSettings? = null,
    val grpcSettings: GrpcSettings? = null,
    val httpupgradeSettings: HttpUpgradeSettings? = null,
    val xhttpSettings: XhttpSettings? = null,
    val tlsSettings: TlsSettings? = null,
    val realitySettings: RealitySettings? = null,
    val hysteriaSettings: HysteriaSettings? = null,
    val finalmask: XrayFinalMask? = null,
    val sockopt: SockoptSettings? = null
)

@Serializable
data class XrayFinalMask(
    val udp: List<XrayFinalMaskEntry>? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayFinalMaskEntry(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: String = "salamander",
    val settings: XrayFinalMaskSettings? = null
)

@Serializable
data class XrayFinalMaskSettings(
    val password: String? = null
)

@Serializable
data class TcpSettings(
    val header: HeaderTypeSettings? = null
)

@Serializable
data class HeaderTypeSettings(
    val type: String = "none",
    val request: HttpRequestSettings? = null
)

@Serializable
data class HttpRequestSettings(
    val path: List<String>? = null,
    val headers: Map<String, List<String>>? = null
)

@Serializable
data class WsSettings(
    val path: String = "/",
    val headers: Map<String, String>? = null
)

@Serializable
data class GrpcSettings(
    val serviceName: String? = null,
    val multiMode: Boolean = false,
    val authority: String? = null
)

@Serializable
data class HttpUpgradeSettings(
    val host: String? = null,
    val path: String = "/"
)

@Serializable
data class XhttpSettings(
    val host: String? = null,
    val path: String = "/",
    val mode: String? = null,
    val extra: JsonElement? = null
)

@Serializable
data class TlsSettings(
    val serverName: String? = null,
    val alpn: List<String>? = null,
    val fingerprint: String? = null,
    val pinnedPeerCertSha256: String? = null
)

@Serializable
data class RealitySettings(
    val serverName: String? = null,
    val fingerprint: String? = null,
    val show: Boolean = false,
    val publicKey: String? = null,
    val shortId: String? = null,
    val spiderX: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HysteriaSettings(
    @EncodeDefault
    val version: Int = 2,
    val auth: String? = null,
    val udphop: HysteriaUdpHop? = null
)

@Serializable
data class HysteriaUdpHop(
    val port: String,
    val interval: Int = 30
)

@Serializable
data class XrayMux(
    val enabled: Boolean = false,
    val concurrency: Int? = null,
    val xudpConcurrency: Int? = null,
    val xudpProxyUDP443: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayBalancerStrategy(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: String = "random"
)

@Serializable
data class XrayBalancer(
    val tag: String,
    val selector: List<String>,
    val strategy: XrayBalancerStrategy? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayRouting(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val domainStrategy: String = "IPIfNonMatch",
    val rules: List<XrayRule> = emptyList(),
    val balancers: List<XrayBalancer>? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XrayRule(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: String = "field",
    val outboundTag: String? = null,
    val balancerTag: String? = null,
    val inboundTag: List<String>? = null,
    val ip: List<String>? = null,
    val domain: List<String>? = null,
    val port: String? = null,
    val network: String? = null
)

@Serializable
data class XrayDnsServerObject(
    val address: String,
    val port: Int? = null,
    val domains: List<String>? = null,
    val expectIPs: List<String>? = null
)

@Serializable
data class XrayDns(
    val hosts: Map<String, String>? = null,
    val servers: List<JsonElement> = listOf(JsonPrimitive("1.1.1.1"), JsonPrimitive("8.8.8.8"))
)

@Serializable
data class MultiTunnelOutboundsPayload(
    val outbounds: List<XrayOutbound>
)
