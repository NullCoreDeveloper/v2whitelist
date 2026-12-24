package v2wscanner

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	stdnet "net"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	core "github.com/kiktor/v2w-core"
	"github.com/kiktor/v2w-core/common/net"
	"github.com/kiktor/v2w-core/common/session"
	"github.com/kiktor/v2w-core/proxy/hysteria"
	"github.com/kiktor/v2w-core/proxy/shadowsocks"
	"github.com/kiktor/v2w-core/proxy/shadowsocks_2022"
	"github.com/kiktor/v2w-core/proxy/trojan"
	vless_outbound "github.com/kiktor/v2w-core/proxy/vless/outbound"
	vmess_outbound "github.com/kiktor/v2w-core/proxy/vmess/outbound"
	"github.com/kiktor/v2w-core/transport/internet"
)

const OptionsPrefix = "#v2w-opts:"

// ScanOptions задаёт параметры двухступенчатого сканирования в v2w-core.
type ScanOptions struct {
	TCPConcurrency    int                     `json:"tcp_concurrency"`
	VerifyConcurrency int                     `json:"verify_concurrency"`
	TimeoutSec        int                     `json:"timeout_sec"`
	FragTimeoutSec    int                     `json:"frag_timeout_sec"`
	DialStartsPerSec  int                     `json:"dial_starts_per_sec,omitempty"` // 0 = авто max(60, VerifyConcurrency*2), <0 = выключен
	DialBurst         int                     `json:"dial_burst,omitempty"`          // размер стартового всплеска dialPacer (по умолчанию 8)
	HedgeDelayMs      int                     `json:"hedge_delay_ms,omitempty"`      // 0 = 900ms, <0 = выключить staggered hedging
	PreferredStrategy string                  `json:"preferred_strategy,omitempty"`  // "direct", "tcp", "record" (тёплый старт ранжирования стратегий)
	StrategySnapshot  *StrategySnapshot       `json:"strategy_snapshot,omitempty"`   // восстановление сохранённой статистики стратегий (БС/ЧС)
	EndpointURL       string                  `json:"endpoint_url"`
	EndpointE2E       bool                    `json:"endpoint_e2e"`
	ServiceCheck      bool                    `json:"service_check"`
	Services          []core.ServiceCheckSpec `json:"services"`
	DestURL           string                  `json:"dest_url"`
	BindInterface     string                  `json:"bind_interface,omitempty"`
	FirstOnly         bool                    `json:"first_only"`
	StreamMode        bool                    `json:"stream_mode"`
}

func applyBindInterface(stream *internet.MemoryStreamConfig, bindIface string) {
	iface := strings.TrimSpace(bindIface)
	if stream == nil || iface == "" {
		return
	}
	if stream.SocketSettings == nil {
		stream.SocketSettings = &internet.SocketConfig{
			DomainStrategy: internet.DomainStrategy_USE_IP4,
		}
	}
	stream.SocketSettings.Interface = iface
}

func precheckTCP(ctx context.Context, dest net.Destination, bindIface string) error {
	dialCtx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
	defer cancel()

	if iface := strings.TrimSpace(bindIface); iface != "" {
		conn, err := internet.DialSystem(dialCtx, dest, &internet.SocketConfig{
			DomainStrategy: internet.DomainStrategy_USE_IP4,
			Interface:      iface,
		})
		if err != nil {
			return err
		}
		_ = conn.Close()
		return nil
	}

	targetAddr := stdnet.JoinHostPort(dest.Address.String(), dest.Port.String())
	tcpDialer := stdnet.Dialer{Timeout: 2500 * time.Millisecond}
	network := "tcp"
	if dest.Address.Family().IsDomain() {
		network = "tcp4"
	}
	conn, err := tcpDialer.DialContext(dialCtx, network, targetAddr)
	if err != nil {
		return err
	}
	_ = conn.Close()
	return nil
}

type dnsResolveEntry struct {
	done chan struct{}
	ip   string
	err  error
}

// dnsResolveCache дедуплицирует DNS-запросы по домену и ограничивает их параллелизм семафором.
type dnsResolveCache struct {
	mu      sync.Mutex
	entries map[string]*dnsResolveEntry
	sem     chan struct{}
}

func newDNSResolveCache(maxConcurrent int) *dnsResolveCache {
	if maxConcurrent <= 0 {
		maxConcurrent = 24
	}
	return &dnsResolveCache{
		entries: make(map[string]*dnsResolveEntry),
		sem:     make(chan struct{}, maxConcurrent),
	}
}

