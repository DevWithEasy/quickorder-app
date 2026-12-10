package com.example.analytics

import com.example.model.Order
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

enum class AnalyticsPeriod {
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    ALL_TIME
}

data class PeriodMetrics(
    val totalOrders: Int,
    val validOrders: Int,
    val cancelledOrders: Int,
    val validSales: Double,
    val avgOrderValue: Double,
    val steadfastBookedCount: Int,
    val pathaoBookedCount: Int = 0,
    val processingCount: Int,
    val completedCount: Int,
    val onHoldCount: Int,
    val pendingCount: Int,
    val processingSales: Double,
    val completedSales: Double,
    val onHoldSales: Double,
    val pendingSales: Double,
    val cancelledSales: Double
)

data class DailyStat(
    val dayShortLabel: String,
    val fullDateLabel: String,
    val validOrders: Int,
    val totalOrders: Int,
    val validSales: Double
)

data class TopProductStat(
    val name: String,
    val totalQty: Int,
    val totalSales: Double
)

data class FullAnalyticsSnapshot(
    val today: PeriodMetrics,
    val last7Days: PeriodMetrics,
    val last30Days: PeriodMetrics,
    val allTime: PeriodMetrics,
    val daily7Stats: List<DailyStat>,
    val parsedOrderCount: Int,
    val totalSyncedCount: Int
)

object OrderAnalyticsCalculator {

    private val excludedRevenueStatuses = setOf(
        "cancelled", "canceled", "failed", "refunded", "trash"
    )

    private val datePatterns = listOf(
        "MMM dd, yyyy hh:mm a",
        "MMM d, yyyy hh:mm a",
        "MMM dd, yyyy h:mm a",
        "MMM d, yyyy h:mm a",
        "MMM dd, yyyy HH:mm",
        "MMM d, yyyy HH:mm",
        "MMM dd, yyyy",
        "MMM d, yyyy",
        "dd MMM yyyy hh:mm a",
        "d MMM yyyy hh:mm a",
        "dd MMM yyyy HH:mm",
        "dd MMM yyyy",
        "d MMM yyyy",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd",
        "dd/MM/yyyy HH:mm:ss",
        "dd/MM/yyyy HH:mm",
        "dd/MM/yyyy",
        "dd-MM-yyyy HH:mm",
        "dd-MM-yyyy"
    )

    fun calculate(orders: List<Order>, now: Calendar = Calendar.getInstance()): FullAnalyticsSnapshot {
        val startOfToday = startOfDayMillis(now, 0)
        val startOf7Days = startOfDayMillis(now, -6)
        val startOf30Days = startOfDayMillis(now, -29)

        val todayOrders = mutableListOf<Order>()
        val weekOrders = mutableListOf<Order>()
        val monthOrders = mutableListOf<Order>()

        // Prepare 7 daily buckets: day -6 .. day 0 (Today)
        val dayBuckets = ArrayList<MutableList<Order>>(7)
        val dayStarts = LongArray(7)
        val dayEnds = LongArray(7)
        val dayShortLabels = ArrayList<String>(7)
        val dayFullLabels = ArrayList<String>(7)

        val shortFmt = SimpleDateFormat("EEE", Locale.ENGLISH)
        val fullFmt = SimpleDateFormat("MMM dd", Locale.ENGLISH)

        for (offset in -6..0) {
            val cal = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val start = cal.timeInMillis
            val end = start + 86_400_000L
            dayStarts[offset + 6] = start
            dayEnds[offset + 6] = end
            dayBuckets.add(mutableListOf())
            dayShortLabels.add(if (offset == 0) "Today" else shortFmt.format(cal.time))
            dayFullLabels.add(
                if (offset == 0) "${fullFmt.format(cal.time)} (Today)" else fullFmt.format(cal.time)
            )
        }

        var parsedCount = 0
        for (order in orders) {
            val orderMillis = parseOrderDateMillis(order.safeDate)
            if (orderMillis != null) {
                parsedCount++
                if (orderMillis >= startOfToday) {
                    todayOrders.add(order)
                }
                if (orderMillis >= startOf7Days) {
                    weekOrders.add(order)
                }
                if (orderMillis >= startOf30Days) {
                    monthOrders.add(order)
                }
                for (i in 0 until 7) {
                    if (orderMillis >= dayStarts[i] && orderMillis < dayEnds[i]) {
                        dayBuckets[i].add(order)
                        break
                    }
                }
            }
        }

        val dailyStats = (0 until 7).map { i ->
            val bucket = dayBuckets[i]
            val validList = bucket.filter { !isExcludedFromRevenue(it) }
            DailyStat(
                dayShortLabel = dayShortLabels[i],
                fullDateLabel = dayFullLabels[i],
                validOrders = validList.size,
                totalOrders = bucket.size,
                validSales = validList.sumOf { parseOrderAmount(it.safeTotal) }
            )
        }

        return FullAnalyticsSnapshot(
            today = computePeriodMetrics(todayOrders),
            last7Days = computePeriodMetrics(weekOrders),
            last30Days = computePeriodMetrics(monthOrders),
            allTime = computePeriodMetrics(orders),
            daily7Stats = dailyStats,
            parsedOrderCount = parsedCount,
            totalSyncedCount = orders.size
        )
    }

    fun filterOrdersByPeriod(
        orders: List<Order>,
        period: AnalyticsPeriod,
        now: Calendar = Calendar.getInstance()
    ): List<Order> {
        if (period == AnalyticsPeriod.ALL_TIME) return orders
        val threshold = when (period) {
            AnalyticsPeriod.TODAY -> startOfDayMillis(now, 0)
            AnalyticsPeriod.LAST_7_DAYS -> startOfDayMillis(now, -6)
            AnalyticsPeriod.LAST_30_DAYS -> startOfDayMillis(now, -29)
            AnalyticsPeriod.ALL_TIME -> 0L
        }
        return orders.filter { order ->
            val millis = parseOrderDateMillis(order.safeDate)
            millis != null && millis >= threshold
        }
    }

