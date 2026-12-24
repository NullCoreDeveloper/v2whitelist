package v2wscanner

import (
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

func newStrategyRanker(preferred string) *strategyRanker {
	r := &strategyRanker{}
	if pref, ok := parsePreferredStrategy(preferred); ok {
		r.stats[pref].weightedAttempts = 8.0
		r.stats[pref].weightedSuccess = 7.5
		r.hasPreferred = true
	}
	return r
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