func lookupIPv4(ctx context.Context, host string) (string, error) {
	ips, err := stdnet.DefaultResolver.LookupIP(ctx, "ip4", host)
	if err != nil {
		return "", err
	}
	if len(ips) == 0 {
		return "", fmt.Errorf("no ipv4 address for %s", host)
	}
	return ips[0].String(), nil
}

func (d *dnsResolveCache) ResolveIPv4(
	ctx context.Context,
	host string,
	lookupFn func(context.Context, string) (string, error),
) (string, error) {
	key := strings.ToLower(strings.TrimSpace(host))
	d.mu.Lock()
	if existing, ok := d.entries[key]; ok {
		d.mu.Unlock()
		select {
		case <-existing.done:
			return existing.ip, existing.err
		case <-ctx.Done():
			return "", ctx.Err()
		}
	}
	entry := &dnsResolveEntry{done: make(chan struct{})}
	d.entries[key] = entry
	d.mu.Unlock()

	select {
	case d.sem <- struct{}{}:
	case <-ctx.Done():
		err := ctx.Err()
		d.mu.Lock()
		delete(d.entries, key)
		d.mu.Unlock()
		entry.err = err
		close(entry.done)
		return "", err
	}

	dnsCtx, cancel := context.WithTimeout(ctx, 2*time.Second)
	ip, err := lookupFn(dnsCtx, key)
	cancel()
	<-d.sem

	entry.ip = ip
	entry.err = err
	close(entry.done)

	if ctx.Err() != nil {
		d.mu.Lock()
		delete(d.entries, key)
		d.mu.Unlock()
	}
	return ip, err
}

type tcpPrecheckEntry struct {
	done chan struct{}
	err  error
}

// tcpPrecheckCache дедуплицирует TCP pre-check по паре host:port + bindIface и кэширует DNS-резолв.
type tcpPrecheckCache struct {
	mu       sync.Mutex
	entries  map[string]*tcpPrecheckEntry
	dnsCache *dnsResolveCache
	lookupFn func(context.Context, string) (string, error)
}

func newTCPPrecheckCache() *tcpPrecheckCache {
	return &tcpPrecheckCache{
		entries:  make(map[string]*tcpPrecheckEntry),
		dnsCache: newDNSResolveCache(24),
		lookupFn: lookupIPv4,
	}
}

func tcpPrecheckCacheKey(dest net.Destination, bindIface string) string {
	return strings.ToLower(strings.TrimSpace(dest.Address.String())) + ":" + dest.Port.String() + "|" + strings.TrimSpace(bindIface)
}

func (c *tcpPrecheckCache) Check(
	ctx context.Context,
	dest net.Destination,
	bindIface string,
	dialFn func(context.Context, net.Destination, string) error,
) error {
	key := tcpPrecheckCacheKey(dest, bindIface)
	c.mu.Lock()
	if existing, ok := c.entries[key]; ok {
		c.mu.Unlock()
		select {
		case <-existing.done:
			return existing.err
		case <-ctx.Done():
			return ctx.Err()
		}
	}
	entry := &tcpPrecheckEntry{done: make(chan struct{})}
	c.entries[key] = entry
	c.mu.Unlock()

	dialDest := dest
	var err error
	if dest.Address.Family().IsDomain() && c.dnsCache != nil && c.lookupFn != nil {
		var ip string
		ip, err = c.dnsCache.ResolveIPv4(ctx, dest.Address.String(), c.lookupFn)
		if err == nil && ip != "" {
			dialDest = net.TCPDestination(net.ParseAddress(ip), dest.Port)
		}
	}
	if err == nil {
		err = dialFn(ctx, dialDest, bindIface)
	}
	entry.err = err
	close(entry.done)

	if ctx.Err() != nil {
		c.mu.Lock()
		delete(c.entries, key)
		c.mu.Unlock()
	}
	return err
}

type fragRaceResult struct {
	mode    internet.FragmentMode
	tag     string
	delayMs int64
	err     error
}

// raceFragmentStrategies запускает FragmentTCP и FragmentRecord параллельно с общим таймаутом
// и отменяет проигравшую стратегию сразу после первого успешного ответа.
func raceFragmentStrategies(
	ctx context.Context,
	timeout time.Duration,
	tryFn func(fragCtx context.Context, mode internet.FragmentMode) (int64, error),
) (fragRaceResult, bool) {
	if ctx.Err() != nil {
		return fragRaceResult{}, false
	}
	if timeout <= 0 {
		timeout = 4 * time.Second
	}
	steps := []struct {
		mode internet.FragmentMode
		tag  string
	}{
		{internet.FragmentTCP, "tcp"},
		{internet.FragmentRecord, "record"},
	}

	fragCtx, cancelFrag := context.WithTimeout(ctx, timeout)
	defer cancelFrag()

	resCh := make(chan fragRaceResult, len(steps))
	for _, st := range steps {
		st := st
		go func() {
			sCtx := internet.ContextWithFragment(fragCtx, st.mode)
			delayMs, err := tryFn(sCtx, st.mode)
			resCh <- fragRaceResult{
				mode:    st.mode,
				tag:     st.tag,
				delayMs: delayMs,
				err:     err,
			}
		}()
	}

	var lastErr error
	for i := 0; i < len(steps); i++ {
		res := <-resCh
		if res.err == nil {
			cancelFrag()
			return res, true
		}
		lastErr = res.err
	}
	return fragRaceResult{err: lastErr}, false
}

