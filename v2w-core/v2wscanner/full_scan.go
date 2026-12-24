package v2wscanner

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	core "github.com/kiktor/v2w-core"
	"github.com/kiktor/v2w-core/common/net"
	"github.com/kiktor/v2w-core/transport/internet"
	"github.com/kiktor/v2w-core/transport/internet/reality"
	"github.com/kiktor/v2w-core/transport/internet/tls"
)

// V2WFullScanCallback — gomobile-совместимый интерфейс потоковой передачи результатов полного сканирования.
type V2WFullScanCallback interface {
	OnServerResult(resultJson string)
	OnScanComplete(totalSuccess int64, totalFailed int64)
}

// FullScanNodeResult описывает полный снимок диагностики одного сервера.
type FullScanNodeResult struct {
	Link           string                     `json:"link"`
	Alive          bool                       `json:"alive"`
	DelayMs        int64                      `json:"delay_ms"`
	ExitIP         string                     `json:"exit_ip,omitempty"`
	CountryCode    string                     `json:"country_code,omitempty"`
	FragMode       string                     `json:"frag_mode,omitempty"`
	EndpointPassed *bool                      `json:"endpoint_passed,omitempty"`
	Services       []core.SingleServiceResult `json:"services,omitempty"`
	Error          string                     `json:"error,omitempty"`
}

var (
	fullScanCancel context.CancelFunc
	fullScanMutex  sync.Mutex
)

// StopV2WFullScan отменяет активное полное сканирование, не затрагивая быстрый SmartConnect.
func StopV2WFullScan() {
	fullScanMutex.Lock()
	defer fullScanMutex.Unlock()
	if fullScanCancel != nil {
		fullScanCancel()
		fullScanCancel = nil
	}
}

// RunV2WFullScan запускает полное сканирование всех переданных узлов и отдаёт JSON-результаты по мере готовности.
func RunV2WFullScan(configs string, maxConcurrency int64, callback V2WFullScanCallback) {
	opts, links, hasHeader := ParseConfigsWithOptions(configs, int(maxConcurrency))
	if maxConcurrency > 0 && !hasHeader {
		opts.VerifyConcurrency = int(maxConcurrency)
	}

	fullScanMutex.Lock()
	if fullScanCancel != nil {
		fullScanCancel()
	}
	globalCtx, cancelGlobal := context.WithCancel(context.Background())
	fullScanCancel = cancelGlobal
	fullScanMutex.Unlock()

	if len(links) == 0 {
		if callback != nil {
			callback.OnScanComplete(0, 0)
		}
		return
	}

	go func() {
		RunFullScanPipeline(
			globalCtx,
			links,
			opts,
			func(res FullScanNodeResult) {
				if callback == nil {
					return
				}
				payload, err := json.Marshal(res)
				if err != nil {
					return
				}
				callback.OnServerResult(string(payload))
			},
			func(totalSuccess int64, totalFailed int64) {
				if callback != nil {
					callback.OnScanComplete(totalSuccess, totalFailed)
				}
			},
		)
	}()
}

// InspectNode проводит полную диагностику живого или кандидата-узла:
// 1) Проверка живости + Exit IP + CountryCode через cdn-cgi/trace (с fallback на фрагментацию и 204).
// 2) Взаимоисключающе: либо E2E-проверка конечного узла (если задан EndpointURL), либо проверка всех включённых сервисов без fail-fast.
func InspectNode(
	ctx context.Context,
	scanner *core.Scanner,
	cand parsedCandidate,
	handler core.ProxyHandler,
	dialer internet.Dialer,
	opts ScanOptions,
	exitCompiled *exitNodeCompiled,
	targetDest net.Destination,
	enabledServices []core.ServiceCheckSpec,
) FullScanNodeResult {
	return inspectNodeWithRanker(ctx, scanner, cand, handler, dialer, opts, exitCompiled, targetDest, enabledServices, nil)
}

