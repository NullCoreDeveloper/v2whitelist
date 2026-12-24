package com.kiktor.v2whitelist


object AppConfig {

    /** The application's package name. */
    const val ANG_PACKAGE = BuildConfig.APPLICATION_ID
    const val TAG = BuildConfig.APPLICATION_ID

    /** Directory names used in the app's file system. */
    const val DIR_ASSETS = "assets"

    const val  WEBDAV_BACKUP_DIR = "backups"
    const val  WEBDAV_BACKUP_FILE_NAME = "backup_ng.zip"

    /** Legacy configuration keys. */
    const val ANG_CONFIG = "ang_config"

    /** Preferences mapped to MMKV storage. */
    const val PREF_SNIFFING_ENABLED = "pref_sniffing_enabled"
    const val PREF_ROUTE_ONLY_ENABLED = "pref_route_only_enabled"
    const val PREF_PER_APP_PROXY = "pref_per_app_proxy"
    const val PREF_PER_APP_PROXY_SET = "pref_per_app_proxy_set"
    const val PREF_PER_APP_FILTER_MODE = "pref_per_app_filter_mode"
    const val PREF_BYPASS_RU_APPS = "pref_bypass_ru_apps"
    const val PREF_BYPASS_APPS = "pref_bypass_apps"
    const val PREF_LOCAL_DNS_ENABLED = "pref_local_dns_enabled"
    const val PREF_FAKE_DNS_ENABLED = "pref_fake_dns_enabled"
    const val PREF_APPEND_HTTP_PROXY = "pref_append_http_proxy"
    const val PREF_LOCAL_DNS_PORT = "pref_local_dns_port"
    const val PREF_VPN_DNS = "pref_vpn_dns"
    const val PREF_VPN_BYPASS_LAN = "pref_vpn_bypass_lan"
    const val PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX = "pref_vpn_interface_address_config_index"
    const val PREF_VPN_MTU = "pref_vpn_mtu"
    const val PREF_ROUTING_DOMAIN_STRATEGY = "pref_routing_domain_strategy"
    const val PREF_ROUTING_RULESET = "pref_routing_ruleset"
    const val PREF_MUX_ENABLED = "pref_mux_enabled"
    const val PREF_MUX_CONCURRENCY = "pref_mux_concurrency"
    const val PREF_MUX_XUDP_CONCURRENCY = "pref_mux_xudp_concurrency"
    const val PREF_MUX_XUDP_QUIC = "pref_mux_xudp_quic"
    const val PREF_FRAGMENT_ENABLED = "pref_fragment_enabled"
    const val PREF_FRAGMENT_PACKETS = "pref_fragment_packets"
    const val PREF_FRAGMENT_LENGTH = "pref_fragment_length"
    const val PREF_FRAGMENT_INTERVAL = "pref_fragment_interval"
    const val SUBSCRIPTION_AUTO_UPDATE = "pref_auto_update_subscription"
    const val SUBSCRIPTION_AUTO_UPDATE_INTERVAL = "pref_auto_update_interval"
    const val PREF_UPDATE_SUB_ONLY_VIA_VPN = "pref_update_sub_only_via_vpn"
    const val PREF_SUB_CONCURRENCY = "pref_sub_concurrency"
    const val PREF_UPDATE_VIA_YANDEX_ON_BS = "pref_update_via_yandex_on_bs"
    const val PREF_YANDEX_COOKIES = "pref_yandex_cookies"
    const val PREF_TOKEN_GITHUB = "pref_token_github"
    const val PREF_TOKEN_GITLAB = "pref_token_gitlab"
    const val PREF_TOKEN_CODEBERG = "pref_token_codeberg"
    const val PREF_DEVICE_HWID = "pref_device_hwid"
    const val PREF_AUTO_FAILOVER = "pref_auto_failover"
    const val PREF_SMART_FAILOVER_ENABLED = "pref_smart_failover_enabled"
    const val PREF_AUTO_FAILOVER_INTERVAL_SEC = "pref_auto_failover_interval_sec"
    const val PREF_SMART_FAILOVER_THRESHOLD_KBPS = "pref_smart_failover_threshold_kbps"
    const val PREF_SMART_FAILOVER_STALL_SEC = "pref_smart_failover_stall_sec"
    const val PREF_VPN_KILLSWITCH = "pref_vpn_killswitch"
    const val PREF_VPN_KILLSWITCH_HOLD = "pref_vpn_killswitch_hold"
    const val PREF_NETWORK_CHECK_ENABLED = "pref_network_check_enabled"
    const val PREF_NETWORK_CHECK_URL_1 = "pref_network_check_url_1"
    const val PREF_NETWORK_CHECK_URL_2 = "pref_network_check_url_2"
    const val PREF_CHUNK_SIZE = "pref_chunk_size"
    const val PREF_CHUNK_PRESET = "pref_chunk_preset"
    const val SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL = "30" // По умолчанию 30 минут
    const val SUBSCRIPTION_UPDATE_TASK_NAME = "subscription_updater"
    const val PREF_SPEED_ENABLED = "pref_speed_enabled"
    const val PREF_CONFIRM_REMOVE = "pref_confirm_remove"
    const val PREF_START_SCAN_IMMEDIATE = "pref_start_scan_immediate"
    const val PREF_DOUBLE_COLUMN_DISPLAY = "pref_double_column_display"
    const val PREF_LANGUAGE = "pref_language"
    const val PREF_UI_MODE_NIGHT = "pref_ui_mode_night"
    const val PREF_DYNAMIC_COLOR = "pref_dynamic_color"
    const val PREF_AMOLED_BLACK = "pref_amoled_black"
    const val PREF_THEME_PALETTE = "pref_theme_palette"
    const val PREF_VISUAL_THEME = "pref_visual_theme"
    const val PREF_SUB_SHOW_STALENESS = "pref_sub_show_staleness"
    const val PREF_SUB_STALE_MODE = "pref_sub_stale_mode"
    const val PREF_SUB_STALE_TIMEOUT_MIN = "pref_sub_stale_timeout_min"
    const val PREF_SUB_SHOW_FAILED = "pref_sub_show_failed"
    const val PREF_SUB_SHOW_ELAPSED = "pref_sub_show_elapsed"
    const val THEME_PALETTE_MATERIAL_YOU = "material_you"
    const val THEME_PALETTE_CLASSIC = "classic"