// dialPacer сглаживает стартовые всплески проверок без фоновых горутин.
type dialPacer struct {
	mu       sync.Mutex
	interval time.Duration
	burst    time.Duration
	next     time.Time
}

func newDialPacer(startsPerSec int, burst int) *dialPacer {
	if startsPerSec <= 0 {
		return nil
	}
	if burst <= 0 {
		burst = 8
	}
	interval := time.Second / time.Duration(startsPerSec)
	if interval <= 0 {
		interval = time.Millisecond
	}
	return &dialPacer{
		interval: interval,
		burst:    time.Duration(burst-1) * interval,
	}
}

func (p *dialPacer) Wait(ctx context.Context) error {
	if p == nil {
		return ctx.Err()
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}

	p.mu.Lock()
	now := time.Now()
	earliest := now.Add(-p.burst)
	if p.next.Before(earliest) {
		p.next = earliest
	}
	scheduled := p.next
	p.next = scheduled.Add(p.interval)
	p.mu.Unlock()

	wait := scheduled.Sub(now)
	if wait <= 0 {
		return nil
	}
	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case <-timer.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

type hedgedOutcome[T any] struct {
	value   T
	fragTag string
	mode    internet.FragmentMode
	err     error
}

// runHedgedVerify запускает Staggered Hedging в дефолтном порядке [direct, tcp, record].
func runHedgedVerify[T any](
	ctx context.Context,
	directTimeout time.Duration,
	fragTimeout time.Duration,
	hedgeDelay time.Duration,
	canFrag bool,
	shouldRetry func(error) bool,
	directFn func(context.Context) (T, error),
	fragFn func(context.Context, internet.FragmentMode) (T, error),
) hedgedOutcome[T] {
	return runHedgedVerifyOrdered(
		ctx,
		defaultStrategyOrder,
		nil,
		directTimeout,
		fragTimeout,
		hedgeDelay,
		canFrag,
		shouldRetry,
		directFn,
		fragFn,
		nil,
	)
}

// runHedgedVerifyOrdered реализует Staggered Hedging (Happy Eyeballs) с произвольным порядком стратегий
// от strategyRanker:
// 1) T=0 стартует primary (order[0]).
// 2) Если primary отвечает успешно — хеджи вообще не запускаются, обновляется ranker.
// 3) Если primary упал с ошибкой, пригодной для фрагментации, или молчит hedgeDelay —
//    параллельно запускаются order[1] и order[2]; первый успех отменяет остальные.
func runHedgedVerifyOrdered[T any](
	ctx context.Context,
	order [strategyCount]scanStrategy,
	ranker *strategyRanker,
	directTimeout time.Duration,
	fragTimeout time.Duration,
	hedgeDelay time.Duration,
	canFrag bool,
	shouldRetry func(error) bool,
	directFn func(context.Context) (T, error),
	fragFn func(context.Context, internet.FragmentMode) (T, error),
	delayOf func(T) int64,
) hedgedOutcome[T] {
	if directTimeout <= 0 {
		directTimeout = 6 * time.Second
	}
	if fragTimeout <= 0 {
		fragTimeout = 4 * time.Second
	}

	callStrat := func(sCtx context.Context, st scanStrategy) (T, error) {
		if st == strategyDirect {
			return directFn(sCtx)
		}
		return fragFn(internet.ContextWithFragment(sCtx, st.mode()), st.mode())
	}

	recordOutcome := func(st scanStrategy, ok bool, val T) {
		if ranker == nil {
			return
		}
		var dMs int64
		if ok && delayOf != nil {
			dMs = delayOf(val)
		}
		ranker.Record(st, ok, dMs)
	}

	if !canFrag {
		dCtx, cancelD := context.WithTimeout(ctx, directTimeout)
		val, err := directFn(dCtx)
		cancelD()
		if err == nil {
			return hedgedOutcome[T]{value: val}
		}
		return hedgedOutcome[T]{err: err}
	}

	if hedgeDelay <= 0 {
		primary := order[0]
		pTimeout := directTimeout
		if primary != strategyDirect {
			pTimeout = fragTimeout
		}
		pCtx, cancelP := context.WithTimeout(ctx, pTimeout)
		startT := time.Now()
		val, err := callStrat(pCtx, primary)
		cancelP()
		if err == nil {
			recordOutcome(primary, true, val)
			return hedgedOutcome[T]{value: val, fragTag: primary.fragTag(), mode: primary.mode()}
		}
		recordOutcome(primary, false, val)
		if ctx.Err() == nil && (shouldRetry == nil || shouldRetry(err)) {
			hTimeout := fragTimeout
			if order[1] == strategyDirect || order[2] == strategyDirect {
				if directTimeout > hTimeout {
					hTimeout = directTimeout
				}
			}
			hCtx, cancelH := context.WithTimeout(ctx, hTimeout)
			defer cancelH()
			resCh := make(chan hedgedOutcome[T], 2)
			for _, st := range []scanStrategy{order[1], order[2]} {
				st := st
				go func() {
					v, sErr := callStrat(hCtx, st)
					resCh <- hedgedOutcome[T]{value: v, fragTag: st.fragTag(), mode: st.mode(), err: sErr}
				}()
			}
			for i := 0; i < 2; i++ {
				res := <-resCh
				if res.err == nil {
					cancelH()
					st := strategyDirect
					if res.fragTag == "tcp" {
						st = strategyFragTCP
					} else if res.fragTag == "record" {
						st = strategyFragRecord
					}
					recordOutcome(st, true, res.value)
					return res
				}
			}
		}
		_ = startT
		return hedgedOutcome[T]{err: err}
	}

	allCtx, cancelAll := context.WithCancel(ctx)
	defer cancelAll()

	type taggedResult struct {
		strat scanStrategy
		out   hedgedOutcome[T]
	}
	resCh := make(chan taggedResult, strategyCount)

	primary := order[0]
	primaryTimeout := directTimeout
	if primary != strategyDirect && fragTimeout > primaryTimeout {
		primaryTimeout = fragTimeout
	}
	go func() {
		pCtx, cancelP := context.WithTimeout(allCtx, primaryTimeout)
		defer cancelP()
		v, pErr := callStrat(pCtx, primary)
		resCh <- taggedResult{
			strat: primary,
			out:   hedgedOutcome[T]{value: v, fragTag: primary.fragTag(), mode: primary.mode(), err: pErr},
		}
	}()

	launchHedges := func() {
		for _, st := range []scanStrategy{order[1], order[2]} {
			st := st
			stTimeout := fragTimeout
			if st == strategyDirect {
				stTimeout = directTimeout
			}
			go func() {
				hCtx, cancelH := context.WithTimeout(allCtx, stTimeout)
				defer cancelH()
				v, hErr := callStrat(hCtx, st)
				resCh <- taggedResult{
					strat: st,
					out:   hedgedOutcome[T]{value: v, fragTag: st.fragTag(), mode: st.mode(), err: hErr},
				}
			}()
		}
	}

	timer := time.NewTimer(hedgeDelay)
	defer timer.Stop()

	expected := 1
	received := 0
	hedgesLaunched := false
	var directErr error
	var lastErr error

	for {
		if !hedgesLaunched {
			select {
			case tr := <-resCh:
				received++
				if tr.out.err == nil {
					cancelAll()
					recordOutcome(tr.strat, true, tr.out.value)
					return tr.out
				}
				recordOutcome(tr.strat, false, tr.out.value)
				if tr.strat == strategyDirect {
					directErr = tr.out.err
				}
				lastErr = tr.out.err
				if tr.strat == strategyDirect && shouldRetry != nil && !shouldRetry(tr.out.err) {
					cancelAll()
					return hedgedOutcome[T]{err: directErr}
				}
				if allCtx.Err() != nil {
					if directErr != nil {
						return hedgedOutcome[T]{err: directErr}
					}
					return hedgedOutcome[T]{err: lastErr}
				}
				timer.Stop()
				hedgesLaunched = true
				expected += 2
				launchHedges()
			case <-timer.C:
				if allCtx.Err() != nil {
					return hedgedOutcome[T]{err: allCtx.Err()}
				}
				hedgesLaunched = true
				expected += 2
				launchHedges()
			case <-ctx.Done():
				cancelAll()
				return hedgedOutcome[T]{err: ctx.Err()}
			}
			continue
		}

		tr := <-resCh
		received++
		if tr.out.err == nil {
			cancelAll()
			recordOutcome(tr.strat, true, tr.out.value)
			return tr.out
		}
		recordOutcome(tr.strat, false, tr.out.value)
		if tr.strat == strategyDirect {
			directErr = tr.out.err
		}
		lastErr = tr.out.err
		if received >= expected {
			if directErr != nil {
				return hedgedOutcome[T]{err: directErr}
			}
			return hedgedOutcome[T]{err: lastErr}
		}
	}
}

// DefaultScanOptions возвращает стандартные настройки: 100 потоков TCP pre-check, 35 потоков проверки.
func DefaultScanOptions() ScanOptions {
	return ScanOptions{
		TCPConcurrency:    100,
		VerifyConcurrency: 35,
		TimeoutSec:        6,
		FragTimeoutSec:    4,
		DialBurst:         8,
		HedgeDelayMs:      900,
		DestURL:           "http://cp.cloudflare.com/generate_204",
	}
}

func (o *ScanOptions) normalize() {
	if o.TCPConcurrency <= 0 {
		o.TCPConcurrency = 100
	}
	if o.VerifyConcurrency <= 0 {
		o.VerifyConcurrency = 35
	}
	if o.TimeoutSec <= 0 {
		o.TimeoutSec = 6
	}
	if o.FragTimeoutSec <= 0 {
		o.FragTimeoutSec = 4
	}
	if o.DialBurst <= 0 {
		o.DialBurst = 8
	}
	if o.HedgeDelayMs == 0 {
		o.HedgeDelayMs = 900
	}
	if strings.TrimSpace(o.DestURL) == "" {
		o.DestURL = "http://cp.cloudflare.com/generate_204"
	}
}

// EffectiveDialRate возвращает целевой лимит стартов проверок в секунду (0 = без лимита).
func (o ScanOptions) EffectiveDialRate() int {
	if o.DialStartsPerSec < 0 {
		return 0
	}
	if o.DialStartsPerSec > 0 {
		return o.DialStartsPerSec
	}
	rate := o.VerifyConcurrency * 2
	if rate < 60 {
		rate = 60
	}
	return rate
}

// EffectiveDialBurst возвращает размер стартового всплеска dialPacer.
func (o ScanOptions) EffectiveDialBurst() int {
	if o.DialBurst > 0 {
		return o.DialBurst
	}
	return 8
}

// EffectiveHedgeDelay возвращает задержку до параллельного запуска фрагментации (0 = выключено).
func (o ScanOptions) EffectiveHedgeDelay() time.Duration {
	if o.HedgeDelayMs < 0 {
		return 0
	}
	if o.HedgeDelayMs == 0 {
		return 900 * time.Millisecond
	}
	return time.Duration(o.HedgeDelayMs) * time.Millisecond
}

// EnabledServices возвращает только включённые сервисы с непустым URL.
func (o ScanOptions) EnabledServices() []core.ServiceCheckSpec {
	var out []core.ServiceCheckSpec
	for _, svc := range o.Services {
		if svc.Enabled && strings.TrimSpace(svc.URL) != "" {
			out = append(out, svc)
		}
	}
	return out
}

// EffectiveCheckMode определяет режим проверки по приоритету настроек:
// - "endpoint": конечный узел задан и включена E2E-проверка 204 без сервисов (сервисы при конечном узле отключаются)
// - "services": проверка сервисов напрямую через внешний узел (только когда конечный узел не задан)
// - "204": стандартная проверка HTTP 204
func (o ScanOptions) EffectiveCheckMode() string {
	hasEndpoint := strings.TrimSpace(o.EndpointURL) != ""
	if hasEndpoint {
		if o.EndpointE2E {
			return "endpoint"
		}
		return "204"
	}
	hasServices := o.ServiceCheck && len(o.EnabledServices()) > 0
	if hasServices {
		return "services"
	}
	return "204"
}

func serviceCheckTimeout(timeoutSec int) time.Duration {
	perServiceTimeout := time.Duration(timeoutSec)*time.Second - 500*time.Millisecond
	if perServiceTimeout < 3500*time.Millisecond {
		perServiceTimeout = 3500 * time.Millisecond
	}
	return perServiceTimeout
}

// ParseConfigsWithOptions извлекает опциональный JSON-заголовок #v2w-opts:{...} и список поддерживаемых ссылок.
func ParseConfigsWithOptions(rawConfigs string, fallbackConcurrency int) (ScanOptions, []string, bool) {
	opts := DefaultScanOptions()
	if fallbackConcurrency > 0 {
		opts.VerifyConcurrency = fallbackConcurrency
	}
	hasHeader := false

	normalized := strings.ReplaceAll(rawConfigs, "\r\n", "\n")
	lines := strings.Split(normalized, "\n")
	var links []string

	for _, line := range lines {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, OptionsPrefix) && !hasHeader {
			jsonPart := strings.TrimSpace(strings.TrimPrefix(line, OptionsPrefix))
			if jsonPart != "" {
				var parsed ScanOptions
				if err := json.Unmarshal([]byte(jsonPart), &parsed); err == nil {
					if parsed.TCPConcurrency > 0 {
						opts.TCPConcurrency = parsed.TCPConcurrency
					}
					if parsed.VerifyConcurrency > 0 {
						opts.VerifyConcurrency = parsed.VerifyConcurrency
					}
					if parsed.TimeoutSec > 0 {
						opts.TimeoutSec = parsed.TimeoutSec
					}
					if parsed.FragTimeoutSec > 0 {
						opts.FragTimeoutSec = parsed.FragTimeoutSec
					}
					if parsed.DialStartsPerSec != 0 {
						opts.DialStartsPerSec = parsed.DialStartsPerSec
					}
					if parsed.DialBurst > 0 {
						opts.DialBurst = parsed.DialBurst
					}
					if parsed.HedgeDelayMs != 0 {
						opts.HedgeDelayMs = parsed.HedgeDelayMs
					}
					if strings.TrimSpace(parsed.PreferredStrategy) != "" {
						opts.PreferredStrategy = strings.TrimSpace(parsed.PreferredStrategy)
					}
					if parsed.StrategySnapshot != nil {
						opts.StrategySnapshot = parsed.StrategySnapshot
					}
					if strings.TrimSpace(parsed.DestURL) != "" {
						opts.DestURL = parsed.DestURL
					}
					opts.BindInterface = strings.TrimSpace(parsed.BindInterface)
					opts.EndpointURL = parsed.EndpointURL
					opts.EndpointE2E = parsed.EndpointE2E
					opts.ServiceCheck = parsed.ServiceCheck
					opts.Services = parsed.Services
					opts.FirstOnly = parsed.FirstOnly
					opts.StreamMode = parsed.StreamMode
					hasHeader = true
				}
			}
			continue
		}
		if IsSupportedNodeLink(line) {
			links = append(links, line)
		}
	}

	opts.normalize()
	return opts, links, hasHeader
}

