package v2wscanner

import (
	"bufio"
	"context"
	"encoding/base64"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	core "github.com/kiktor/v2w-core"
	"github.com/kiktor/v2w-core/common/buf"
	xnet "github.com/kiktor/v2w-core/common/net"
	"github.com/kiktor/v2w-core/transport"
	"github.com/kiktor/v2w-core/transport/internet"
	"github.com/kiktor/v2w-core/transport/internet/reality"
	"github.com/kiktor/v2w-core/transport/internet/splithttp"
	"github.com/kiktor/v2w-core/transport/internet/stat"
	"github.com/kiktor/v2w-core/transport/internet/tls"
)

func TestDefaultScanOptionsAndPriority(t *testing.T) {
	def := DefaultScanOptions()
	if def.TCPConcurrency != 100 {
		t.Fatalf("expected default TCPConcurrency=100, got %d", def.TCPConcurrency)
	}
	if def.VerifyConcurrency != 35 {
		t.Fatalf("expected default VerifyConcurrency=35, got %d", def.VerifyConcurrency)
	}
	if mode := def.EffectiveCheckMode(); mode != "204" {
		t.Fatalf("expected default mode '204', got %q", mode)
	}

	// Endpoint E2E активен + сервисы активны -> конечный узел отключает проверку сервисов, режим "endpoint".
	withBoth := def
	withBoth.EndpointE2E = true
	withBoth.EndpointURL = "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443"
	withBoth.ServiceCheck = true
	withBoth.Services = []core.ServiceCheckSpec{
		{ID: "custom_1", Name: "MySite", URL: "http://example.com/", Enabled: true, IsCustom: true},
	}
	if mode := withBoth.EffectiveCheckMode(); mode != "endpoint" {
		t.Fatalf("expected mode 'endpoint' when endpoint disables services check, got %q", mode)
	}

	// Endpoint задан + сервисы активны, но EndpointE2E=false -> падает на "204" (сервисы не проверяются).
	endpointServicesNoE2E := withBoth
	endpointServicesNoE2E.EndpointE2E = false
	if mode := endpointServicesNoE2E.EffectiveCheckMode(); mode != "204" {
		t.Fatalf("expected mode '204' when endpoint is set without E2E (services disabled), got %q", mode)
	}

	// Endpoint E2E активен без сервисов -> режим "endpoint".
	endpointOnly := withBoth
	endpointOnly.ServiceCheck = false
	if mode := endpointOnly.EffectiveCheckMode(); mode != "endpoint" {
		t.Fatalf("expected mode 'endpoint' when services disabled, got %q", mode)
	}

	// Endpoint выключен, сервисы включены -> режим "services".
	servicesOnly := withBoth
	servicesOnly.EndpointURL = ""
	servicesOnly.EndpointE2E = false
	if mode := servicesOnly.EffectiveCheckMode(); mode != "services" {
		t.Fatalf("expected mode 'services', got %q", mode)
	}

	// Сервисы включены, но ни один элемент не активен -> откат на "204".
	noActiveServices := servicesOnly
	noActiveServices.Services[0].Enabled = false
	if mode := noActiveServices.EffectiveCheckMode(); mode != "204" {
		t.Fatalf("expected fallback to '204' when all services disabled, got %q", mode)
	}
}