    // Premium UI Toggles
    const val PREF_PREMIUM_GRADIENTS = "pref_premium_gradients"
    const val PREF_PREMIUM_GRADIENT_ANIM = "pref_premium_gradient_anim"
    const val PREF_PREMIUM_ANIMATIONS = "pref_premium_animations"
    const val PREF_PREMIUM_GLASS = "pref_premium_glass"
    const val PREF_PREMIUM_HAPTIC = "pref_premium_haptic"
    const val PREF_PREMIUM_PULSE = "pref_premium_pulse"
    const val PREF_START_SERVICES_NOTIFICATION = "pref_start_services_notification"
    const val PREF_PREFER_IPV6 = "pref_prefer_ipv6"
    const val PREF_PROXY_SHARING = "pref_proxy_sharing_enabled"
    const val PREF_HIDE_TUNNEL = "pref_hide_tunnel"
    const val PREF_ALLOW_INSECURE = "pref_allow_insecure"
    const val PREF_SOCKS_PORT = "pref_socks_port"
    const val PREF_SOCKS_USER = "pref_socks_user"
    const val PREF_SOCKS_PASS = "pref_socks_pass"
    const val PREF_REMOTE_DNS = "pref_remote_dns"
    const val PREF_DOMESTIC_DNS = "pref_domestic_dns"
    const val PREF_DOH_MODE = "pref_doh_mode"
    const val PREF_DOH_URL = "pref_doh_url"
    const val DOH_MODE_OFF = "off"
    const val DOH_MODE_WIFI_ONLY = "wifi_only"
    const val DOH_MODE_ALWAYS = "always"
    const val DNS_DOH_DEFAULT = "https://1.1.1.1/dns-query"
    const val PREF_DNS_HOSTS = "pref_dns_hosts"
    const val PREF_DELAY_TEST_URL = "pref_delay_test_url"
    const val PREF_IP_API_URL = "pref_ip_api_url"
    const val PREF_LOGLEVEL = "pref_core_loglevel"
    const val PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD = "pref_outbound_domain_resolve_method"
    const val PREF_MODE = "pref_mode"
    const val PREF_IS_BOOTED = "pref_is_booted"
    const val PREF_AUTO_CHECK_UPDATE = "pref_auto_check_update"
    const val PREF_CHECK_UPDATE_PRE_RELEASE = "pref_check_update_pre_release"
    const val PREF_GEO_FILES_SOURCES = "pref_geo_files_sources"
    const val PREF_GEO_AUTO_UPDATE_DAYS = "pref_geo_auto_update_days"
    const val PREF_GEO_ASSETS_LAST_UPDATE = "pref_geo_assets_last_update"
    const val PREF_USE_HEV_TUNNEL = "pref_use_hev_tunnel_v2"
    const val PREF_HEV_TUNNEL_LOGLEVEL = "pref_hev_tunnel_loglevel"
    const val PREF_HEV_TUNNEL_RW_TIMEOUT = "pref_hev_tunnel_rw_timeout_v2"
    const val PREF_AUTO_REMOVE_INVALID_AFTER_TEST = "pref_auto_remove_invalid_after_test"
    const val PREF_AUTO_SORT_AFTER_TEST = "pref_auto_sort_after_test"

