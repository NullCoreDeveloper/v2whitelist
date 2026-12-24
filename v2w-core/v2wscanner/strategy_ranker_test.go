package v2wscanner

import (
	"context"
	"encoding/json"
	"math"
	"testing"
	"time"

	core "github.com/kiktor/v2w-core"
	xnet "github.com/kiktor/v2w-core/common/net"
	"github.com/kiktor/v2w-core/transport/internet"
)

func TestStrategyRankerAdaptsToTCPAndRecoversToDirect(t *testing.T) {
	r := newStrategyRanker("")

	// Холодный старт: строго дефолтный порядок [direct, tcp, record].
	order := r.PickOrder()
	if order != defaultStrategyOrder {
		t.Fatalf("expected default cold-start order %v, got %v", defaultStrategyOrder, order)
	}

	// Сеть, где direct режется, а tcp-фрагментация стабильно работает.
	for i := 0; i < 12; i++ {
		r.Record(strategyDirect, false, 0)
		r.Record(strategyFragTCP, true, 160)
	}
	if got := r.BestStrategy(); got != "tcp" {
		t.Fatalf("expected BestStrategy=tcp after tcp wins, got %q", got)
	}

	tcpFirst := 0
	const trials = 200
	for i := 0; i < trials; i++ {
		if r.PickOrder()[0] == strategyFragTCP {
			tcpFirst++
		}
	}
	if tcpFirst < 150 {
		t.Fatalf("expected tcp to lead most selections (>=150/%d), got %d", trials, tcpFirst)
	}

	// Смена сети: теперь tcp падает, а direct стабильно проходит.
	for i := 0; i < 25; i++ {
		r.Record(strategyFragTCP, false, 0)
		r.Record(strategyDirect, true, 110)
	}
	if got := r.BestStrategy(); got != "direct" {
		t.Fatalf("expected BestStrategy=direct after network recovery, got %q", got)
	}
}

func TestStrategyRankerPreferredWarmStart(t *testing.T) {
	r := newStrategyRanker("tcp")
	if got := r.BestStrategy(); got != "tcp" {
		t.Fatalf("expected warm-start BestStrategy=tcp, got %q", got)
	}

	// Сразу после создания preferred участвует в вероятностном выборе без ожидания 3 успехов.
	tcpFirst := 0
	for i := 0; i < 100; i++ {
		if r.PickOrder()[0] == strategyFragTCP {
			tcpFirst++
		}
	}
	if tcpFirst < 65 {
		t.Fatalf("expected warm-started tcp to lead >=65/100 picks, got %d", tcpFirst)
	}
}

func TestInspectNodeWithRankerStartsPreferredFirst(t *testing.T) {
	scanner := core.NewScanner()
	tlsCfg := mustTestTLSConfig(t)
	handler := &hedgeMockHandler{tlsCfg: tlsCfg}
	ranker := newStrategyRanker("tcp")

	cand := parsedCandidate{
		link:   "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:443?security=tls#WarmTCP",
		stream: &internet.MemoryStreamConfig{SecurityType: "tls"},
		dest:   xnet.TCPDestination(xnet.DomainAddress("1.2.3.4"), 443),
	}
	opts := DefaultScanOptions()
	opts.TimeoutSec = 3
	opts.FragTimeoutSec = 2
	opts.HedgeDelayMs = 500

	// Повторяем до первого выбора tcp как primary (в warm-start это >80% попыток),
	// чтобы проверить, что InspectNode завершается быстрее hedgeDelay=500ms.
	var fastest time.Duration = time.Hour
	for i := 0; i < 5; i++ {
		start := time.Now()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		res := inspectNodeWithRanker(ctx, scanner, cand, handler, &mockDialer{}, opts, nil, parseTargetDest(opts.DestURL), nil, ranker)
		cancel()
		elapsed := time.Since(start)
		if !res.Alive || res.FragMode != "tcp" {
			t.Fatalf("expected Alive=true and FragMode=tcp, got alive=%v frag=%q err=%q", res.Alive, res.FragMode, res.Error)
		}
		if elapsed < fastest {
			fastest = elapsed
		}
		if fastest < 250*time.Millisecond {
			break
		}
	}
	if fastest >= 250*time.Millisecond {
		t.Fatalf("expected warm-started tcp primary to finish well before 500ms hedge delay, fastest=%v", fastest)
	}
}

func TestStrategyRankerSnapshotRoundTrip(t *testing.T) {
	ResetLastStrategySnapshot()
	if got := GetLastStrategySnapshotJSON(); got != "" {
		t.Fatalf("expected empty snapshot after reset, got %q", got)
	}

	r := newStrategyRanker("")
	for i := 0; i < 10; i++ {
		r.Record(strategyFragTCP, true, 140)
	}
	for i := 0; i < 5; i++ {
		r.Record(strategyDirect, false, 0)
	}

	opts := DefaultScanOptions()
	opts.normalize()

	snap := r.Snapshot(opts)
	if snap.SchemaVersion != 1 {
		t.Fatalf("expected schema_version=1, got %d", snap.SchemaVersion)
	}
	if snap.BestStrategy != "tcp" {
		t.Fatalf("expected best_strategy=tcp, got %q", snap.BestStrategy)
	}
	if len(snap.Strategies) != 3 {
		t.Fatalf("expected 3 strategies in snapshot, got %d", len(snap.Strategies))
	}
	if snap.DialStartsPerSec <= 0 {
		t.Fatalf("expected positive dial_starts_per_sec, got %d", snap.DialStartsPerSec)
	}
	if snap.HedgeDelayMs != 900 {
		t.Fatalf("expected hedge_delay_ms=900, got %d", snap.HedgeDelayMs)
	}

	raw := r.SnapshotJSON(opts)
	if raw == "" {
		t.Fatal("expected non-empty snapshot JSON")
	}
	var decoded StrategySnapshot
	if err := json.Unmarshal([]byte(raw), &decoded); err != nil {
		t.Fatalf("failed to unmarshal snapshot JSON: %v", err)
	}

	r2 := newStrategyRankerWithSnapshot("", &decoded)
	if got := r2.BestStrategy(); got != "tcp" {
		t.Fatalf("expected restored BestStrategy=tcp, got %q", got)
	}
	snap2 := r2.Snapshot(opts)
	for i := range snap.Strategies {
		diff := math.Abs(snap.Strategies[i].Score - snap2.Strategies[i].Score)
		if diff > 0.2 {
			t.Fatalf("score mismatch for %s: before=%.1f after=%.1f", snap.Strategies[i].Name, snap.Strategies[i].Score, snap2.Strategies[i].Score)
		}
	}

	saveLastStrategySnapshot(r, opts)
	if got := GetLastStrategySnapshotJSON(); got == "" {
		t.Fatal("expected non-empty GetLastStrategySnapshotJSON after save")
	}
	ResetLastStrategySnapshot()
	if got := GetLastStrategySnapshotJSON(); got != "" {
		t.Fatalf("expected empty snapshot after final reset, got %q", got)
	}
}