    fun computeTopProducts(orders: List<Order>, limit: Int = 5): List<TopProductStat> {
        data class MutableAcc(var displayName: String, var qty: Int, var sales: Double)

        val map = LinkedHashMap<String, MutableAcc>()
        for (order in orders) {
            if (isExcludedFromRevenue(order)) continue
            for (item in order.safeItems) {
                val rawName = item.safeName
                if (rawName.isEmpty()) continue
                val key = rawName.lowercase(Locale.ROOT)
                val qty = item.qty.coerceAtLeast(1)
                val lineTotal = parseOrderAmount(item.safeTotal)

                val acc = map[key]
                if (acc == null) {
                    map[key] = MutableAcc(rawName, qty, lineTotal)
                } else {
                    acc.qty += qty
                    acc.sales += lineTotal
                }
            }
        }

        return map.values
            .sortedWith(compareByDescending<MutableAcc> { it.qty }.thenByDescending { it.sales })
            .take(limit)
            .map { TopProductStat(it.displayName, it.qty, it.sales) }
    }

    fun computePeriodMetrics(orders: List<Order>): PeriodMetrics {
        var validOrders = 0
        var cancelledOrders = 0
        var validSales = 0.0
        var steadfastBookedCount = 0
        var pathaoBookedCount = 0

        var processingCount = 0
        var completedCount = 0
        var onHoldCount = 0
        var pendingCount = 0

        var processingSales = 0.0
        var completedSales = 0.0
        var onHoldSales = 0.0
        var pendingSales = 0.0
        var cancelledSales = 0.0

        for (order in orders) {
            val status = order.safeStatus.lowercase(Locale.ROOT)
            val amount = parseOrderAmount(order.safeTotal)

            if (order.isPathaoBooked) {
                pathaoBookedCount++
            } else if (order.isSteadfastBooked) {
                steadfastBookedCount++
            }

            if (status in excludedRevenueStatuses) {
                cancelledOrders++
                cancelledSales += amount
            } else {
                validOrders++
                validSales += amount
                when (status) {
                    "processing" -> {
                        processingCount++
                        processingSales += amount
                    }
                    "completed" -> {
                        completedCount++
                        completedSales += amount
                    }
                    "on-hold" -> {
                        onHoldCount++
                        onHoldSales += amount
                    }
                    "pending", "pending-payment" -> {
                        pendingCount++
                        pendingSales += amount
                    }
                }
            }
        }

        val avgOrderValue = if (validOrders > 0) validSales / validOrders else 0.0

        return PeriodMetrics(
            totalOrders = orders.size,
            validOrders = validOrders,
            cancelledOrders = cancelledOrders,
            validSales = validSales,
            avgOrderValue = avgOrderValue,
            steadfastBookedCount = steadfastBookedCount,
            pathaoBookedCount = pathaoBookedCount,
            processingCount = processingCount,
            completedCount = completedCount,
            onHoldCount = onHoldCount,
            pendingCount = pendingCount,
            processingSales = processingSales,
            completedSales = completedSales,
            onHoldSales = onHoldSales,
            pendingSales = pendingSales,
            cancelledSales = cancelledSales
        )
    }

    fun isExcludedFromRevenue(order: Order): Boolean {
        return order.safeStatus.lowercase(Locale.ROOT) in excludedRevenueStatuses
    }

    fun parseOrderAmount(rawTotal: String): Double {
        val cleaned = rawTotal
            .replace("৳", "")
            .replace("TK", "", ignoreCase = true)
            .replace("BDT", "", ignoreCase = true)
            .replace(",", "")
            .trim()
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    fun parseOrderDateMillis(rawDate: String): Long? {
        val trimmed = rawDate.trim()
        if (trimmed.isEmpty()) return null

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("just now") || lower.startsWith("today")) {
            return System.currentTimeMillis()
        }

        // Normalize bullet/pipe/extra comma spacing like "Dec 06, 2026 • 11:24 AM"
        val normalized = trimmed
            .replace("•", " ")
            .replace("|", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        for (pattern in datePatterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.ENGLISH).apply {
                    isLenient = false
                }
                val parsed: Date? = sdf.parse(normalized)
                if (parsed != null) {
                    return parsed.time
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun startOfDayMillis(baseNow: Calendar, offsetDays: Int): Long {
        return (baseNow.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, offsetDays)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun formatTaka(amount: Double): String {
        val symbols = DecimalFormatSymbols(Locale.ENGLISH)
        val rounded = (amount * 100.0).roundToLong() / 100.0
        val fmt = if (rounded % 1.0 == 0.0) {
            DecimalFormat("#,##0", symbols)
        } else {
            DecimalFormat("#,##0.##", symbols)
        }
        return "৳ ${fmt.format(rounded)}"
    }

    fun formatCompactNumber(amount: Double): String {
        return when {
            amount >= 100_000 -> String.format(Locale.ENGLISH, "%.0fk", amount / 1_000.0)
            amount >= 1_000 -> {
                val k = amount / 1_000.0
                if (k % 1.0 < 0.05) {
                    String.format(Locale.ENGLISH, "%.0fk", k)
                } else {
                    String.format(Locale.ENGLISH, "%.1fk", k)
                }
            }
            else -> amount.roundToLong().toString()
        }
    }
}
