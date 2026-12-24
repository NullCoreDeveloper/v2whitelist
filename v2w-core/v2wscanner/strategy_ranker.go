package v2wscanner

import (
	"encoding/json"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"sync"

	"github.com/kiktor/v2w-core/transport/internet"
)

type scanStrategy int

const (
	strategyDirect scanStrategy = iota
	strategyFragTCP
	strategyFragRecord
)

const strategyCount = 3

var defaultStrategyOrder = [strategyCount]scanStrategy{
	strategyDirect,
	strategyFragTCP,
	strategyFragRecord,
}

func (s scanStrategy) name() string {
	switch s {
	case strategyFragTCP:
		return "tcp"
	case strategyFragRecord:
		return "record"
	default:
		return "direct"
	}
}

func (s scanStrategy) fragTag() string {
	switch s {
	case strategyFragTCP:
		return "tcp"
	case strategyFragRecord:
		return "record"
	default:
		return ""
	}
}

func (s scanStrategy) mode() internet.FragmentMode {
	switch s {
	case strategyFragTCP:
		return internet.FragmentTCP
	case strategyFragRecord:
		return internet.FragmentRecord
	default:
		return internet.FragmentNone
	}
}

func parsePreferredStrategy(raw string) (scanStrategy, bool) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "direct", "none":
		return strategyDirect, true
	case "tcp":
		return strategyFragTCP, true
	case "record":
		return strategyFragRecord, true
	default:
		return strategyDirect, false
	}
}

type strategyStats struct {
	weightedAttempts     float64
	weightedSuccess      float64
	weightedLatencyMs    float64
	weightedLatencyCount float64
}

const (
	rankerEMADecay      = 0.94
	rankerPriorSuccess  = 1.0
	rankerPriorTotal    = 2.5
	rankerWarmupSuccess = 3.0
)

// strategyRanker реализует локальное градиентное ранжирование стратегий обхода
// (direct / tcp / record) по аналогии с ЭСАП: байесовское сглаживание, EMA-затухание,
// confidence и вероятностный выбор Efraimidis–Spirakis.
type strategyRanker struct {
	mu           sync.Mutex
	stats        [strategyCount]strategyStats
	totalSuccess float64
	hasPreferred bool
}

// StrategyMetricSnapshot описывает накопленную статистику одной стратегии обхода.
type StrategyMetricSnapshot struct {
	Name                 string  `json:"name"`
	Score                float64 `json:"score"`
	SuccessRate          float64 `json:"success_rate"`
	AvgLatencyMs         float64 `json:"avg_latency_ms"`
	WeightedAttempts     float64 `json:"weighted_attempts"`
	WeightedSuccess      float64 `json:"weighted_success"`
	WeightedLatencyMs    float64 `json:"weighted_latency_ms"`
	WeightedLatencyCount float64 `json:"weighted_latency_count"`
	Weight               float64 `json:"weight"`
}

// StrategySnapshot хранит полный снимок анализатора стратегий подключения v2w-core.
type StrategySnapshot struct {
	SchemaVersion     int                      `json:"schema_version"`
	BestStrategy      string                   `json:"best_strategy"`
	PreferredStrategy string                   `json:"preferred_strategy,omitempty"`
	TotalSuccess      float64                  `json:"total_success"`
	DialStartsPerSec  int                      `json:"dial_starts_per_sec"`
	DialBurst         int                      `json:"dial_burst"`
	HedgeDelayMs      int                      `json:"hedge_delay_ms"`
	Strategies        []StrategyMetricSnapshot `json:"strategies"`
}

var (
	lastStrategySnapshotMu   sync.RWMutex
	lastStrategySnapshotJSON string
)

func saveLastStrategySnapshot(r *strategyRanker, opts ScanOptions) {
	if r == nil {
		return
	}
	raw := r.SnapshotJSON(opts)
	lastStrategySnapshotMu.Lock()
	lastStrategySnapshotJSON = raw
	lastStrategySnapshotMu.Unlock()
}

// GetLastStrategySnapshotJSON возвращает последний JSON-снимок анализатора стратегий (gomobile-совместимо).
func GetLastStrategySnapshotJSON() string {
	lastStrategySnapshotMu.RLock()
	defer lastStrategySnapshotMu.RUnlock()
	return lastStrategySnapshotJSON
}