func inspectNodeWithRanker(
	ctx context.Context,
	scanner *core.Scanner,
	cand parsedCandidate,
	handler core.ProxyHandler,
	dialer internet.Dialer,
	opts ScanOptions,
	exitCompiled *exitNodeCompiled,
	targetDest net.Destination,
	enabledServices []core.ServiceCheckSpec,
	ranker *strategyRanker,
) FullScanNodeResult {
	// Шаг A: Живость + Exit IP + авто-фрагментация (Staggered Hedging + адаптивный порядок от ranker).
	canFrag := cand.stream != nil && cand.dest.Network == net.Network_TCP &&
		(cand.stream.SecurityType == "tls" || cand.stream.SecurityType == "reality")

	type probePayload struct {
		exitInfo *core.ExitIPInfo
		delayMs  int64
	}

	order := defaultStrategyOrder
	if ranker != nil {
		order = ranker.PickOrder()
	}

	out := runHedgedVerifyOrdered(
		ctx,
		order,
		ranker,
		time.Duration(opts.TimeoutSec)*time.Second,
		time.Duration(opts.FragTimeoutSec)*time.Second,
		opts.EffectiveHedgeDelay(),
		canFrag,
		func(dErr error) bool {
			if strings.Contains(strings.ToLower(dErr.Error()), "empty cloudflare trace response") {
				return false
			}
			return shouldRetryWithFragment(dErr, cand)
		},
		func(dCtx context.Context) (probePayload, error) {
			info, pErr := scanner.ProbeExitIP(dCtx, handler, dialer)
			var ms int64
			if info != nil {
				ms = info.Latency.Milliseconds()
			}
			return probePayload{exitInfo: info, delayMs: ms}, pErr
		},
		func(fCtx context.Context, _ internet.FragmentMode) (probePayload, error) {
			fRes := scanner.TestNode(fCtx, handler, dialer, targetDest)
			if fRes.Error != nil {
				return probePayload{}, fRes.Error
			}
			return probePayload{delayMs: fRes.Latency.Milliseconds()}, nil
		},
		func(p probePayload) int64 { return p.delayMs },
	)

	var exitInfo *core.ExitIPInfo
	fragMode := ""
	var fallbackDelayMs int64
	err := out.err

	if err == nil {
		exitInfo = out.value.exitInfo
		fallbackDelayMs = out.value.delayMs
		fragMode = out.fragTag
		if fragMode != "" && ctx.Err() == nil {
			exitTimeout := time.Duration(opts.FragTimeoutSec) * time.Second
			if exitTimeout <= 0 || exitTimeout > 3*time.Second {
				exitTimeout = 3 * time.Second
			}
			exCtx, cancelEx := context.WithTimeout(ctx, exitTimeout)
			exCtx = internet.ContextWithFragment(exCtx, out.mode)
			if fInfo, fErr := scanner.ProbeExitIP(exCtx, handler, dialer); fErr == nil && fInfo != nil {
				exitInfo = fInfo
			}
			cancelEx()
		}
	} else if ctx.Err() == nil {
		// Если direct вернул HTTPStatusError, пустой CF trace или фрагментация неприменима —
		// делаем 1 direct fallback 204.
		var httpStatusErr *core.HTTPStatusError
		cfContentErr := strings.Contains(strings.ToLower(err.Error()), "empty cloudflare trace response")
		if errors.As(err, &httpStatusErr) || cfContentErr || !shouldRetryWithFragment(err, cand) {
			fbCtx, cancelFb := context.WithTimeout(ctx, time.Duration(opts.TimeoutSec)*time.Second)
			fbRes := scanner.TestNode(fbCtx, handler, dialer, targetDest)
			cancelFb()
			if fbRes.Error == nil {
				err = nil
				exitInfo = nil
				fragMode = ""
				fallbackDelayMs = fbRes.Latency.Milliseconds()
			}
		}
	}

	if err != nil {
		return FullScanNodeResult{
			Link:    cand.link,
			Alive:   false,
			DelayMs: -1,
			Error:   err.Error(),
		}
	}

	// Шаг B: Контекст этапа 3 с учётом обнаруженной фрагментации
	stageCtx := ctx
	switch fragMode {
	case "tcp":
		stageCtx = internet.ContextWithFragment(stageCtx, internet.FragmentTCP)
	case "record":
		stageCtx = internet.ContextWithFragment(stageCtx, internet.FragmentRecord)
	}

	result := FullScanNodeResult{
		Link:     cand.link,
		Alive:    true,
		FragMode: fragMode,
	}
	if exitInfo != nil {
		result.ExitIP = exitInfo.IP
		result.CountryCode = exitInfo.CountryCode
		result.DelayMs = exitInfo.Latency.Milliseconds()
	} else {
		result.DelayMs = fallbackDelayMs
	}
	if result.DelayMs < 0 {
		result.DelayMs = 0
	}

	// Шаг C: Взаимоисключающая проверка — Конечный узел ИЛИ Сервисы
	if strings.TrimSpace(opts.EndpointURL) != "" {
		result.Services = nil
		if exitCompiled != nil {
			epTimeoutSec := opts.TimeoutSec
			if epTimeoutSec < 8 {
				epTimeoutSec = 8
			}
			epCtx, cancelEp := context.WithTimeout(stageCtx, time.Duration(epTimeoutSec)*time.Second)
			chainCtx := core.NewChainDialerCtx(epCtx, handler, dialer)
			epRes := scanner.TestNode(chainCtx, exitCompiled.handler, exitCompiled.dialer, targetDest)
			cancelEp()

			passed := epRes.Error == nil
			result.EndpointPassed = &passed
			if passed && epRes.Latency.Milliseconds() > 0 {
				result.DelayMs = epRes.Latency.Milliseconds()
			}
		} else {
			result.EndpointPassed = nil
		}
	} else {
		result.EndpointPassed = nil
		if len(enabledServices) > 0 {
			perSvcTimeout := serviceCheckTimeout(opts.TimeoutSec)
			if perSvcTimeout < 4500*time.Millisecond {
				perSvcTimeout = 4500 * time.Millisecond
			}
			batches := (len(enabledServices) + 3) / 4
			if batches < 1 {
				batches = 1
			}
			allSvcCtx, cancelSvc := context.WithTimeout(stageCtx, time.Duration(batches)*perSvcTimeout+2*time.Second)
			result.Services = scanner.CheckServicesAll(
				allSvcCtx,
				handler,
				dialer,
				enabledServices,
				perSvcTimeout,
				result.CountryCode,
			)
			cancelSvc()
		}
	}

	return result
}

