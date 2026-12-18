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
import com.kiktor.v2whitelist.core.domain.esap.EsapEntityStats
import com.kiktor.v2whitelist.core.domain.esap.EsapExplainer
import com.kiktor.v2whitelist.core.domain.esap.EsapLocale
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapReport
import com.kiktor.v2whitelist.core.domain.esap.EsapScoreBreakdown
import com.kiktor.v2whitelist.core.domain.esap.EsapScorer
import com.kiktor.v2whitelist.core.domain.esap.EsapStoreState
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

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AndroidEsapManager.state.collect { storeState ->
                    render(storeState)
                }
            }
        }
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