// ResetLastStrategySnapshot очищает сохранённый снимок анализатора стратегий.
func ResetLastStrategySnapshot() {
	lastStrategySnapshotMu.Lock()
	lastStrategySnapshotJSON = ""
	lastStrategySnapshotMu.Unlock()
}

func newStrategyRanker(preferred string) *strategyRanker {
	return newStrategyRankerWithSnapshot(preferred, nil)
}

func newStrategyRankerWithSnapshot(preferred string, snapshot *StrategySnapshot) *strategyRanker {
	r := &strategyRanker{}
	if snapshot != nil && len(snapshot.Strategies) > 0 {
		for _, m := range snapshot.Strategies {
			if st, ok := parsePreferredStrategy(m.Name); ok {
				if m.WeightedAttempts > 0 {
					r.stats[st].weightedAttempts = m.WeightedAttempts
				}
				if m.WeightedSuccess > 0 {
					r.stats[st].weightedSuccess = m.WeightedSuccess
				}
				if m.WeightedLatencyMs > 0 {
					r.stats[st].weightedLatencyMs = m.WeightedLatencyMs
				}
				if m.WeightedLatencyCount > 0 {
					r.stats[st].weightedLatencyCount = m.WeightedLatencyCount
				}
			}
		}
		if snapshot.TotalSuccess > 0 {
			r.totalSuccess = snapshot.TotalSuccess
		}
	}
	if pref, ok := parsePreferredStrategy(preferred); ok {
		if r.stats[pref].weightedAttempts < 8.0 {
			r.stats[pref].weightedAttempts = 8.0
		}
		if r.stats[pref].weightedSuccess < 7.5 {
			r.stats[pref].weightedSuccess = 7.5
		}
		r.hasPreferred = true
	}
	return r
}

func round1(v float64) float64 {
	return math.Round(v*10) / 10
}

func round3(v float64) float64 {
	return math.Round(v*1000) / 1000
}

func weightForScore(score float64) float64 {
	w := math.Exp((score - 50.0) / 14.0)
	if w < 0.15 {
		return 0.15
	}
	if w > 25.0 {
		return 25.0
	}
	return w
}

// Snapshot возвращает структурированный снимок текущих весов и метрик стратегий.
func (r *strategyRanker) Snapshot(opts ScanOptions) StrategySnapshot {
	snap := StrategySnapshot{
		SchemaVersion:     1,
		PreferredStrategy: strings.TrimSpace(opts.PreferredStrategy),
		DialStartsPerSec:  opts.EffectiveDialRate(),
		DialBurst:         opts.EffectiveDialBurst(),
		HedgeDelayMs:      int(opts.EffectiveHedgeDelay().Milliseconds()),
		Strategies:        make([]StrategyMetricSnapshot, 0, strategyCount),
	}
	if r == nil {
		snap.BestStrategy = strategyDirect.name()
		return snap
	}

	r.mu.Lock()
	defer r.mu.Unlock()

	snap.TotalSuccess = round1(r.totalSuccess)
	best := strategyDirect
	bestScore := r.scoreLocked(strategyDirect)

	for _, s := range defaultStrategyOrder {
		st := r.stats[s]
		sc := r.scoreLocked(s)
		if sc > bestScore {
			bestScore = sc
			best = s
		}
		succRate := 0.0
		if st.weightedAttempts > 0.01 {
			succRate = st.weightedSuccess / st.weightedAttempts
			if succRate < 0 {
				succRate = 0
			} else if succRate > 1 {
				succRate = 1
			}
		}
		avgLat := 0.0
		if st.weightedLatencyCount > 0.05 {
			avgLat = st.weightedLatencyMs / st.weightedLatencyCount
		}
		snap.Strategies = append(snap.Strategies, StrategyMetricSnapshot{
			Name:                 s.name(),
			Score:                round1(sc),
			SuccessRate:          round3(succRate),
			AvgLatencyMs:         round1(avgLat),
			WeightedAttempts:     round3(st.weightedAttempts),
			WeightedSuccess:      round3(st.weightedSuccess),
			WeightedLatencyMs:    round1(st.weightedLatencyMs),
			WeightedLatencyCount: round3(st.weightedLatencyCount),
			Weight:               round3(weightForScore(sc)),
		})
	}
	snap.BestStrategy = best.name()
	return snap
}