func TestParseConfigsWithOptionsHeader(t *testing.T) {
	raw := `#v2w-opts:{"tcp_concurrency":50,"verify_concurrency":35,"endpoint_url":"vless://uuid@1.1.1.1:443","endpoint_e2e":false,"service_check":true,"services":[{"id":"discord","name":"Discord","url":"http://discord.com/api/v10/gateway","enabled":true,"isCustom":false}]}
vless://11111111-1111-1111-1111-111111111111@8.8.8.8:443?security=none#Node1
# comment should be ignored
vmess://eyJhZGQiOiI4LjguOC44IiwicG9ydCI6NDQzLCJpZCI6IjExMTExMTExLTExMTEtMTExMS0xMTExLTExMTExMTExMTExMSJ9`

	opts, links, hasHeader := ParseConfigsWithOptions(raw, 20)
	if !hasHeader {
		t.Fatal("expected hasHeader=true")
	}
	if opts.TCPConcurrency != 50 || opts.VerifyConcurrency != 35 {
		t.Fatalf("unexpected concurrencies: tcp=%d verify=%d", opts.TCPConcurrency, opts.VerifyConcurrency)
	}
	if opts.EffectiveCheckMode() != "204" {
		t.Fatalf("expected mode '204' when endpoint is set with endpoint_e2e=false, got %q", opts.EffectiveCheckMode())
	}
	if len(links) != 2 {
		t.Fatalf("expected 2 supported links, got %d", len(links))
	}

	// Без заголовка берется fallbackConcurrency и дефолт tcp=100.
	plainOpts, plainLinks, hasPlainHeader := ParseConfigsWithOptions("vless://abc@1.2.3.4:443#N", 35)
	if hasPlainHeader {
		t.Fatal("expected hasPlainHeader=false")
	}
	if plainOpts.TCPConcurrency != 100 || plainOpts.VerifyConcurrency != 35 {
		t.Fatalf("unexpected plain concurrencies: tcp=%d verify=%d", plainOpts.TCPConcurrency, plainOpts.VerifyConcurrency)
	}
	if len(plainLinks) != 1 {
		t.Fatalf("expected 1 link, got %d", len(plainLinks))
	}
}

type mockHTTPHandler struct {
	responder func(host, reqPath string) (status int, headers map[string]string, body string)
	calls     int32
}

func (m *mockHTTPHandler) Process(ctx context.Context, link *transport.Link, dialer internet.Dialer, target xnet.Destination) error {
	atomic.AddInt32(&m.calls, 1)

	// Связываем transport.Link с HTTP-сервером в памяти через goroutine.
	pr, pw := io.Pipe()
	go func() {
		defer pw.Close()
		for {
			mb, err := link.Reader.ReadMultiBuffer()
			if err != nil {
				return
			}
			for _, b := range mb {
				_, _ = pw.Write(b.Bytes())
				b.Release()
			}
		}
	}()

	req, err := http.ReadRequest(bufio.NewReader(pr))
	if err != nil {
		return err
	}
	status, hdrs, body := m.responder(target.Address.String(), req.URL.Path)
	var sb strings.Builder
	sb.WriteString(fmt.Sprintf("HTTP/1.1 %d OK\r\nContent-Length: %d\r\nConnection: close\r\n", status, len(body)))
	for k, v := range hdrs {
		sb.WriteString(fmt.Sprintf("%s: %s\r\n", k, v))
	}
	sb.WriteString("\r\n")
	sb.WriteString(body)

	_ = pr.Close()
	payload := []byte(sb.String())
	b := buf.New()
	_, _ = b.Write(payload)
	if err := link.Writer.WriteMultiBuffer(buf.MultiBuffer{b}); err != nil {
		return err
	}
	if c, ok := link.Writer.(io.Closer); ok {
		_ = c.Close()
	}
	return nil
}

type mockDialer struct{}

func (d *mockDialer) Dial(ctx context.Context, destination xnet.Destination) (stat.Connection, error) {
	return nil, fmt.Errorf("unexpected raw dial in mock")
}
func (d *mockDialer) DestIpAddress() xnet.IP { return nil }

