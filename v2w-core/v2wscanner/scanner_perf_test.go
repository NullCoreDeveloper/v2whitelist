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
	dest := xnet.TCPDestination(xnet.DomainAddress("example.org"), 443)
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