    /** Location filter settings */
    const val PREF_LOCATION_FILTER_MODE = "pref_location_filter_mode" // "exclude" or "whitelist"
    const val PREF_LOCATION_FILTER_SET = "pref_location_filter_set"  // Set<String> of emoji flags
    const val PREF_LOCATION_FILTER_SORT = "pref_location_filter_sort"
    const val LOCATION_FILTER_MODE_EXCLUDE = "exclude"
    const val LOCATION_FILTER_MODE_WHITELIST = "whitelist"
    const val LOCATION_FILTER_SORT_COUNT = "COUNT"
    const val LOCATION_FILTER_SORT_ALPHA = "ALPHA"

    /** Persisted server list filters */
    const val PREF_SERVER_LIST_FILTER_JSON = "pref_server_list_filter_json"

    /** Profile verification (beta) */
    const val PREF_PROFILE_CHECK_ENABLED = "pref_profile_check_enabled"
    /** Тест скорости в проверке профиля */
    const val PREF_PROFILE_SPEED_CHECK_ENABLED = "pref_profile_speed_check_enabled"
    /** Объём загрузки для замера скорости, байт (default: 2 МБ) */
    const val PREF_PROFILE_SPEED_CHECK_BYTES   = "pref_profile_speed_check_bytes"
    /** Таймаут теста скорости, мс (default: 8 сек) */
    const val PREF_PROFILE_SPEED_CHECK_TIMEOUT = "pref_profile_speed_check_timeout_ms"
    /** Минимально допустимая скорость для прохождения проверки профиля, Мбит/с (default: 1.0) */
    const val PREF_PROFILE_MIN_SPEED_MBPS = "pref_profile_min_speed_mbps"
    /** Лимит серверов в кэше VIP */
    const val PREF_VIP_CACHE_LIMIT = "pref_vip_cache_limit"
    /** Проверка доступности сервисов вместо стандартного 204 при проверке профиля (default: false) */
    const val PREF_SERVICE_CHECK_ENABLED = "pref_service_check_enabled"
    /** Список настроенных сервисов для проверки (JSON строка) */
    const val PREF_SERVICE_CHECK_ITEMS = "pref_service_check_items"
    /** URL для теста скорости */
    const val SPEED_CHECK_URL = "https://speed.cloudflare.com/__down?bytes="
    /** GUID сервера, к которому подключились перед паузой */
    const val PREF_PAUSED_SERVER_GUID = "pref_paused_server_guid"
    /** Флаг: VPN на паузе (остановлен пользователем через кнопку Pause) */
    const val PREF_IS_PAUSED = "pref_is_paused"
    /** Флаг: ядро V2Ray активно и запущено в процессе демона (межпроцессный статус) */
    const val PREF_IS_SERVICE_RUNNING = "pref_is_service_running"
    /** Флаг: идёт поиск/сканирование/переключение сервера (межпроцессный статус) */
    const val PREF_IS_SCANNING = "pref_is_scanning"