func TestCheckServicesParallelAndCustomService(t *testing.T) {
	scanner := core.NewScanner()

	okHandler := &mockHTTPHandler{
		responder: func(host, reqPath string) (int, map[string]string, string) {
			if strings.Contains(host, "cloudflare.com") {
				return 200, nil, "fl=1\nloc=US\n"
			}
			return 200, nil, "ok"
		},
	}

	services := []core.ServiceCheckSpec{
		{ID: "custom_cf", Name: "WebHealth", URL: "http://cloudflare.com/health", Enabled: true, IsCustom: true},
		{ID: "custom_1", Name: "CustomAPI", URL: "http://example.org/health", Enabled: true, IsCustom: true},
		{ID: "disabled_1", Name: "DisabledSvc", URL: "http://disabled.org/health", Enabled: false, IsCustom: true},
	}

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	lat, err := scanner.CheckServicesParallel(ctx, okHandler, &mockDialer{}, services, 2*time.Second)
	if err != nil {
		t.Fatalf("expected all services ok, got error: %v", err)
	}
	if lat < 0 {
		t.Fatalf("expected non-negative latency, got %v", lat)
	}
	if atomic.LoadInt32(&okHandler.calls) != 2 {
		t.Fatalf("expected 2 parallel service calls, got %d", okHandler.calls)
	}

	// Один из сервисов возвращает 502 -> fail-fast должен вернуть ошибку с именем сервиса.
	failHandler := &mockHTTPHandler{
		responder: func(host, reqPath string) (int, map[string]string, string) {
			if strings.Contains(host, "example.org") {
				return 502, nil, "bad gateway"
			}
			return 200, nil, "fl=1\nloc=DE\n"
		},
	}
	_, failErr := scanner.CheckServicesParallel(ctx, failHandler, &mockDialer{}, services, 2*time.Second)
	if failErr == nil || !strings.Contains(failErr.Error(), "CustomAPI") {
		t.Fatalf("expected fail-fast error mentioning CustomAPI, got %v", failErr)
	}
}

func TestNewChainDialerCtxAvoidsRecursion(t *testing.T) {
	var outerCalls int32
	outerHandler := &mockHTTPHandler{
		responder: func(host, reqPath string) (int, map[string]string, string) {
			atomic.AddInt32(&outerCalls, 1)
			return 204, nil, ""
		},
	}

	parentCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	chainedCtx := core.NewChainDialerCtx(parentCtx, outerHandler, &mockDialer{})
	ctxDialer := internet.DialerFromContext(chainedCtx)
	if ctxDialer == nil {
		t.Fatal("expected ContextDialer to be installed")
	}

	// Эмулируем внутренний dial через DialSystem -> должен дернуться ContextDialer -> outerHandler.Process.
	conn, err := internet.DialSystem(chainedCtx, xnet.TCPDestination(xnet.DomainAddress("cp.cloudflare.com"), 80), nil)
	if err != nil {
		t.Fatalf("DialSystem through chain failed: %v", err)
	}
	defer conn.Close()

	_, _ = conn.Write([]byte("GET /generate_204 HTTP/1.1\r\nHost: cp.cloudflare.com\r\nConnection: close\r\n\r\n"))
	respBytes, _ := io.ReadAll(conn)
	if !strings.Contains(string(respBytes), "204") {
		t.Fatalf("expected 204 response from chained outer handler, got %q", string(respBytes))
	}
	if atomic.LoadInt32(&outerCalls) != 1 {
		t.Fatalf("expected exactly 1 call to outerHandler, got %d", outerCalls)
	}
}

func TestShouldRetryWithFragmentSkipsHTTPStatusErrors(t *testing.T) {
	tlsCand := parsedCandidate{
		stream: &internet.MemoryStreamConfig{SecurityType: "tls"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("example.com"), 443),
	}
	if shouldRetryWithFragment(&core.HTTPStatusError{StatusCode: 301, WantCode: 204}, tlsCand) {
		t.Fatal("expected HTTPStatusError not to trigger TLS fragmentation retries")
	}
	if !shouldRetryWithFragment(fmt.Errorf("tls handshake timeout"), tlsCand) {
		t.Fatal("expected TLS handshake error on TCP+TLS node to allow fragmentation retry")
	}
	udpCand := parsedCandidate{
		stream: &internet.MemoryStreamConfig{SecurityType: "tls"},
		dest:   xnet.UDPDestination(xnet.DomainAddress("example.com"), 443),
	}
	if shouldRetryWithFragment(fmt.Errorf("timeout"), udpCand) {
		t.Fatal("expected UDP candidate not to trigger TCP/TLS fragmentation retry")
	}
}