// IsSupportedNodeLink проверяет, поддерживается ли схема конфигурации движком v2w-core.
func IsSupportedNodeLink(line string) bool {
	return strings.HasPrefix(line, "vless://") ||
		strings.HasPrefix(line, "vmess://") ||
		strings.HasPrefix(line, "hysteria2://") ||
		strings.HasPrefix(line, "hy2://") ||
		strings.HasPrefix(line, "trojan://") ||
		strings.HasPrefix(line, "ss://")
}

// BuildProxyHandler создаёт облегчённый ProxyHandler для распарсенной конфигурации.
func BuildProxyHandler(config any, stream *internet.MemoryStreamConfig) (core.ProxyHandler, error) {
	switch cfg := config.(type) {
	case *vless_outbound.Config:
		return vless_outbound.New(context.Background(), cfg)
	case *vmess_outbound.Config:
		return vmess_outbound.New(context.Background(), cfg)
	case *hysteria.ClientConfig:
		return hysteria.NewClient(session.ContextWithStreamSettings(context.Background(), stream), cfg)
	case *trojan.ClientConfig:
		return trojan.NewClient(context.Background(), cfg)
	case *shadowsocks.ClientConfig:
		return shadowsocks.NewClient(context.Background(), cfg)
	case *shadowsocks_2022.ClientConfig:
		return shadowsocks_2022.NewClient(context.Background(), cfg)
	default:
		return nil, fmt.Errorf("unsupported proxy config type %T", config)
	}
}

