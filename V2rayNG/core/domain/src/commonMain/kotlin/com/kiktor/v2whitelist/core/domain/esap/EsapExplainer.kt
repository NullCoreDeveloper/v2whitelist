package com.kiktor.v2whitelist.core.domain.esap

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Детерминированный (без нейросети) текстовый объяснитель ЭСАП / ASAP
 * с полной поддержкой 4 языков: RU, EN, FA, ZH.
 */
object EsapExplainer {

    fun explainEntity(
        stats: EsapEntityStats,
        breakdown: EsapScoreBreakdown,
        mode: EsapMode,
        locale: EsapLocale
    ): String {
        val parts = mutableListOf<String>()

        val tier = when {
            breakdown.totalScore >= 72.0 -> when (locale) {
                EsapLocale.RU -> "Высокий приоритет"
                EsapLocale.EN -> "High priority"
                EsapLocale.FA -> "اولویت بالا"
                EsapLocale.ZH -> "高优先级"
            }
            breakdown.totalScore >= 48.0 -> when (locale) {
                EsapLocale.RU -> "Средний приоритет"
                EsapLocale.EN -> "Balanced priority"
                EsapLocale.FA -> "اولویت متعادل"
                EsapLocale.ZH -> "中等优先级"
            }
            else -> when (locale) {
                EsapLocale.RU -> "Пониженный приоритет"
                EsapLocale.EN -> "Low priority"
                EsapLocale.FA -> "اولویت پایین"
                EsapLocale.ZH -> "低优先级"
            }
        }
        parts.add(tier)

        if (breakdown.aliveRate != null) {
            val alivePct = (breakdown.aliveRate * 100.0).roundToInt()
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "рабочих ${alivePct}%"
                    EsapLocale.EN -> "alive ${alivePct}%"
                    EsapLocale.FA -> "فعال ${alivePct}%"
                    EsapLocale.ZH -> "可用率 ${alivePct}%"
                }
            )
        } else if (stats.weightedSmartHits > 0.05) {
            val hits = stats.weightedSmartHits.roundToInt().coerceAtLeast(1)
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "быстрых откликов ~$hits (без полного скана)"
                    EsapLocale.EN -> "~$hits quick hits (no full scan yet)"
                    EsapLocale.FA -> "~$hits پاسخ سریع (بدون اسکن کامل)"
                    EsapLocale.ZH -> "约 $hits 次快速命中（尚无完整扫描）"
                }
            )
        }

        if (mode == EsapMode.SERVICES && breakdown.serviceRate != null) {
            val svcPct = (breakdown.serviceRate * 100.0).roundToInt()
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "сервисы OK у ${svcPct}% проверенных"
                    EsapLocale.EN -> "services OK on ${svcPct}% checked"
                    EsapLocale.FA -> "سرویس‌ها سالم در ${svcPct}% موارد بررسی‌شده"
                    EsapLocale.ZH -> "已测节点服务通过率 ${svcPct}%"
                }
            )
        } else if (mode == EsapMode.EXIT_NODE && breakdown.exitNodeRate != null) {
            val exitPct = (breakdown.exitNodeRate * 100.0).roundToInt()
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "конечный узел OK ${exitPct}%"
                    EsapLocale.EN -> "exit node OK ${exitPct}%"
                    EsapLocale.FA -> "گره خروجی سالم ${exitPct}%"
                    EsapLocale.ZH -> "出口节点成功 ${exitPct}%"
                }
            )
        }

        if (breakdown.avgSpeedMbps != null) {
            val spdStr = formatOneDecimal(breakdown.avgSpeedMbps)
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "ср. скорость ${spdStr} Мбит/с"
                    EsapLocale.EN -> "avg speed ${spdStr} Mbps"
                    EsapLocale.FA -> "میانگین سرعت ${spdStr} Mbps"
                    EsapLocale.ZH -> "均速 ${spdStr} Mbps"
                }
            )
        }

        if (stats.weightedSessions > 0.05) {
            val avgMin = ((stats.weightedUptimeSec / stats.weightedSessions) / 60.0).roundToInt().coerceAtLeast(0)
            val failPct = ((stats.weightedFailures / stats.weightedSessions.coerceAtLeast(1.0)) * 100.0).roundToInt()
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "стабильность ${avgMin} мин (сбоев ${failPct}%)"
                    EsapLocale.EN -> "stability ${avgMin}m avg (failures ${failPct}%)"
                    EsapLocale.FA -> "پایداری میانگین ${avgMin} دقیقه (خطا ${failPct}%)"
                    EsapLocale.ZH -> "稳定性均 ${avgMin} 分钟 (故障 ${failPct}%)"
                }
            )
        }

        if (breakdown.avgLatencyMs != null) {
            val ping = breakdown.avgLatencyMs.roundToInt()
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "пинг ${ping} мс (мин. вес)"
                    EsapLocale.EN -> "ping ${ping} ms (low weight)"
                    EsapLocale.FA -> "پینگ ${ping} ms (وزن کم)"
                    EsapLocale.ZH -> "延迟 ${ping} ms (低权重)"
                }
            )
        }

        if ((stats.weightedChecked + stats.weightedSmartHits) < 3.0) {
            parts.add(
                when (locale) {
                    EsapLocale.RU -> "мало замеров — рейтинг сглажен"
                    EsapLocale.EN -> "few samples — score smoothed"
                    EsapLocale.FA -> "نمونه کم — امتیاز هموار شده است"
                    EsapLocale.ZH -> "样本较少 — 评分已平滑处理"
                }
            )
        }

        return parts.joinToString(" • ")
    }

    fun explainReport(report: EsapReport, locale: EsapLocale): String {
        val ctxLabel = contextLabel(report.networkContext, locale)
        val modeLabel = modeLabel(report.mode, locale)
        val sourceLabel = sourceLabel(report.source, locale)

        if (report.source == EsapReportSource.SESSION_END) {
            val mins = ((report.uptimeSeconds ?: 0L) / 60L).toInt()
            val secs = ((report.uptimeSeconds ?: 0L) % 60L).toInt()
            val statusStr = if (report.endedByFailure == true) {
                when (locale) {
                    EsapLocale.RU -> "обрыв / failover"
                    EsapLocale.EN -> "node failure / failover"
                    EsapLocale.FA -> "قطعی گره / تغییر خودکار"
                    EsapLocale.ZH -> "节点故障 / 自动切换"
                }
            } else {
                when (locale) {
                    EsapLocale.RU -> "ручное отключение (без штрафа)"
                    EsapLocale.EN -> "manual disconnect (no penalty)"
                    EsapLocale.FA -> "قطع دستی کاربر (بدون جریمه)"
                    EsapLocale.ZH -> "用户手动断开（不扣分）"
                }
            }
            val deltaText = formatAdjustments(report.adjustments, locale)
            return when (locale) {
                EsapLocale.RU -> "$sourceLabel ($ctxLabel, $modeLabel): сессия ${mins}м ${secs}с, исход — $statusStr. $deltaText"
                EsapLocale.EN -> "$sourceLabel ($ctxLabel, $modeLabel): session ${mins}m ${secs}s, outcome — $statusStr. $deltaText"
                EsapLocale.FA -> "$sourceLabel ($ctxLabel، $modeLabel): نشست ${mins}د ${secs}ث، نتیجه — $statusStr. $deltaText"
                EsapLocale.ZH -> "$sourceLabel ($ctxLabel, $modeLabel): 会话 ${mins}分${secs}秒，结果 — $statusStr。$deltaText"
            }.trim()
        }

        val alivePct = if (report.totalChecked > 0) {
            ((report.totalAlive.toDouble() / report.totalChecked) * 100.0).roundToInt()
        } else 0

        val extra = buildList {
            if (report.serviceCheckedCount > 0) {
                add(
                    when (locale) {
                        EsapLocale.RU -> "сервисы: ${report.serviceMajorityOkCount}/${report.serviceCheckedCount}"
                        EsapLocale.EN -> "services: ${report.serviceMajorityOkCount}/${report.serviceCheckedCount}"
                        EsapLocale.FA -> "سرویس‌ها: ${report.serviceMajorityOkCount}/${report.serviceCheckedCount}"
                        EsapLocale.ZH -> "服务通过: ${report.serviceMajorityOkCount}/${report.serviceCheckedCount}"
                    }
                )
            }
            if (report.exitNodeCheckedCount > 0) {
                add(
                    when (locale) {
                        EsapLocale.RU -> "конечный узел: ${report.exitNodeOkCount}/${report.exitNodeCheckedCount}"
                        EsapLocale.EN -> "exit node: ${report.exitNodeOkCount}/${report.exitNodeCheckedCount}"
                        EsapLocale.FA -> "گره خروجی: ${report.exitNodeOkCount}/${report.exitNodeCheckedCount}"
                        EsapLocale.ZH -> "出口节点: ${report.exitNodeOkCount}/${report.exitNodeCheckedCount}"
                    }
                )
            }
            if (report.speedTestedCount > 0 && report.avgSpeedMbps != null) {
                val spd = formatOneDecimal(report.avgSpeedMbps)
                add(
                    when (locale) {
                        EsapLocale.RU -> "скорость замерена у ${report.speedTestedCount} (ср. $spd Мбит/с)"
                        EsapLocale.EN -> "speed tested on ${report.speedTestedCount} (avg $spd Mbps)"
                        EsapLocale.FA -> "تست سرعت روی ${report.speedTestedCount} سرور (میانگین $spd Mbps)"
                        EsapLocale.ZH -> "已测速 ${report.speedTestedCount} 个节点 (均速 $spd Mbps)"
                    }
                )
            }
        }.joinToString(", ")

        val extraPart = if (extra.isNotBlank()) " ($extra)" else ""
        val deltaText = formatAdjustments(report.adjustments, locale)

        if (report.source == EsapReportSource.SMART_CONNECT) {
            return when (locale) {
                EsapLocale.RU -> "$sourceLabel [$ctxLabel • $modeLabel]: откликнулось ${report.totalAlive}$extraPart. $deltaText"
                EsapLocale.EN -> "$sourceLabel [$ctxLabel • $modeLabel]: responded ${report.totalAlive}$extraPart. $deltaText"
                EsapLocale.FA -> "$sourceLabel [$ctxLabel • $modeLabel]: پاسخ‌داده ${report.totalAlive}$extraPart. $deltaText"
                EsapLocale.ZH -> "$sourceLabel [$ctxLabel • $modeLabel]: 已响应 ${report.totalAlive}$extraPart。$deltaText"
            }.trim()
        }

        return when (locale) {
            EsapLocale.RU -> "$sourceLabel [$ctxLabel • $modeLabel]: проверено ${report.totalChecked}, рабочих ${report.totalAlive} (${alivePct}%)$extraPart. $deltaText"
            EsapLocale.EN -> "$sourceLabel [$ctxLabel • $modeLabel]: checked ${report.totalChecked}, alive ${report.totalAlive} (${alivePct}%)$extraPart. $deltaText"
            EsapLocale.FA -> "$sourceLabel [$ctxLabel • $modeLabel]: بررسی‌شده ${report.totalChecked}، فعال ${report.totalAlive} (${alivePct}%)$extraPart. $deltaText"
            EsapLocale.ZH -> "$sourceLabel [$ctxLabel • $modeLabel]: 已检 ${report.totalChecked}，可用 ${report.totalAlive} (${alivePct}%)$extraPart。$deltaText"
        }.trim()
    }

    fun sourceLabel(source: EsapReportSource, locale: EsapLocale): String = when (source) {
        EsapReportSource.FULL_SCAN -> when (locale) {
            EsapLocale.RU -> "Полный скан"
            EsapLocale.EN -> "Full scan"
            EsapLocale.FA -> "اسکن کامل"
            EsapLocale.ZH -> "完整扫描"
        }
        EsapReportSource.FULL_SCAN_INTERRUPTED -> when (locale) {
            EsapLocale.RU -> "Полный скан (прерван)"
            EsapLocale.EN -> "Full scan (interrupted)"
            EsapLocale.FA -> "اسکن کامل (متوقف‌شده)"
            EsapLocale.ZH -> "完整扫描（已中断）"
        }
        EsapReportSource.SMART_CONNECT -> when (locale) {
            EsapLocale.RU -> "Обычное подключение"
            EsapLocale.EN -> "Smart Connect"
            EsapLocale.FA -> "اتصال هوشمند"
            EsapLocale.ZH -> "智能连接"
        }
        EsapReportSource.SESSION_END -> when (locale) {
            EsapLocale.RU -> "Итог сессии"
            EsapLocale.EN -> "Session summary"
            EsapLocale.FA -> "خلاصه نشست"
            EsapLocale.ZH -> "会话总结"
        }
    }

    fun contextLabel(context: EsapNetworkContext, locale: EsapLocale): String = when (context) {
        EsapNetworkContext.WHITELIST -> when (locale) {
            EsapLocale.RU -> "БС"
            EsapLocale.EN -> "WL"
            EsapLocale.FA -> "لیست سفید"
            EsapLocale.ZH -> "白名单"
        }
        EsapNetworkContext.BLACKLIST -> when (locale) {
            EsapLocale.RU -> "ЧС"
            EsapLocale.EN -> "BL"
            EsapLocale.FA -> "لیست سیاه"
            EsapLocale.ZH -> "黑名单"
        }
    }

    fun modeLabel(mode: EsapMode, locale: EsapLocale): String = when (mode) {
        EsapMode.STANDARD -> when (locale) {
            EsapLocale.RU -> "Обычный"
            EsapLocale.EN -> "Standard"
            EsapLocale.FA -> "عادی"
            EsapLocale.ZH -> "标准"
        }
        EsapMode.SERVICES -> when (locale) {
            EsapLocale.RU -> "Сервисы"
            EsapLocale.EN -> "Services"
            EsapLocale.FA -> "سرویس‌ها"
            EsapLocale.ZH -> "服务检测"
        }
        EsapMode.EXIT_NODE -> when (locale) {
            EsapLocale.RU -> "Конечный узел"
            EsapLocale.EN -> "Exit Node"
            EsapLocale.FA -> "گره خروجی"
            EsapLocale.ZH -> "出口节点"
        }
    }

    private fun formatAdjustments(adjustments: List<EsapAdjustmentDelta>, locale: EsapLocale): String {
        if (adjustments.isEmpty()) {
            return when (locale) {
                EsapLocale.RU -> "Веса остались без заметных сдвигов."
                EsapLocale.EN -> "Weights remained stable."
                EsapLocale.FA -> "وزن‌ها بدون تغییر محسوس باقی ماندند."
                EsapLocale.ZH -> "权重保持稳定。"
            }
        }
        val items = adjustments.take(3).joinToString(", ") { delta ->
            val diff = delta.scoreAfter - delta.scoreBefore
            val sign = if (diff >= 0) "+" else "-"
            "${delta.entityName}: $sign${formatOneDecimal(abs(diff))}"
        }
        return when (locale) {
            EsapLocale.RU -> "Скорректированы веса: $items."
            EsapLocale.EN -> "Adjusted weights: $items."
            EsapLocale.FA -> "تنظیم وزن‌ها: $items."
            EsapLocale.ZH -> "权重已调整: $items。"
        }
    }

    fun formatOneDecimal(value: Double): String {
        val tenths = (value * 10.0).roundToInt()
        val whole = tenths / 10
        val frac = abs(tenths % 10)
        return "$whole.$frac"
    }
}
