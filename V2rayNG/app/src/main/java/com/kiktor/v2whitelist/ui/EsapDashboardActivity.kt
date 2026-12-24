package com.kiktor.v2whitelist.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.domain.esap.EsapContextBucket
import com.kiktor.v2whitelist.core.domain.esap.EsapEntityStats
import com.kiktor.v2whitelist.core.domain.esap.EsapExplainer
import com.kiktor.v2whitelist.core.domain.esap.EsapLocale
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapReport
import com.kiktor.v2whitelist.core.domain.esap.EsapScoreBreakdown
import com.kiktor.v2whitelist.core.domain.esap.EsapScorer
import com.kiktor.v2whitelist.core.domain.esap.EsapStoreState
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
import com.kiktor.v2whitelist.databinding.ActivityEsapDashboardBinding
import com.kiktor.v2whitelist.handler.AndroidEsapManager
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Экран аналитики и графиков ЭСАП / ASAP на Android (вызывается из Geek Mode).
 */
class EsapDashboardActivity : BaseActivity() {

    private val binding by lazy { ActivityEsapDashboardBinding.inflate(layoutInflater) }

    private var selectedContext = AndroidEsapManager.resolveNetworkContext()
    private var selectedMode = EsapMode.STANDARD
    private var userChangedContext = false
    private var updatingStrategyChips = false
    private val expandedReportIds = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentViewWithToolbar(
            binding.root,
            showHomeAsUp = true,
            title = getString(R.string.esap_panel_title)
        )

        AndroidEsapManager.ensureLoaded(this)

        binding.toggleEsapContext.check(
            if (selectedContext == EsapNetworkContext.WHITELIST) R.id.btn_esap_wl else R.id.btn_esap_bl
        )
        binding.toggleEsapMode.check(R.id.btn_esap_mode_std)