func parseTargetDest(destURL string) net.Destination {
	destHost := "cp.cloudflare.com"
	destPort := 80
	if parsedDest, err := url.Parse(strings.TrimSpace(destURL)); err == nil && parsedDest.Hostname() != "" {
		destHost = parsedDest.Hostname()
		if parsedDest.Port() != "" {
			if p, convErr := strconv.Atoi(parsedDest.Port()); convErr == nil {
				destPort = p
			}
		} else if strings.EqualFold(parsedDest.Scheme, "https") {
			destPort = 443
		}
	}
	return net.TCPDestination(net.DomainAddress(destHost), net.Port(destPort))
}

func appendQueryParam(linkStr, key, val string) string {
	u, err := url.Parse(linkStr)
	if err != nil {
		return linkStr
	}
	q := u.Query()
	q.Set(key, val)
	u.RawQuery = q.Encode()
	return u.String()
}

type parsedCandidate struct {
	link   string
	config any
	stream *internet.MemoryStreamConfig
	dest   net.Destination
}

// ScanEventCallbacks описывает потоковые события пайплайна сканирования.
type ScanEventCallbacks struct {
	OnSuccess  func(link string, delayMs int64, mode string, fragMode string)
	OnFailed   func(link string, reason string)
	OnComplete func(totalSuccess int64, totalFailed int64, fragRevived int64)
}