// SnapshotJSON возвращает JSON-представление текущего снимка стратегий.
func (r *strategyRanker) SnapshotJSON(opts ScanOptions) string {
	data, err := json.Marshal(r.Snapshot(opts))
	if err != nil {
		return ""
	}
	return string(data)
}

func (r *strategyRanker) scoreLocked(s scanStrategy) float64 {
	st := r.stats[s]
	smoothedSuccess := (st.weightedSuccess + rankerPriorSuccess) / (st.weightedAttempts + rankerPriorTotal)

	latencyFactor := 0.75
	if st.weightedLatencyCount > 0.05 {
		avgMs := st.weightedLatencyMs / st.weightedLatencyCount
		if avgMs < 1.0 {
			avgMs = 1.0
		}
		if avgMs <= 900.0 {
			latencyFactor = 1.0 - (avgMs/900.0)*0.25
		} else {
			latencyFactor = 0.75 - ((avgMs-900.0)/2500.0)*0.65
			if latencyFactor < 0.1 {
				latencyFactor = 0.1
			}
		}
	}

	raw := (0.85*smoothedSuccess + 0.15*latencyFactor) * 100.0
	evidence := st.weightedAttempts + st.weightedLatencyCount*0.5
	confidence := evidence / (evidence + 6.0)
	score := raw*(0.4+0.6*confidence) + 50.0*(0.6*(1.0-confidence))
	if score < 0 {
		return 0
	}
	if score > 100 {
		return 100
	}
	return score
}

// Record обновляет EMA-статистику конкретной стратегии.
func (r *strategyRanker) Record(s scanStrategy, ok bool, delayMs int64) {
	if r == nil || s < 0 || s >= strategyCount {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()

	st := &r.stats[s]
	st.weightedAttempts = st.weightedAttempts*rankerEMADecay + 1.0
	st.weightedSuccess *= rankerEMADecay
	st.weightedLatencyMs *= rankerEMADecay
	st.weightedLatencyCount *= rankerEMADecay

	if ok {
		st.weightedSuccess += 1.0
		r.totalSuccess += 1.0
		if delayMs > 0 {
			st.weightedLatencyMs += float64(delayMs)
			st.weightedLatencyCount += 1.0
		}
	}
}

// BestStrategy возвращает имя стратегии с наибольшим детерминированным рейтингом.
func (r *strategyRanker) BestStrategy() string {
	if r == nil {
		return strategyDirect.name()
	}
	r.mu.Lock()
	defer r.mu.Unlock()

	best := strategyDirect
	bestScore := r.scoreLocked(strategyDirect)
	for _, s := range defaultStrategyOrder[1:] {
		sc := r.scoreLocked(s)
		if sc > bestScore {
			bestScore = sc
			best = s
		}
	}
	return best.name()
}

// PickOrder возвращает порядок запуска стратегий на основе Efraimidis–Spirakis.
// При холодном старте (без preferred и с < 3 общими успехами) возвращает [direct, tcp, record].
func (r *strategyRanker) PickOrder() [strategyCount]scanStrategy {
	if r == nil {
		return defaultStrategyOrder
	}
	r.mu.Lock()
	defer r.mu.Unlock()

	if !r.hasPreferred && r.totalSuccess < rankerWarmupSuccess {
		return defaultStrategyOrder
	}

	type weightedStrat struct {
		strat scanStrategy
		key   float64
	}
	items := make([]weightedStrat, strategyCount)
	for i, s := range defaultStrategyOrder {
		score := r.scoreLocked(s)
		w := math.Exp((score - 50.0) / 14.0)
		if w < 0.15 {
			w = 0.15
		} else if w > 25.0 {
			w = 25.0
		}
		u := rand.Float64()
		if u < 1e-9 {
			u = 1e-9
		}
		items[i] = weightedStrat{
			strat: s,
			key:   math.Pow(u, 1.0/w),
		}
	}

	sort.Slice(items, func(i, j int) bool {
		return items[i].key > items[j].key
	})

	var out [strategyCount]scanStrategy
	for i := range out {
		out[i] = items[i].strat
	}
	return out
}