func TestParseNodeURLVlessPQEncryption(t *testing.T) {
	key := make([]byte, 32)
	for i := range key {
		key[i] = byte(i + 1)
	}
	b64Key := base64.RawURLEncoding.EncodeToString(key)
	link := fmt.Sprintf("vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?encryption=mlkem768x25519plus.native.0rtt.%s&security=reality&pbk=%s&sni=example.com#PQ", b64Key, b64Key)

	cfg, stream, _, err := ParseNodeURL(link)
	if err != nil {
		t.Fatalf("ParseNodeURL failed for PQ encryption: %v", err)
	}
	handler, err := BuildProxyHandler(cfg, stream)
	if err != nil || handler == nil {
		t.Fatalf("BuildProxyHandler failed for PQ encryption: %v", err)
	}
}

func TestParseVmessURLWithFragmentAndDefaultChromeFP(t *testing.T) {
	rawJSON := `{"v":"2","ps":"","add":"1.2.3.4","port":"443","id":"11111111-1111-1111-1111-111111111111","aid":"0","net":"ws","type":"none","host":"cdn.example.com","path":"/ws","tls":"tls","sni":"cdn.example.com"}`
	encoded := base64.StdEncoding.EncodeToString([]byte(rawJSON))
	link := "vmess://" + encoded + "#%D0%A1%D0%A8%D0%90"

	_, stream, _, err := ParseNodeURL(link)
	if err != nil {
		t.Fatalf("ParseNodeURL failed for vmess with fragment: %v", err)
	}
	tlsCfg, ok := stream.SecuritySettings.(*tls.Config)
	if !ok {
		t.Fatalf("expected *tls.Config, got %T", stream.SecuritySettings)
	}
	if tlsCfg.Fingerprint != "chrome" {
		t.Fatalf("expected default chrome fingerprint for vmess tls, got %q", tlsCfg.Fingerprint)
	}
}

func TestParseNodeURLDefaultChromeFingerprint(t *testing.T) {
	key := base64.RawURLEncoding.EncodeToString(make([]byte, 32))
	cases := []struct {
		name string
		link string
	}{
		{"vless-tls", "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=tls&sni=example.com#VlessTLS"},
		{"vless-reality", "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=reality&pbk=" + key + "&sni=example.com#VlessReality"},
		{"trojan-tls", "trojan://secret@1.2.3.4:443?security=tls&sni=example.com#TrojanTLS"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, stream, _, err := ParseNodeURL(tc.link)
			if err != nil {
				t.Fatalf("ParseNodeURL failed: %v", err)
			}
			switch sec := stream.SecuritySettings.(type) {
			case *tls.Config:
				if sec.Fingerprint != "chrome" {
					t.Fatalf("expected default chrome fingerprint, got %q", sec.Fingerprint)
				}
			case *reality.Config:
				if sec.Fingerprint != "chrome" {
					t.Fatalf("expected default chrome fingerprint, got %q", sec.Fingerprint)
				}
			default:
				t.Fatalf("unexpected SecuritySettings type %T", stream.SecuritySettings)
			}
		})
	}
}