    /** Cloudflare WARP Offloading Settings */
    const val PREF_WARP_ENABLED = "pref_warp_enabled"
    const val PREF_WARP_MAX_ATTEMPTS = "pref_warp_max_attempts"
    const val PREF_WARP_MIN_SPEED_MBPS = "pref_warp_min_speed_mbps"
    const val PREF_WARP_SPEED_CHECK_BYTES = "pref_warp_speed_check_bytes"
    const val PREF_WARP_SPEED_CHECK_TIMEOUT_MS = "pref_warp_speed_check_timeout_ms"
    const val PREF_WARP_COOLDOWN_MINUTES = "pref_warp_cooldown_minutes"
    const val PREF_WARP_AWG_JC = "pref_warp_awg_jc"
    const val PREF_WARP_AWG_JMIN = "pref_warp_awg_jmin"
    const val PREF_WARP_AWG_JMAX = "pref_warp_awg_jmax"
    const val PREF_WARP_COOLDOWN_UNTIL = "pref_warp_cooldown_until"
    const val PREF_WARP_COOLDOWN_STEP = "pref_warp_cooldown_step"
    const val PREF_WARP_PROFILE_GUID = "pref_warp_profile_guid"

    /** Custom Endpoint (Proxy Chain) */
    const val PREF_CUSTOM_ENDPOINT_ENABLED = "pref_custom_endpoint_enabled"
    const val PREF_CUSTOM_ENDPOINT_URL = "pref_custom_endpoint_url"
    const val PREF_CUSTOM_ENDPOINT_SUB_URL = "pref_custom_endpoint_sub_url"
    const val PREF_CUSTOM_ENDPOINT_SELECTED_NAME = "pref_custom_endpoint_selected_name"
    const val PREF_ENDPOINT_E2E_CHECK_ENABLED = "pref_endpoint_e2e_check_enabled"
    const val PREF_FULL_SCAN_CHECK_SERVICES = "pref_full_scan_check_services"

    /** Multi-Tunnel (Hot-Standby) */
    const val PREF_MULTI_TUNNEL_ENABLED = "pref_multi_tunnel_enabled"
    const val PREF_MULTI_TUNNEL_COUNT = "pref_multi_tunnel_count"
    const val PREF_MULTI_TUNNEL_AUTO_REPLENISH = "pref_multi_tunnel_auto_replenish"
    const val PREF_MULTI_TUNNEL_RUNTIME_ACTIVE = "pref_multi_tunnel_runtime_active"
    const val PREF_MULTI_TUNNEL_RUNTIME_SLOTS = "pref_multi_tunnel_runtime_slots"
    const val PREF_MULTI_TUNNEL_RUNTIME_HAS_STANDBY = "pref_multi_tunnel_runtime_has_standby"

    /** Personal Servers (Личные сервера) */
    const val PREF_PERSONAL_SERVERS_CONFIG = "pref_personal_servers_config"