type exitNodeCompiled struct {
	handler core.ProxyHandler
	dialer  internet.Dialer
}

// shouldRetryWithFragment возвращает true только при транспортной/TLS ошибке внешнего узла,
// когда повтор с фрагментацией ClientHello имеет смысл (исключая случаи, где HTTP-ответ уже получен).
func shouldRetryWithFragment(err error, cand parsedCandidate) bool {
	if err == nil || cand.stream == nil || cand.dest.Network != net.Network_TCP {
		return false
	}
	var httpStatusErr *core.HTTPStatusError
	if errors.As(err, &httpStatusErr) {
		return false
	}
	low := strings.ToLower(err.Error())
	if strings.Contains(low, "connection refused") ||
		strings.Contains(low, "no such host") ||
		strings.Contains(low, "network is unreachable") ||
		strings.Contains(low, "host is unreachable") ||
		strings.Contains(low, "invalid ") {
		return false
	}
	return cand.stream.SecurityType == "tls" || cand.stream.SecurityType == "reality"
}

// RunScanPipeline запускает двухступенчатый асинхронный пайплайн:
// 1) Пул быстрого TCP pre-check (по умолчанию 100 воркеров).
// 2) Пул проверки профилей (по умолчанию 35 воркеров): Exit Node E2E > Сервисы > HTTP 204 (+ TLS-фрагментация).
func RunScanPipeline(ctx context.Context, links []string, opts ScanOptions, cb ScanEventCallbacks) {
	opts.normalize()
	if len(links) == 0 {
		if cb.OnComplete != nil {
			cb.OnComplete(0, 0, 0)
		}
		return
	}

	mode := opts.EffectiveCheckMode()
	targetDest := parseTargetDest(opts.DestURL)
	enabledServices := opts.EnabledServices()

	var exitCompiled *exitNodeCompiled
	if mode == "endpoint" {
		exitCfg, exitStream, _, err := ParseNodeURL(strings.TrimSpace(opts.EndpointURL))
		if err == nil {
			applyBindInterface(exitStream, opts.BindInterface)
			if exitHandler, hErr := BuildProxyHandler(exitCfg, exitStream); hErr == nil && exitHandler != nil {
				exitCompiled = &exitNodeCompiled{
					handler: exitHandler,
					dialer:  &customDialer{streamSettings: exitStream},
				}
			}
		}
		if exitCompiled == nil {
			// Если URI конечного узла не распарсился, безопасно откатываемся на обычную проверку 204/сервисов
			if opts.ServiceCheck && len(enabledServices) > 0 {
				mode = "services"
			} else {
				mode = "204"
			}
		}
	}

	coreScanner := core.NewScanner()

	var (
		successCount int64
		failCount    int64
		fragRevived  int64
	)

	// Этап 1: Фиксированный пул TCP pre-check (100 потоков по умолчанию)
	rawChan := make(chan string, len(links))
	for _, l := range links {
		rawChan <- l
	}
	close(rawChan)

	aliveChan := make(chan parsedCandidate, len(links))
	var precheckWg sync.WaitGroup
	precheckWorkers := opts.TCPConcurrency
	if precheckWorkers > len(links) {
		precheckWorkers = len(links)
	}

	tcpCache := newTCPPrecheckCache()
	for i := 0; i < precheckWorkers; i++ {
		precheckWg.Add(1)
		go func() {
			defer precheckWg.Done()
			for linkStr := range rawChan {
				if ctx.Err() != nil {
					return
				}
				cfg, stream, dest, err := ParseNodeURL(linkStr)
				if err != nil {
					atomic.AddInt64(&failCount, 1)
					if cb.OnFailed != nil {
						cb.OnFailed(linkStr, err.Error())
					}
					continue
				}
				applyBindInterface(stream, opts.BindInterface)

				if dest.Network == net.Network_TCP {
					if tcpErr := tcpCache.Check(ctx, dest, opts.BindInterface, precheckTCP); tcpErr != nil {
						atomic.AddInt64(&failCount, 1)
						if cb.OnFailed != nil {
							cb.OnFailed(linkStr, tcpErr.Error())
						}
						continue
					}
				}

				select {
				case aliveChan <- parsedCandidate{link: linkStr, config: cfg, stream: stream, dest: dest}:
				case <-ctx.Done():
					return
				}
			}
		}()
	}

	go func() {
		precheckWg.Wait()
		close(aliveChan)
	}()

	// Этап 2: Фиксированный пул асинхронных проверок профилей (35 потоков по умолчанию)
	verifyNode := func(baseCtx context.Context, cand parsedCandidate, outerHandler core.ProxyHandler, outerDialer internet.Dialer) (int64, error) {
		startT := time.Now()
		switch mode {
		case "endpoint":
			chainCtx := core.NewChainDialerCtx(baseCtx, outerHandler, outerDialer)
			res := coreScanner.TestNode(chainCtx, exitCompiled.handler, exitCompiled.dialer, targetDest)
			if res.Error != nil {
				return 0, res.Error
			}
			ms := res.Latency.Milliseconds()
			if ms <= 0 {
				ms = time.Since(startT).Milliseconds()
			}
			return ms, nil

		case "services":
			avgLat, err := coreScanner.CheckServicesParallel(baseCtx, outerHandler, outerDialer, enabledServices, serviceCheckTimeout(opts.TimeoutSec))
			if err != nil {
				return 0, err
			}
			ms := avgLat.Milliseconds()
			if ms <= 0 {
				ms = time.Since(startT).Milliseconds()
			}
			return ms, nil

		default:
			res := coreScanner.TestNode(baseCtx, outerHandler, outerDialer, targetDest)
			if res.Error != nil {
				return 0, res.Error
			}
			ms := res.Latency.Milliseconds()
			if ms <= 0 {
				ms = time.Since(startT).Milliseconds()
			}
			return ms, nil
		}
	}

	var verifyWg sync.WaitGroup
	verifyWorkers := opts.VerifyConcurrency
	if verifyWorkers > len(links) {
		verifyWorkers = len(links)
	}
	pacer := newDialPacer(opts.EffectiveDialRate(), opts.EffectiveDialBurst())
	hedgeDelay := opts.EffectiveHedgeDelay()
	ranker := newStrategyRankerWithSnapshot(opts.PreferredStrategy, opts.StrategySnapshot)

	for i := 0; i < verifyWorkers; i++ {
		verifyWg.Add(1)
		go func() {
			defer verifyWg.Done()
			for cand := range aliveChan {
				if err := pacer.Wait(ctx); err != nil {
					return
				}
				handler, hErr := BuildProxyHandler(cand.config, cand.stream)
				if hErr != nil || handler == nil {
					atomic.AddInt64(&failCount, 1)
					if cb.OnFailed != nil && hErr != nil {
						cb.OnFailed(cand.link, hErr.Error())
					}
					continue
				}
				dialer := &customDialer{streamSettings: cand.stream}

				canFrag := cand.stream != nil && cand.dest.Network == net.Network_TCP &&
					(cand.stream.SecurityType == "tls" || cand.stream.SecurityType == "reality")
				out := runHedgedVerifyOrdered(
					ctx,
					ranker.PickOrder(),
					ranker,
					time.Duration(opts.TimeoutSec)*time.Second,
					time.Duration(opts.FragTimeoutSec)*time.Second,
					hedgeDelay,
					canFrag,
					func(dErr error) bool { return shouldRetryWithFragment(dErr, cand) },
					func(dCtx context.Context) (int64, error) {
						return verifyNode(dCtx, cand, handler, dialer)
					},
					func(fCtx context.Context, _ internet.FragmentMode) (int64, error) {
						return verifyNode(fCtx, cand, handler, dialer)
					},
					func(d int64) int64 { return d },
				)

				if out.err == nil {
					atomic.AddInt64(&successCount, 1)
					if out.fragTag != "" {
						atomic.AddInt64(&fragRevived, 1)
						revivedLink := tagLinkWithFragment(cand.link, out.fragTag)
						if cb.OnSuccess != nil {
							cb.OnSuccess(revivedLink, out.value, mode, out.fragTag)
						}
					} else if cb.OnSuccess != nil {
						cb.OnSuccess(cand.link, out.value, mode, "")
					}
					continue
				}

				if ctx.Err() == nil {
					atomic.AddInt64(&failCount, 1)
					if cb.OnFailed != nil {
						cb.OnFailed(cand.link, out.err.Error())
					}
				}
			}
		}()
	}

	verifyWg.Wait()
	saveLastStrategySnapshot(ranker, opts)
	if cb.OnComplete != nil {
		cb.OnComplete(atomic.LoadInt64(&successCount), atomic.LoadInt64(&failCount), atomic.LoadInt64(&fragRevived))
	}
}