func TestParseNodeURLXHTTPExtra(t *testing.T) {
	extra := url.QueryEscape(`{"noSSEHeader":true,"xmux":{"maxConnections":1}}`)
	link := "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=tls&sni=example.com&type=xhttp&path=%2F&mode=auto&extra=" + extra + "#XHTTP"

	_, stream, _, err := ParseNodeURL(link)
	if err != nil {
		t.Fatalf("ParseNodeURL failed for xhttp extra: %v", err)
	}
	shCfg, ok := stream.ProtocolSettings.(*splithttp.Config)
	if !ok {
		t.Fatalf("expected *splithttp.Config, got %T", stream.ProtocolSettings)
	}
	if !shCfg.NoSSEHeader {
		t.Fatal("expected NoSSEHeader=true from extra JSON")
	}
	if shCfg.Xmux == nil || shCfg.Xmux.MaxConnections == nil || shCfg.Xmux.MaxConnections.From != 1 || shCfg.Xmux.MaxConnections.To != 1 {
		t.Fatalf("expected Xmux.MaxConnections=1..1, got %+v", shCfg.Xmux)
	}
}

func TestBuildProxyHandlerVMessAndSS2022(t *testing.T) {
	vmessJSON := `{"v":"2","ps":"VMessTest","add":"1.2.3.4","port":"443","id":"11111111-1111-1111-1111-111111111111","aid":"0","net":"ws","type":"none","host":"cdn.example.com","path":"/","tls":"tls"}`
	vmessLink := "vmess://" + base64.StdEncoding.EncodeToString([]byte(vmessJSON)) + "#VM"
	cfg, stream, _, err := ParseNodeURL(vmessLink)
	if err != nil {
		t.Fatalf("ParseNodeURL failed for vmess: %v", err)
	}
	handler, err := BuildProxyHandler(cfg, stream)
	if err != nil || handler == nil {
		t.Fatalf("BuildProxyHandler failed for vmess: %v", err)
	}

	key32 := base64.StdEncoding.EncodeToString(make([]byte, 32))
	key16 := base64.StdEncoding.EncodeToString(make([]byte, 16))
	ssCases := []string{
		"ss://" + base64.RawURLEncoding.EncodeToString([]byte("2022-blake3-chacha20-poly1305:"+key32)) + "@1.2.3.4:8388#SS22ChaCha",
		"ss://" + base64.RawURLEncoding.EncodeToString([]byte("2022-blake3-aes-128-gcm:"+key16)) + "@1.2.3.4:8388#SS22AES128",
	}
	for _, link := range ssCases {
		scfg, sstream, _, serr := ParseNodeURL(link)
		if serr != nil {
			t.Fatalf("ParseNodeURL failed for %s: %v", link, serr)
		}
		shandler, herr := BuildProxyHandler(scfg, sstream)
		if herr != nil || shandler == nil {
			t.Fatalf("BuildProxyHandler failed for %s: %v", link, herr)
		}
	}
}

func TestHysteria2ExitNodeChainNoPanic(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			conn, acceptErr := ln.Accept()
			if acceptErr != nil {
				return
			}
			_ = conn.Close()
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	opts := ScanOptions{
		EndpointURL:       "hysteria2://secret@127.0.0.1:19999?security=tls&sni=example.com#ExitHy2",
		EndpointE2E:       true,
		DestURL:           "http://cp.cloudflare.com/generate_204",
		TimeoutSec:        1,
		TCPConcurrency:    2,
		VerifyConcurrency: 2,
	}
	links := []string{
		"vless://11111111-1111-1111-1111-111111111111@" + ln.Addr().String() + "?security=none#Transit",
	}

	var completed atomic.Bool
	RunScanPipeline(ctx, links, opts, ScanEventCallbacks{
		OnComplete: func(_, _, _ int64) {
			completed.Store(true)
		},
	})
	if !completed.Load() {
		t.Fatal("expected scan pipeline to complete without panicking")
	}
}

func TestParseNodeURLMissingUserinfoReturnsError(t *testing.T) {
	for _, raw := range []string{
		"hysteria2://example.com:443?sni=example.com#NoAuth",
		"vless://example.com:443?security=none#NoUUID",
	} {
		if _, _, _, err := ParseNodeURL(raw); err == nil {
			t.Fatalf("expected error for malformed URL without userinfo: %s", raw)
		}
	}
}