    /** Network Control Panel */
    const val PREF_NETWORK_ACTIVITY_POLICY_JSON = "pref_network_activity_policy_json"
    const val PREF_NETWORK_CONTROL_DISCLAIMER_ACCEPTED = "pref_network_control_disclaimer_accepted"
    const val PREF_REMOTE_DEFAULTS_LAST_SYNC_MS = "pref_remote_defaults_last_sync_ms"

    /** DPI Bypass (Geek Mode) */
    const val PREF_GLOBAL_SNI = "pref_global_sni"
    const val PREF_CLOUDFLARE_IP = "pref_cloudflare_ip"
    const val PREF_CUSTOM_USER_AGENT = "pref_custom_user_agent"

    const val PREF_DIRECT_DOMAIN_LIST = "pref_direct_domain_list"
    const val PREF_PROXY_DOMAIN_LIST = "pref_proxy_domain_list"
    const val PREF_DOMAIN_SPLIT_TUNNELING_ENABLED = "pref_domain_split_tunneling_enabled"
    const val PREF_DOMAIN_WHITELIST_MODE = "pref_domain_whitelist_mode"

    /** Custom subscriptions */
    const val PREF_USE_BUILTIN_SUB = "pref_use_builtin_sub"
    const val PREF_CUSTOM_SUB_URLS = "pref_custom_sub_urls" // JSON array of custom sub configs
    const val PREF_REMOVED_CUSTOM_SUB_IDS = "pref_removed_custom_sub_ids" // JSON array of removed sub IDs
    const val PREF_ONBOARDING_PURPOSE_SHOWN = "pref_onboarding_purpose_shown_v1_2_7" // Флаг разового показа опросника сценария (обновлен для v1.2.7)
    const val PREF_CURRENT_APP_SCENARIO = "pref_current_app_scenario" // Текущий выбранный сценарий (AppScenario.name)
    const val PREF_FILTER_INSECURE_PROFILES = "pref_filter_insecure_profiles" // Удалять/фильтровать небезопасные профили

    /** v2w-core settings */
    const val PREF_V2W_CORE_ENABLED = "pref_v2w_core_enabled"
    const val PREF_V2W_CORE_CONCURRENCY = "pref_v2w_core_concurrency"
    const val PREF_V2W_TCP_CONCURRENCY = "pref_v2w_tcp_concurrency"
    const val PREF_V2W_FULL_VERIFY_MODE = "pref_v2w_full_verify_mode"
    const val PREF_V2W_CORE_FALLBACK = "pref_v2w_core_fallback"
    const val PREF_V2W_CORE_MIGRATION_V1 = "v2w_core_default_enabled_migrated_v1"

    /** Cache keys. */
    const val CACHE_SUBSCRIPTION_ID = "cache_subscription_id"
    const val CACHE_KEYWORD_FILTER = "cache_keyword_filter"
    const val PREF_VIP_CACHE = "pref_vip_cache_list"

    /** Кэш последнего подключённого сервера.
     *  Если с последнего включения VPN прошло меньше LAST_SERVER_CACHE_TTL_MS,
     *  повторное нажатие «Подключить» сразу использует этот сервер без SmartConnect. */
    const val PREF_LAST_CONNECTED_SERVER = "pref_last_connected_server"
    const val PREF_LAST_CONNECT_TIME = "pref_last_connect_time"
    const val LAST_SERVER_CACHE_TTL_MS = 60 * 60 * 1000L // 1 час

    /** Protocol identifiers. */
    const val PROTOCOL_FREEDOM = "freedom"

    /** Broadcast actions. */
    const val BROADCAST_ACTION_SERVICE = "$ANG_PACKAGE.action.service"
    const val BROADCAST_ACTION_ACTIVITY = "$ANG_PACKAGE.action.activity"
    const val BROADCAST_ACTION_WIDGET_CLICK = "$ANG_PACKAGE.action.widget.click"