type keyedGatePool struct {
	limit int
	mu    sync.Mutex
	gates map[string]chan struct{}
}

func newKeyedGatePool(limit int) *keyedGatePool {
	return &keyedGatePool{
		limit: limit,
		gates: make(map[string]chan struct{}),
	}
}

func (p *keyedGatePool) gateFor(key string) chan struct{} {
	p.mu.Lock()
	defer p.mu.Unlock()
	ch, ok := p.gates[key]
	if !ok {
		ch = make(chan struct{}, p.limit)
		p.gates[key] = ch
	}
	return ch
}

func (p *keyedGatePool) acquire(ctx context.Context, key string) (func(), bool) {
	ch := p.gateFor(key)
	select {
	case ch <- struct{}{}:
		return func() { <-ch }, true
	case <-ctx.Done():
		return nil, false
	}
}

func (p *keyedGatePool) tryAcquire(key string) (func(), bool) {
	ch := p.gateFor(key)
	select {
	case ch <- struct{}{}:
		return func() { <-ch }, true
	default:
		return nil, false
	}
}

type dispatchedCandidate struct {
	cand    parsedCandidate
	release func()
}

// dispatchCandidates распределяет кандидатов в dispatchChan без Head-of-Line blocking:
// если у кандидата занят лимит host или SNI, он остаётся в локальной очереди pending,
// а диспетчер сразу ищет следующего свободного кандидата.
func dispatchCandidates(
	ctx context.Context,
	aliveChan <-chan parsedCandidate,
	dispatchChan chan<- dispatchedCandidate,
	hostGates *keyedGatePool,
	sniGates *keyedGatePool,
	notify <-chan struct{},
) {
	defer close(dispatchChan)

	var pending []parsedCandidate
	inChan := aliveChan

	tryFlush := func() {
		for len(pending) > 0 {
			sent := false
			for i := 0; i < len(pending); i++ {
				cand := pending[i]
				hostKey, sniKey := candidateHostAndSNI(cand)
				releaseHost, ok := hostGates.tryAcquire(hostKey)
				if !ok {
					continue
				}
				releaseSNI, ok := sniGates.tryAcquire(sniKey)
				if !ok {
					releaseHost()
					continue
				}
				releaseAll := func() {
					releaseSNI()
					releaseHost()
				}
				select {
				case dispatchChan <- dispatchedCandidate{cand: cand, release: releaseAll}:
					last := len(pending) - 1
					pending[i] = pending[last]
					pending = pending[:last]
					sent = true
					break
				default:
					releaseAll()
					// Канал воркеров заполнен — ждём сигнала освобождения или нового кандидата.
					return
				}
			}
			if !sent {
				return
			}
		}
	}

	for {
		tryFlush()
		if inChan == nil && len(pending) == 0 {
			return
		}
		select {
		case <-ctx.Done():
			return
		case cand, ok := <-inChan:
			if !ok {
				inChan = nil
				continue
			}
			pending = append(pending, cand)
		case <-notify:
		}
	}
}

