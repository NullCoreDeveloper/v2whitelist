package v2wscanner

import (
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	core "github.com/kiktor/v2w-core"
	xnet "github.com/kiktor/v2w-core/common/net"
	"github.com/kiktor/v2w-core/transport"
	"github.com/kiktor/v2w-core/transport/internet"
)

func TestTCPPrecheckCacheSingleflight(t *testing.T) {
	cache := newTCPPrecheckCache()
	dest := xnet.TCPDestination(xnet.ParseAddress("198.51.100.1"), 443)
	var calls int32

	var wg sync.WaitGroup
	errs := make(chan error, 20)
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			err := cache.Check(context.Background(), dest, "", func(ctx context.Context, d netDestAlias, bind string) error {
				atomic.AddInt32(&calls, 1)
				time.Sleep(40 * time.Millisecond)
				return nil
			})
			errs <- err
		}()
	}
	wg.Wait()
	close(errs)

	for err := range errs {
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
	}
	if got := atomic.LoadInt32(&calls); got != 1 {
		t.Fatalf("expected exactly 1 TCP dial call, got %d", got)
	}
}

func TestDNSPrecheckCacheSingleflightAndLimit(t *testing.T) {
	// 1) 15 параллельных вызовов на один домен с разными портами -> ровно 1 DNS lookup.
	var lookupCalls int32
	var dialCalls int32
	cache := &tcpPrecheckCache{
		entries:  make(map[string]*tcpPrecheckEntry),
		dnsCache: newDNSResolveCache(24),
		lookupFn: func(ctx context.Context, host string) (string, error) {
			atomic.AddInt32(&lookupCalls, 1)
			time.Sleep(30 * time.Millisecond)
			return "203.0.113.55", nil
		},
	}

	var wg sync.WaitGroup
	errs := make(chan error, 15)
	for i := 0; i < 15; i++ {
		port := xnet.Port(443 + i)
		wg.Add(1)
		go func() {
			defer wg.Done()
			dest := xnet.TCPDestination(xnet.DomainAddress("multi.example.org"), port)
			errs <- cache.Check(context.Background(), dest, "", func(ctx context.Context, d netDestAlias, bind string) error {
				if d.Address.String() != "203.0.113.55" {
					return fmt.Errorf("expected resolved IP 203.0.113.55, got %s", d.Address.String())
				}
				atomic.AddInt32(&dialCalls, 1)
				return nil
			})
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatalf("unexpected error: %v", err)
		}
	}
	if got := atomic.LoadInt32(&lookupCalls); got != 1 {
		t.Fatalf("expected exactly 1 DNS lookup for same domain across 15 ports, got %d", got)
	}
	if got := atomic.LoadInt32(&dialCalls); got != 15 {
		t.Fatalf("expected 15 TCP dials across 15 distinct ports, got %d", got)
	}

	// 2) 40 параллельных уникальных доменов при лимите семафора 4 -> maxInFlight <= 4.
	limited := newDNSResolveCache(4)
	var inFlight int32
	var maxInFlight int32
	errs2 := make(chan error, 40)
	for i := 0; i < 40; i++ {
		host := fmt.Sprintf("host-%d.example.org", i)
		wg.Add(1)
		go func() {
			defer wg.Done()
			_, err := limited.ResolveIPv4(context.Background(), host, func(ctx context.Context, h string) (string, error) {
				cur := atomic.AddInt32(&inFlight, 1)
				for {
					prev := atomic.LoadInt32(&maxInFlight)
					if cur <= prev || atomic.CompareAndSwapInt32(&maxInFlight, prev, cur) {
						break
					}
				}
				time.Sleep(15 * time.Millisecond)
				atomic.AddInt32(&inFlight, -1)
				return "203.0.113.99", nil
			})
			errs2 <- err
		}()
	}
	wg.Wait()
	close(errs2)
	for err := range errs2 {
		if err != nil {
			t.Fatalf("unexpected limited lookup error: %v", err)
		}
	}
	if got := atomic.LoadInt32(&maxInFlight); got > 4 {
		t.Fatalf("expected max concurrent DNS lookups <= 4, got %d", got)
	}
}

type netDestAlias = xnet.Destination

