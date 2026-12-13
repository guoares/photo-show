package com.guoares.photoshow.util

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object MediaDateFilterUtil {

    private val ISO_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val YEAR_MONTH_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")

    fun parseStartOfDayMs(isoDate: String, zoneId: ZoneId = ZoneId.systemDefault()): Long? {
        val trimmed = isoDate.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            LocalDate.parse(trimmed, ISO_DATE_FMT)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()
    }

    fun parseEndOfDayMs(isoDate: String, zoneId: ZoneId = ZoneId.systemDefault()): Long? {
        val trimmed = isoDate.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            LocalDate.parse(trimmed, ISO_DATE_FMT)
                .plusDays(1)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli() - 1L
        }.getOrNull()
    }

    fun normalizeRangeMs(
        startDate: String,
        endDate: String,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Pair<Long?, Long?> {
        val startMs = parseStartOfDayMs(startDate, zoneId)
        val endMs = parseEndOfDayMs(endDate, zoneId)
        if (startMs != null && endMs != null && startMs > endMs) {
            val swappedStart = parseStartOfDayMs(endDate, zoneId)
            val swappedEnd = parseEndOfDayMs(startDate, zoneId)
            return swappedStart to swappedEnd
        }
        return startMs to endMs
    }

    fun matchesDateRange(itemTimeMs: Long, startMs: Long?, endMs: Long?): Boolean {
        if (startMs == null && endMs == null) return true
        if (itemTimeMs <= 0L) return false
        if (startMs != null && itemTimeMs < startMs) return false
        if (endMs != null && itemTimeMs > endMs) return false
        return true
    }

    fun monthOverlapsDateRange(
        monthStr: String,
        startMs: Long?,
        endMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (startMs == null && endMs == null) return true
        val ym = runCatching { YearMonth.parse(monthStr.trim(), YEAR_MONTH_FMT) }.getOrNull()
            ?: return true
        val monthStartMs = ym.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val monthEndMs = ym.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
        if (startMs != null && monthEndMs < startMs) return false
        if (endMs != null && monthStartMs > endMs) return false
        return true
    }

    fun formatRangeSummary(startDate: String, endDate: String): String {
        val start = startDate.trim()
        val end = endDate.trim()
        return when {
            start.isNotEmpty() && end.isNotEmpty() -> {
                if (start <= end) "$start 至 $end" else "$end 至 $start"
            }
            start.isNotEmpty() -> "$start 起"
            end.isNotEmpty() -> "至 $end"
            else -> "不限日期"
        }
    }
}