func candidateHostAndSNI(cand parsedCandidate) (string, string) {
	hostKey := ""
	if cand.dest.Address != nil {
		hostKey = strings.ToLower(strings.TrimSpace(cand.dest.Address.String()))
	}
	sniKey := ""
	if cand.stream != nil {
		switch sec := cand.stream.SecuritySettings.(type) {
		case *tls.Config:
			sniKey = strings.ToLower(strings.TrimSpace(sec.ServerName))
		case *reality.Config:
			sniKey = strings.ToLower(strings.TrimSpace(sec.ServerName))
		}
	}
	if sniKey == "" {
		sniKey = hostKey
	}
	return hostKey, sniKey
}

// RunFullScanPipeline запускает двухступенчатый пайплайн полного сканирования:
// 1) TCP pre-check (ошибки сразу отправляются в onResult с Alive=false).
// 2) Полная диагностика через InspectNode.
func RunFullScanPipeline(
	ctx context.Context,
	links []string,
	opts ScanOptions,
	onResult func(FullScanNodeResult),
	onComplete func(totalSuccess int64, totalFailed int64),
) {
	opts.normalize()
	if len(links) == 0 {
		if onComplete != nil {
			onComplete(0, 0)
		}
		return
	}

	targetDest := parseTargetDest(opts.DestURL)
	enabledServices := opts.EnabledServices()

	var exitCompiled *exitNodeCompiled
	if strings.TrimSpace(opts.EndpointURL) != "" {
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
	}

	coreScanner := core.NewScanner()

	var (
		successCount int64
		failCount    int64
	)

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
					if onResult != nil && ctx.Err() == nil {
						onResult(FullScanNodeResult{
							Link:    linkStr,
							Alive:   false,
							DelayMs: -1,
							Error:   err.Error(),
						})
					}
					continue
				}
				applyBindInterface(stream, opts.BindInterface)

				if dest.Network == net.Network_TCP {
					if tcpErr := tcpCache.Check(ctx, dest, opts.BindInterface, precheckTCP); tcpErr != nil {
						atomic.AddInt64(&failCount, 1)
						if onResult != nil && ctx.Err() == nil {
							onResult(FullScanNodeResult{
								Link:    linkStr,
								Alive:   false,
								DelayMs: -1,
								Error:   tcpErr.Error(),
							})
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

	var verifyWg sync.WaitGroup
	verifyWorkers := opts.VerifyConcurrency
	if len(enabledServices) > 0 && verifyWorkers > 12 {
		verifyWorkers = 12
	}
	if verifyWorkers > len(links) {
		verifyWorkers = len(links)
	}

	const (
		maxPerHost = 3
		maxPerSNI  = 12
	)
	hostGates := newKeyedGatePool(maxPerHost)
	sniGates := newKeyedGatePool(maxPerSNI)

	dispatchChan := make(chan dispatchedCandidate, verifyWorkers)
	notify := make(chan struct{}, 1)
	go dispatchCandidates(ctx, aliveChan, dispatchChan, hostGates, sniGates, notify)
	pacer := newDialPacer(opts.EffectiveDialRate(), opts.EffectiveDialBurst())
	ranker := newStrategyRankerWithSnapshot(opts.PreferredStrategy, opts.StrategySnapshot)

	for i := 0; i < verifyWorkers; i++ {
		verifyWg.Add(1)
		go func() {
			defer verifyWg.Done()
			for item := range dispatchChan {
				func(item dispatchedCandidate) {
					defer func() {
						item.release()
						select {
						case notify <- struct{}{}:
						default:
						}
					}()

					if err := pacer.Wait(ctx); err != nil {
						return
					}
					cand := item.cand
					handler, hErr := BuildProxyHandler(cand.config, cand.stream)
					if hErr != nil || handler == nil {
						atomic.AddInt64(&failCount, 1)
						errMsg := "failed to build proxy handler"
						if hErr != nil {
							errMsg = hErr.Error()
						}
						if onResult != nil && ctx.Err() == nil {
							onResult(FullScanNodeResult{
								Link:    cand.link,
								Alive:   false,
								DelayMs: -1,
								Error:   errMsg,
							})
						}
						return
					}
					dialer := &customDialer{streamSettings: cand.stream}

					res := inspectNodeWithRanker(ctx, coreScanner, cand, handler, dialer, opts, exitCompiled, targetDest, enabledServices, ranker)

					if res.Alive {
						atomic.AddInt64(&successCount, 1)
					} else {
						atomic.AddInt64(&failCount, 1)
					}
					if onResult != nil && ctx.Err() == nil {
						onResult(res)
					}
				}(item)
			}
		}()
	}

	verifyWg.Wait()
	saveLastStrategySnapshot(ranker, opts)
	if onComplete != nil {
		onComplete(atomic.LoadInt64(&successCount), atomic.LoadInt64(&failCount))
	}
}