func TestKeyedGateTryAcquireNoHoLBlocking(t *testing.T) {
	hostGates := newKeyedGatePool(2)
	sniGates := newKeyedGatePool(4)

	// Занимаем оба слота для slow.example.com
	rel1, ok := hostGates.tryAcquire("slow.example.com")
	if !ok {
		t.Fatal("expected first acquire to succeed")
	}
	defer rel1()
	rel2, ok := hostGates.tryAcquire("slow.example.com")
	if !ok {
		t.Fatal("expected second acquire to succeed")
	}
	defer rel2()

	aliveChan := make(chan parsedCandidate, 4)
	dispatchChan := make(chan dispatchedCandidate, 2)
	notify := make(chan struct{}, 1)

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	// Два заблокированных кандидата идут ПЕРВЫМИ, а свободный — ПОСЛЕДНИМ.
	aliveChan <- parsedCandidate{
		link:   "slow-1",
		stream: &internet.MemoryStreamConfig{SecurityType: "none"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("slow.example.com"), 443),
	}
	aliveChan <- parsedCandidate{
		link:   "slow-2",
		stream: &internet.MemoryStreamConfig{SecurityType: "none"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("slow.example.com"), 443),
	}
	aliveChan <- parsedCandidate{
		link:   "fast-1",
		stream: &internet.MemoryStreamConfig{SecurityType: "none"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("fast.example.com"), 443),
	}
	close(aliveChan)

	go dispatchCandidates(ctx, aliveChan, dispatchChan, hostGates, sniGates, notify)

	select {
	case item := <-dispatchChan:
		if item.cand.link != "fast-1" {
			item.release()
			t.Fatalf("expected fast-1 to bypass blocked host, got %s", item.cand.link)
		}
		item.release()
	case <-time.After(300 * time.Millisecond):
		t.Fatal("dispatcher suffered head-of-line blocking")
	}
}

type fragRaceMockHandler struct {
	tlsCfg *tls.Config
}

func (h *fragRaceMockHandler) Process(ctx context.Context, link *transport.Link, dialer internet.Dialer, target xnet.Destination) error {
	mode := internet.FragmentModeFromContext(ctx)
	switch mode {
	case internet.FragmentNone:
		if cl, ok := link.Writer.(io.Closer); ok {
			_ = cl.Close()
		}
		return fmt.Errorf("tls handshake timeout")
	case internet.FragmentTCP:
		// Имитируем зависший FragmentTCP — должен быть отменён после победы FragmentRecord.
		select {
		case <-ctx.Done():
			if cl, ok := link.Writer.(io.Closer); ok {
				_ = cl.Close()
			}
			return ctx.Err()
		case <-time.After(5 * time.Second):
			return fmt.Errorf("tcp frag timed out")
		}
	case internet.FragmentRecord:
		mock := &tlsMockHTTPHandler{
			tlsCfg: h.tlsCfg,
			responder: func(host, reqPath string) (int, map[string]string, string) {
				if reqPath == "/generate_204" {
					return 204, nil, ""
				}
				if reqPath == "/cdn-cgi/trace" {
					return 200, map[string]string{"Content-Type": "text/plain"}, "ip=198.51.100.7\nloc=DE\n"
				}
				return 404, nil, ""
			},
		}
		return mock.Process(ctx, link, dialer, target)
	default:
		return fmt.Errorf("unexpected fragment mode")
	}
}

func TestInspectNodeParallelFragmentRace(t *testing.T) {
	scanner := core.NewScanner()
	tlsCfg := mustTestTLSConfig(t)
	handler := &fragRaceMockHandler{tlsCfg: tlsCfg}

	cand := parsedCandidate{
		link:   "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=tls#FragRace",
		stream: &internet.MemoryStreamConfig{SecurityType: "tls"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("1.2.3.4"), 443),
	}
	opts := DefaultScanOptions()
	opts.TimeoutSec = 2
	opts.FragTimeoutSec = 3

	start := time.Now()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	res := InspectNode(ctx, scanner, cand, handler, &mockDialer{}, opts, nil, parseTargetDest(opts.DestURL), nil)
	elapsed := time.Since(start)

	if !res.Alive {
		t.Fatalf("expected Alive=true via parallel FragmentRecord race, got error: %s", res.Error)
	}
	if res.FragMode != "record" {
		t.Fatalf("expected FragMode=record, got %q", res.FragMode)
	}
	if res.ExitIP != "198.51.100.7" || res.CountryCode != "DE" {
		t.Fatalf("expected exit info from winning fragment strategy, got ip=%q cc=%q", res.ExitIP, res.CountryCode)
	}
	if elapsed > 1500*time.Millisecond {
		t.Fatalf("expected parallel race to finish fast without waiting for FragmentTCP, took %v", elapsed)
	}
}