    /** External automation actions (MacroDroid / Automate / Tasker). */
    const val PREF_EXTERNAL_CONTROL_ENABLED = "pref_external_control_enabled"
    const val PREF_VPN_LOCKDOWN_ACTIVE = "pref_vpn_lockdown_active"
    const val EXTRA_EXTERNAL_TOKEN = "extra_external_token"
    const val TASKER_EXTRA_BUNDLE_TOKEN = "tasker_extra_bundle_token"
    const val ACTION_EXTERNAL_CONNECT = "$ANG_PACKAGE.action.CONNECT"
    const val ACTION_EXTERNAL_DISCONNECT = "$ANG_PACKAGE.action.DISCONNECT"
    const val ACTION_EXTERNAL_TOGGLE = "$ANG_PACKAGE.action.TOGGLE"
    const val ACTION_EXTERNAL_SWITCH_SERVER = "$ANG_PACKAGE.action.SWITCH_SERVER"

    /** Tasker extras. */
    const val TASKER_EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val TASKER_EXTRA_STRING_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
    const val TASKER_EXTRA_BUNDLE_SWITCH = "tasker_extra_bundle_switch"
    const val TASKER_EXTRA_BUNDLE_GUID = "tasker_extra_bundle_guid"
    const val TASKER_EXTRA_BUNDLE_ACTION = "tasker_extra_bundle_action"
    const val TASKER_DEFAULT_GUID = "Default"
    const val TASKER_ACTION_CONNECT = "connect"
    const val TASKER_ACTION_DISCONNECT = "disconnect"
    const val TASKER_ACTION_TOGGLE = "toggle"
    const val TASKER_ACTION_SWITCH = "switch"
    const val TASKER_ACTION_CONNECT_SERVER = "connect_server"

    /** Tags for different proxy modes. */
    const val TAG_PROXY = "proxy"
    const val TAG_DIRECT = "direct"
    const val TAG_BLOCKED = "block"
    const val TAG_FRAGMENT = "fragment"
    const val TAG_DNS = "dns-module"
    const val TAG_DOMESTIC_DNS = "domestic-dns"
    const val TAG_BALANCER = "proxy-round"

    /** Network-related constants. */
    const val UPLINK = "uplink"
    const val DOWNLINK = "downlink"

    /** URLs for various resources. */
    const val GITHUB_URL = "https://github.com"
    const val GITHUB_RAW_URL = "https://raw.githubusercontent.com"
    const val GITHUB_DOWNLOAD_URL = "$GITHUB_URL/%s/releases/latest/download"
    const val ANDROID_PACKAGE_NAME_LIST_URL = "$GITHUB_RAW_URL/2dust/androidpackagenamelist/master/proxy.txt"
    const val APP_URL = "$GITHUB_URL/2dust/v2rayNG"
    const val APP_API_URL = "https://api.github.com/repos/NullCoreDeveloper/v2whitelist/releases"
    const val APP_ISSUES_URL = "$APP_URL/issues"
    const val APP_WIKI_MODE = "$APP_URL/wiki/Mode"
    const val APP_PRIVACY_POLICY = "$GITHUB_RAW_URL/2dust/v2rayNG/master/CR.md"
    const val APP_PROMOTION_URL = "aHR0cHM6Ly85LjIzNDQ1Ni54eXovYWJjLmh0bWw="
    const val TG_CHANNEL_URL = "https://t.me/github_2dust"
    const val DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    const val DELAY_TEST_URL2 = "https://www.google.com/generate_204"
//    const val IP_API_URL = "https://speed.cloudflare.com/meta"
    const val IP_API_URL = "https://api.ip.sb/geoip"

    /** DNS server addresses. */
    const val DNS_PROXY = "1.1.1.1"
    const val DNS_DIRECT = "77.88.8.8"
    const val DNS_VPN = "1.1.1.1"
    const val GEOSITE_PRIVATE = "geosite:private"
    const val GEOSITE_CN = "geosite:cn"
    const val GEOIP_PRIVATE = "geoip:private"
    const val GEOIP_CN = "geoip:cn"