        lifecycleScope.launch {
            val resolved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    if (com.kiktor.v2whitelist.handler.V2RayServiceManager.isRunning()) {
                        val phys = com.kiktor.v2whitelist.handler.SmartFailoverManager.arbitratePhysicalNetwork(this@EsapDashboardActivity)
                        AndroidEsapManager.resolveFromPhysicalState(phys)
                    } else {
                        val status = com.kiktor.v2whitelist.handler.NetworkManager.checkInternetStatus()
                        AndroidEsapManager.resolveNetworkContext(status)
                    }
                }.getOrElse { AndroidEsapManager.resolveNetworkContext() }
            }
            if (!userChangedContext && selectedContext != resolved) {
                selectedContext = resolved
                binding.toggleEsapContext.check(
                    if (resolved == EsapNetworkContext.WHITELIST) R.id.btn_esap_wl else R.id.btn_esap_bl
                )
                render(AndroidEsapManager.state.value)
            }
        }

        binding.toggleEsapContext.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val next = if (checkedId == R.id.btn_esap_bl) {
                EsapNetworkContext.BLACKLIST
            } else {
                EsapNetworkContext.WHITELIST
            }
            if (next != selectedContext) {
                userChangedContext = true
                selectedContext = next
                render(AndroidEsapManager.state.value)
            }
        }

        binding.toggleEsapMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMode = when (checkedId) {
                R.id.btn_esap_mode_svc -> EsapMode.SERVICES
                R.id.btn_esap_mode_exit -> EsapMode.EXIT_NODE
                else -> EsapMode.STANDARD
            }
            render(AndroidEsapManager.state.value)
        }

        binding.btnEsapHelp.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.esap_help_title)
                .setMessage(R.string.esap_help_body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        binding.btnEsapClear.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.esap_clear_confirm_title)
                .setMessage(R.string.esap_clear_confirm_desc)
                .setPositiveButton(R.string.esap_clear_btn) { _, _ ->
                    AndroidEsapManager.clearAll(this)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        setupStrategyAnalyzerControls()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AndroidEsapManager.state.collect { storeState ->
                    render(storeState)
                }
            }
        }
    }

    private fun setupStrategyAnalyzerControls() {
        binding.chipPacer40.text = getString(R.string.esap_strategy_per_sec, 40)
        binding.chipPacer70.text = getString(R.string.esap_strategy_per_sec, 70)
        binding.chipPacer120.text = getString(R.string.esap_strategy_per_sec, 120)
        binding.chipHedge500.text = getString(R.string.esap_strategy_ms, 500)
        binding.chipHedge900.text = getString(R.string.esap_strategy_ms, 900)
        binding.chipHedge1500.text = getString(R.string.esap_strategy_ms, 1500)

        binding.btnStrategyReset.setOnClickListener {
            AndroidEsapManager.resetStrategySnapshot(this, selectedContext)
        }

        binding.chipGroupStrategyPreferred.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingStrategyChips) return@setOnCheckedStateChangeListener
            val value = when (checkedIds.firstOrNull()) {
                R.id.chip_pref_direct -> "direct"
                R.id.chip_pref_tcp -> "tcp"
                R.id.chip_pref_record -> "record"
                else -> ""
            }
            val current = AndroidEsapManager.state.value.bucketFor(selectedContext).strategyPreferences
            if (!current.preferredStrategy.equals(value, ignoreCase = true)) {
                AndroidEsapManager.updateStrategyPreferences(
                    this,
                    selectedContext,
                    current.copy(preferredStrategy = value)
                )
            }
        }

        binding.chipGroupStrategyPacer.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingStrategyChips) return@setOnCheckedStateChangeListener
            val value = when (checkedIds.firstOrNull()) {
                R.id.chip_pacer_40 -> 40
                R.id.chip_pacer_70 -> 70
                R.id.chip_pacer_120 -> 120
                R.id.chip_pacer_off -> -1
                else -> 0
            }
            val current = AndroidEsapManager.state.value.bucketFor(selectedContext).strategyPreferences
            if (current.dialStartsPerSec != value) {
                AndroidEsapManager.updateStrategyPreferences(
                    this,
                    selectedContext,
                    current.copy(dialStartsPerSec = value)
                )
            }
        }

        binding.chipGroupStrategyHedge.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingStrategyChips) return@setOnCheckedStateChangeListener
            val value = when (checkedIds.firstOrNull()) {
                R.id.chip_hedge_500 -> 500
                R.id.chip_hedge_900 -> 900
                R.id.chip_hedge_1500 -> 1500
                R.id.chip_hedge_off -> -1
                else -> V2WStrategyPreferences().hedgeDelayMs
            }
            val current = AndroidEsapManager.state.value.bucketFor(selectedContext).strategyPreferences
            if (current.hedgeDelayMs != value) {
                AndroidEsapManager.updateStrategyPreferences(
                    this,
                    selectedContext,
                    current.copy(hedgeDelayMs = value)
                )
            }
        }
    }

    private fun strategyDisplayName(name: String): String = when (name.lowercase(Locale.US)) {
        "direct" -> "Direct"
        "tcp" -> "TCP Fragment"
        "record" -> "TLS Record"
        else -> name
    }

    private fun renderStrategyAnalyzer(bucket: EsapContextBucket) {
        val snapshot = bucket.strategySnapshot
        val prefs = bucket.strategyPreferences

        updatingStrategyChips = true
        try {
            val prefId = when (prefs.preferredStrategy.lowercase(Locale.US)) {
                "direct" -> R.id.chip_pref_direct
                "tcp" -> R.id.chip_pref_tcp
                "record" -> R.id.chip_pref_record
                else -> R.id.chip_pref_auto
            }
            if (binding.chipGroupStrategyPreferred.checkedChipId != prefId) {
                binding.chipGroupStrategyPreferred.check(prefId)
            }

            val pacerId = when (prefs.dialStartsPerSec) {
                40 -> R.id.chip_pacer_40
                70 -> R.id.chip_pacer_70
                120 -> R.id.chip_pacer_120
                -1 -> R.id.chip_pacer_off
                else -> R.id.chip_pacer_auto
            }
            if (binding.chipGroupStrategyPacer.checkedChipId != pacerId) {
                binding.chipGroupStrategyPacer.check(pacerId)
            }

            val hedgeId = when (prefs.hedgeDelayMs) {
                500 -> R.id.chip_hedge_500
                1500 -> R.id.chip_hedge_1500
                -1 -> R.id.chip_hedge_off
                else -> R.id.chip_hedge_900
            }
            if (binding.chipGroupStrategyHedge.checkedChipId != hedgeId) {
                binding.chipGroupStrategyHedge.check(hedgeId)
            }
        } finally {
            updatingStrategyChips = false
        }

        if (snapshot == null || snapshot.strategies.isEmpty()) {
            binding.tvStrategyLeader.visibility = View.GONE
            binding.btnStrategyReset.visibility = if (snapshot != null) View.VISIBLE else View.GONE
            binding.tvStrategyEmpty.visibility = View.VISIBLE
            binding.containerV2wStrategies.visibility = View.GONE
            binding.tvStrategySummary.visibility = View.GONE
            return
        }

        binding.tvStrategyLeader.visibility = View.VISIBLE
        binding.tvStrategyLeader.text = getString(
            R.string.esap_strategy_leader,
            strategyDisplayName(snapshot.bestStrategy)
        )
        binding.btnStrategyReset.visibility = View.VISIBLE
        binding.tvStrategyEmpty.visibility = View.GONE
        binding.containerV2wStrategies.visibility = View.VISIBLE
        binding.tvStrategySummary.visibility = View.VISIBLE

        val container = binding.containerV2wStrategies
        container.removeAllViews()
        val dp8 = Utils.dp2px(this, 8)
        val dp4 = Utils.dp2px(this, 4)

        snapshot.strategies.sortedByDescending { it.score }.forEachIndexed { idx, metric ->
            val isLeader = metric.name == snapshot.bestStrategy
            val scoreInt = metric.score.roundToInt().coerceIn(0, 100)
            val pct = (metric.successRate * 100.0).roundToInt()
            val latStr = if (metric.avgLatencyMs > 0.0) {
                getString(R.string.esap_strategy_ms, metric.avgLatencyMs.roundToInt())
            } else "—"
            val weightStr = String.format(Locale.US, "%.2f", metric.weight)
            val barColor = when {
                metric.score >= 65.0 -> Color.parseColor("#2E7D32")
                metric.score >= 45.0 -> Color.parseColor("#EF6C00")
                else -> Color.parseColor("#C62828")
            }

            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, if (idx > 0) dp8 else 0, 0, dp4)
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val nameTv = TextView(this).apply {
                text = strategyDisplayName(metric.name) + if (isLeader) " ★" else ""
                textSize = 13f
                setTypeface(null, if (isLeader) Typeface.BOLD else Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val metricTv = TextView(this).apply {
                text = getString(R.string.esap_strategy_metric, scoreInt, pct, latStr, weightStr)
                textSize = 11f
                alpha = 0.78f
            }
            header.addView(nameTv)
            header.addView(metricTv)
            rowLayout.addView(header)

            val progress = LinearProgressIndicator(this).apply {
                max = 100
                progress = scoreInt.coerceAtLeast(2)
                setIndicatorColor(barColor)
                trackCornerRadius = dp4
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp4
                }
            }
            rowLayout.addView(progress)
            container.addView(rowLayout)
        }

        val pacerLabel = if (snapshot.dialStartsPerSec <= 0) {
            getString(R.string.esap_strategy_off)
        } else {
            getString(R.string.esap_strategy_per_sec, snapshot.dialStartsPerSec)
        }
        val hedgeLabel = if (snapshot.hedgeDelayMs <= 0) {
            getString(R.string.esap_strategy_off)
        } else {
            getString(R.string.esap_strategy_ms, snapshot.hedgeDelayMs)
        }
        binding.tvStrategySummary.text = getString(
            R.string.esap_strategy_summary,
            snapshot.totalSuccess.roundToInt(),
            pacerLabel,
            snapshot.dialBurst,
            hedgeLabel
        )
    }

    override fun onResume() {
        super.onResume()
        AndroidEsapManager.refreshFromDiskIfNeeded(this)
    }

    private fun currentEsapLocale(): EsapLocale {
        val lang = resources.configuration.locales[0]?.language
        return EsapLocale.fromLanguageTag(lang)
    }

    private fun render(storeState: EsapStoreState) {
        val locale = currentEsapLocale()
        val bucket = storeState.bucketFor(selectedContext)
        renderStrategyAnalyzer(bucket)

        val subs = bucket.subscriptions.values
            .filter { hasEsapEvidence(it) }
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedWith(
                compareByDescending<Pair<EsapEntityStats, EsapScoreBreakdown>> { it.first.totalSamplesSeen > 0 }
                    .thenByDescending { it.second.totalScore }
            )

        val locs = bucket.globalTags.values
            .filter { hasEsapEvidence(it) }
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedWith(
                compareByDescending<Pair<EsapEntityStats, EsapScoreBreakdown>> { it.first.totalSamplesSeen > 0 }
                    .thenByDescending { it.second.totalScore }
            )
            .take(12)

        val snis = bucket.snis.values
            .filter { hasEsapEvidence(it) }
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedWith(
                compareByDescending<Pair<EsapEntityStats, EsapScoreBreakdown>> { it.first.totalSamplesSeen > 0 }
                    .thenByDescending { it.second.totalScore }
            )
            .take(12)

        val reports = storeState.reports.filter { it.networkContext == selectedContext }

        val isCompletelyEmpty = subs.isEmpty() && reports.isEmpty()
        binding.cardEsapEmpty.visibility = if (isCompletelyEmpty) View.VISIBLE else View.GONE
        binding.layoutEsapContent.visibility = if (isCompletelyEmpty) View.GONE else View.VISIBLE
        if (isCompletelyEmpty) return

        populateEntityContainer(binding.containerEsapSubs, subs, includeExplanation = true, locale = locale)
        populateEntityContainer(binding.containerEsapLocations, locs, includeExplanation = false, locale = locale)
        populateEntityContainer(binding.containerEsapSnis, snis, includeExplanation = false, locale = locale)
        populateReports(reports, locale)
    }

    private fun hasEsapEvidence(stats: EsapEntityStats): Boolean =
        stats.totalSamplesSeen > 0 ||
            stats.weightedChecked > 0.05 ||
            stats.weightedSmartHits > 0.05 ||
            stats.weightedSpeedCount > 0.05 ||
            stats.weightedSessions > 0.05

    private fun populateEntityContainer(
        container: LinearLayout,
        items: List<Pair<EsapEntityStats, EsapScoreBreakdown>>,
        includeExplanation: Boolean,
        locale: EsapLocale
    ) {
        container.removeAllViews()
        if (items.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = getString(R.string.esap_empty_section)
                textSize = 13f
                alpha = 0.7f
            }
            container.addView(emptyTv)
            return
        }

        val dp8 = Utils.dp2px(this, 8)
        val dp4 = Utils.dp2px(this, 4)
        val samplesLabel = getString(R.string.esap_samples_label)

        items.forEachIndexed { idx, (stats, breakdown) ->
            val hasSamples = stats.totalSamplesSeen > 0
            val scoreInt = breakdown.totalScore.roundToInt().coerceIn(0, 100)
            val alivePart = breakdown.aliveRate?.let { " • ${(it * 100.0).roundToInt()}%" } ?: ""
            val barColor = when {
                !hasSamples -> Color.parseColor("#757575")
                scoreInt >= 70 -> Color.parseColor("#2E7D32")
                scoreInt >= 45 -> Color.parseColor("#EF6C00")
                else -> Color.parseColor("#C62828")
            }

            val extra = when {
                selectedMode == EsapMode.SERVICES && breakdown.serviceRate != null ->
                    " | SVC ${(breakdown.serviceRate!! * 100.0).roundToInt()}%"
                selectedMode == EsapMode.EXIT_NODE && breakdown.exitNodeRate != null ->
                    " | EXIT ${(breakdown.exitNodeRate!! * 100.0).roundToInt()}%"
                breakdown.avgSpeedMbps != null ->
                    " | ${EsapExplainer.formatOneDecimal(breakdown.avgSpeedMbps!!)} Mbps"
                else -> ""
            }

            val itemLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, if (idx > 0) dp8 else 0, 0, dp4)
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val nameTv = TextView(this).apply {
                text = stats.displayName
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val metricTv = TextView(this).apply {
                val scoreLabel = if (hasSamples) "$scoreInt/100" else "—/100"
                text = "$scoreLabel$alivePart$extra • $samplesLabel: ${stats.totalSamplesSeen}"
                textSize = 12f
                setTextColor(barColor)
            }
            headerRow.addView(nameTv)
            headerRow.addView(metricTv)
            itemLayout.addView(headerRow)

            val progress = LinearProgressIndicator(this).apply {
                max = 100
                progress = if (hasSamples) scoreInt.coerceAtLeast(3) else 0
                setIndicatorColor(barColor)
                trackCornerRadius = dp4
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp4
                }
            }
            itemLayout.addView(progress)

            if (includeExplanation) {
                val expTv = TextView(this).apply {
                    text = EsapExplainer.explainEntity(stats, breakdown, selectedMode, locale)
                    textSize = 12f
                    alpha = 0.78f
                    setPadding(0, dp4, 0, 0)
                }
                itemLayout.addView(expTv)
            }

            container.addView(itemLayout)
        }
    }

    private fun populateReports(reports: List<EsapReport>, locale: EsapLocale) {
        val container = binding.containerEsapReports
        container.removeAllViews()
        if (reports.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = getString(R.string.esap_empty_section)
                textSize = 13f
                alpha = 0.7f
            }
            container.addView(emptyTv)
            return
        }

        val dp12 = Utils.dp2px(this, 12)
        val dp8 = Utils.dp2px(this, 8)
        val dp6 = Utils.dp2px(this, 6)
        val dateFmt = SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault())

        for (report in reports) {
            val isExpanded = expandedReportIds.contains(report.id)
            val card = MaterialCardView(this).apply {
                radius = dp12.toFloat()
                cardElevation = 0f
                strokeWidth = Utils.dp2px(this@EsapDashboardActivity, 1)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp8
                }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp12, dp12, dp12, dp12)
            }

            val titleTv = TextView(this).apply {
                text = "${EsapExplainer.sourceLabel(report.source, locale)} • ${EsapExplainer.contextLabel(report.networkContext, locale)} • ${EsapExplainer.modeLabel(report.mode, locale)}"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
            }
            val subTv = TextView(this).apply {
                val top = report.topSubscriptionName?.let { " • Top: $it" } ?: ""
                text = "${dateFmt.format(Date(report.timestampMs))} • ${report.totalAlive}/${report.totalChecked}$top"
                textSize = 12f
                alpha = 0.75f
            }
            val detailTv = TextView(this).apply {
                text = EsapExplainer.explainReport(report, locale)
                textSize = 12f
                setPadding(0, dp6, 0, 0)
                visibility = if (isExpanded) View.VISIBLE else View.GONE
            }

            inner.addView(titleTv)
            inner.addView(subTv)
            inner.addView(detailTv)
            card.addView(inner)

            card.setOnClickListener {
                if (expandedReportIds.contains(report.id)) {
                    expandedReportIds.remove(report.id)
                    detailTv.visibility = View.GONE
                } else {
                    expandedReportIds.add(report.id)
                    detailTv.visibility = View.VISIBLE
                }
            }

            container.addView(card)
        }
    }
}