func TestDialPacerRespectsRateAndContext(t *testing.T) {
	// 50 стартов/сек (интервал 20мс), burst=2 -> 5 стартов должны занять ~60мс.
	pacer := newDialPacer(50, 2)
	start := time.Now()
	for i := 0; i < 5; i++ {
		if err := pacer.Wait(context.Background()); err != nil {
			t.Fatalf("unexpected pacer error on call %d: %v", i, err)
		}
	}
	elapsed := time.Since(start)
	if elapsed < 45*time.Millisecond {
		t.Fatalf("expected pacer to throttle calls after burst, took only %v", elapsed)
	}

	// Отмена контекста должна немедленно разблокировать ожидание.
	slow := newDialPacer(1, 1)
	if err := slow.Wait(context.Background()); err != nil {
		t.Fatalf("unexpected first wait error: %v", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
	defer cancel()
	cStart := time.Now()
	if err := slow.Wait(ctx); err == nil {
		t.Fatal("expected context error from slow pacer")
	}
	if time.Since(cStart) > 250*time.Millisecond {
		t.Fatalf("pacer did not exit promptly on context cancel: %v", time.Since(cStart))
	}
}

type hedgeMockHandler struct {
	tlsCfg *tls.Config
}

func (h *hedgeMockHandler) Process(ctx context.Context, link *transport.Link, dialer internet.Dialer, target xnet.Destination) error {
	mode := internet.FragmentModeFromContext(ctx)
	switch mode {
	case internet.FragmentNone:
		// Имитируем зависший direct (DPI blackhole) — должен быть отменён после победы FragmentTCP.
		select {
		case <-ctx.Done():
			if cl, ok := link.Writer.(io.Closer); ok {
				_ = cl.Close()
			}
			return ctx.Err()
		case <-time.After(5 * time.Second):
			return fmt.Errorf("direct timed out")
		}
	case internet.FragmentTCP:
		mock := &tlsMockHTTPHandler{
			tlsCfg: h.tlsCfg,
			responder: func(host, reqPath string) (int, map[string]string, string) {
				if reqPath == "/generate_204" {
					return 204, nil, ""
				}
				if reqPath == "/cdn-cgi/trace" {
					return 200, map[string]string{"Content-Type": "text/plain"}, "ip=198.51.100.42\nloc=NL\n"
				}
				return 404, nil, ""
			},
		}
		return mock.Process(ctx, link, dialer, target)
	default:
		select {
		case <-ctx.Done():
			if cl, ok := link.Writer.(io.Closer); ok {
				_ = cl.Close()
			}
			return ctx.Err()
		case <-time.After(5 * time.Second):
			return fmt.Errorf("record timed out")
		}
	}
}

func TestStaggeredHedgingStartsFragBeforeDirectTimeout(t *testing.T) {
	scanner := core.NewScanner()
	tlsCfg := mustTestTLSConfig(t)
	handler := &hedgeMockHandler{tlsCfg: tlsCfg}

	cand := parsedCandidate{
		link:   "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=tls#Hedge",
		stream: &internet.MemoryStreamConfig{SecurityType: "tls"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("1.2.3.4"), 443),
	}
	opts := DefaultScanOptions()
	opts.TimeoutSec = 3
	opts.FragTimeoutSec = 2
	opts.HedgeDelayMs = 150

	start := time.Now()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	res := InspectNode(ctx, scanner, cand, handler, &mockDialer{}, opts, nil, parseTargetDest(opts.DestURL), nil)
	elapsed := time.Since(start)

	if !res.Alive {
		t.Fatalf("expected Alive=true via hedged FragmentTCP, got error: %s", res.Error)
	}
	if res.FragMode != "tcp" {
		t.Fatalf("expected FragMode=tcp, got %q", res.FragMode)
	}
	if res.ExitIP != "198.51.100.42" || res.CountryCode != "NL" {
		t.Fatalf("unexpected exit info: ip=%q cc=%q", res.ExitIP, res.CountryCode)
	}
	if elapsed > 800*time.Millisecond {
		t.Fatalf("expected staggered hedging to finish before direct 3s timeout, took %v", elapsed)
	}
}