    /** Ports and addresses for various services. */
    const val PORT_LOCAL_DNS = "10853"
    const val PORT_SOCKS = "10808"
    const val WIREGUARD_LOCAL_ADDRESS_V4 = "172.16.0.2/32"
    const val WIREGUARD_LOCAL_ADDRESS_V6 = "2606:4700:110:8f81:d551:a0:532e:a2b3/128"
    const val WIREGUARD_LOCAL_MTU = "1420"
    const val LOOPBACK = "127.0.0.1"

    /** Message constants for communication. */
    const val MSG_REGISTER_CLIENT = 1
    const val MSG_STATE_RUNNING = 11
    const val MSG_STATE_NOT_RUNNING = 12
    const val MSG_UNREGISTER_CLIENT = 2
    const val MSG_STATE_START = 3
    const val MSG_STATE_START_SUCCESS = 31
    const val MSG_STATE_START_FAILURE = 32
    const val MSG_STATE_STOP = 4
    const val MSG_STATE_STOP_SUCCESS = 41
    const val MSG_STATE_RESTART = 5
    const val MSG_STATE_SWITCH_SERVER = 51
    const val MSG_MULTI_TUNNEL_SWITCH = 52
    const val MSG_MULTI_TUNNEL_SWITCH_FAILED = 53
    const val MSG_STATE_RELOAD_SERVER_LIST = 62
    const val MSG_MEASURE_DELAY = 6
    const val MSG_MEASURE_DELAY_SUCCESS = 61
    const val MSG_MEASURE_CONFIG = 7
    const val MSG_MEASURE_CONFIG_SUCCESS = 71
    const val MSG_MEASURE_CONFIG_CANCEL = 72
    const val MSG_MEASURE_CONFIG_NOTIFY = 73
    const val MSG_MEASURE_CONFIG_FINISH = 74
    const val MSG_UI_STATUS_UPDATE = 80
    const val MSG_GEEK_LOG = 81
    const val MSG_NETWORK_AUDIT_LOG = 82
    /** Пауза VPN (сохранить guid, остановить сервис) */
    const val MSG_STATE_PAUSE = 91
    /** Возобновить VPN (восстановить сохранённый guid и поднять туннель) */
    const val MSG_STATE_RESUME = 92

    /** Notification channel IDs and names. */
    const val RAY_NG_CHANNEL_ID = "RAY_NG_M_CH_ID"
    const val RAY_NG_CHANNEL_NAME = "v2rayNG Background Service"
    const val SUBSCRIPTION_UPDATE_CHANNEL = "subscription_update_channel"
    const val SUBSCRIPTION_UPDATE_CHANNEL_NAME = "Subscription Update Service"
    const val SCANNING_CHANNEL_ID = "probel_scanning_channel"
    const val SCANNING_CHANNEL_NAME = "Поиск лучшего сервера"
    const val NOTIFICATION_ID_SCANNING = 42

    /** Protocols Scheme **/
    const val VMESS = "vmess://"
    const val CUSTOM = ""
    const val SHADOWSOCKS = "ss://"
    const val SOCKS = "socks://"
    const val HTTP = "http://"
    const val VLESS = "vless://"
    const val TROJAN = "trojan://"
    const val WIREGUARD = "wireguard://"
    const val TUIC = "tuic://"
    const val HYSTERIA = "hysteria://"
    const val HYSTERIA2 = "hysteria2://"
    const val HY2 = "hy2://"

    /** Give a good name to this, IDK*/
    const val VPN = "VPN"
    const val VPN_MTU = 1400

    /** hev-sock5-tunnel read-write-timeout value */
    const val HEVTUN_RW_TIMEOUT = "300,60"

    // Google API rule constants
    const val GOOGLEAPIS_CN_DOMAIN = "domain:googleapis.cn"
    const val GOOGLEAPIS_COM_DOMAIN = "googleapis.com"

    // Android Private DNS constants
    const val DNS_DNSPOD_DOMAIN = "dot.pub"
    const val DNS_ALIDNS_DOMAIN = "dns.alidns.com"
    const val DNS_CLOUDFLARE_ONE_DOMAIN = "one.one.one.one"
    const val DNS_CLOUDFLARE_DNS_COM_DOMAIN = "dns.cloudflare.com"
    const val DNS_CLOUDFLARE_DNS_DOMAIN = "cloudflare-dns.com"
    const val DNS_GOOGLE_DOMAIN = "dns.google"
    const val DNS_QUAD9_DOMAIN = "dns.quad9.net"
    const val DNS_YANDEX_DOMAIN = "common.dot.dns.yandex.net"

    const val DEFAULT_PORT = 443
    const val DEFAULT_SECURITY = "auto"
    const val DEFAULT_LEVEL = 8
    const val DEFAULT_NETWORK = "tcp"
    const val TLS = "tls"
    const val REALITY = "reality"
    const val HEADER_TYPE_HTTP = "http"

    val DNS_ALIDNS_ADDRESSES = arrayListOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1")
    val DNS_CLOUDFLARE_ONE_ADDRESSES = arrayListOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
    val DNS_CLOUDFLARE_DNS_COM_ADDRESSES = arrayListOf("104.16.132.229", "104.16.133.229", "2606:4700::6810:84e5", "2606:4700::6810:85e5")
    val DNS_CLOUDFLARE_DNS_ADDRESSES = arrayListOf("104.16.248.249", "104.16.249.249", "2606:4700::6810:f8f9", "2606:4700::6810:f9f9")
    val DNS_DNSPOD_ADDRESSES = arrayListOf("1.12.12.12", "120.53.53.53")
    val DNS_GOOGLE_ADDRESSES = arrayListOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844")
    val DNS_QUAD9_ADDRESSES = arrayListOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9")
    val DNS_YANDEX_ADDRESSES = arrayListOf("77.88.8.8", "77.88.8.1", "2a02:6b8::feed:0ff", "2a02:6b8:0:1::feed:0ff")

    //minimum list https://serverfault.com/a/304791
    val ROUTED_IP_LIST = arrayListOf(
        "0.0.0.0/5",
        "8.0.0.0/7",
        "11.0.0.0/8",
        "12.0.0.0/6",
        "16.0.0.0/4",
        "32.0.0.0/3",
        "64.0.0.0/2",
        "128.0.0.0/3",
        "160.0.0.0/5",
        "168.0.0.0/6",
        "172.0.0.0/12",
        "172.32.0.0/11",
        "172.64.0.0/10",
        "172.128.0.0/9",
        "173.0.0.0/8",
        "174.0.0.0/7",
        "176.0.0.0/4",
        "192.0.0.0/9",
        "192.128.0.0/11",
        "192.160.0.0/13",
        "192.169.0.0/16",
        "192.170.0.0/15",
        "192.172.0.0/14",
        "192.176.0.0/12",
        "192.192.0.0/10",
        "193.0.0.0/8",
        "194.0.0.0/7",
        "196.0.0.0/6",
        "200.0.0.0/5",
        "208.0.0.0/4",
        "240.0.0.0/4"
    )

    val PRIVATE_IP_LIST = arrayListOf(
        "0.0.0.0/8",
        "10.0.0.0/8",
        "127.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "169.254.0.0/16",
        "224.0.0.0/4"
    )

    val GEO_FILES_SOURCES = arrayListOf(
        "runetfreedom/russia-v2ray-rules-dat",
        "Loyalsoldier/v2ray-rules-dat",
        "Chocolate4U/Iran-v2ray-rules"
    )

}
