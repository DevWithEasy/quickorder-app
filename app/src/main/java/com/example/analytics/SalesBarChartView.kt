package com.example.analytics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View

/**
 * Lightweight, crisp 7-day bar chart supporting both Sales Revenue (৳) and Order Count (#) modes
 * with tap-to-inspect bar selection.
 */
class SalesBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var items: List<DailyStat> = emptyList()
    private var showRevenue: Boolean = true
    private var selectedIndex: Int = -1
    private var onBarSelected: ((DailyStat) -> Unit)? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2EAE7")
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }

    private val baselinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        strokeWidth = dp(1.2f)
        style = Paint.Style.STROKE
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val valueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textSize = sp(10.5f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val dayLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475569")
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }

    private val barPath = Path()
    private val barRect = RectF()
    private val cornerRadius = dp(7f)

    fun setData(
        dailyStats: List<DailyStat>,
        showRevenueMode: Boolean,
        selectedBarIndex: Int = dailyStats.lastIndex,
        listener: ((DailyStat) -> Unit)? = null
    ) {
        this.items = dailyStats
        this.showRevenue = showRevenueMode
        this.selectedIndex = if (dailyStats.isEmpty()) -1 else selectedBarIndex.coerceIn(0, dailyStats.lastIndex)
        this.onBarSelected = listener
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty()) return

        val topPad = dp(24f)
        val bottomPad = dp(26f)
        val sidePad = dp(6f)

        val chartLeft = sidePad
        val chartRight = width - sidePad
        val chartTop = topPad
        val chartBottom = height - bottomPad
        val chartHeight = (chartBottom - chartTop).coerceAtLeast(dp(40f))

        // Subtle mid & top dashed guide lines + solid baseline
        canvas.drawLine(chartLeft, chartTop, chartRight, chartTop, gridPaint)
        canvas.drawLine(chartLeft, chartTop + chartHeight * 0.5f, chartRight, chartTop + chartHeight * 0.5f, gridPaint)
        canvas.drawLine(chartLeft, chartBottom, chartRight, chartBottom, baselinePaint)

        val maxVal = items.maxOfOrNull {
            if (showRevenue) it.validSales else it.validOrders.toDouble()
        }?.coerceAtLeast(1.0) ?: 1.0

        val slotWidth = (chartRight - chartLeft) / items.size.toFloat()
        val barWidth = (slotWidth * 0.52f).coerceAtMost(dp(30f))

        items.forEachIndexed { index, stat ->
            val value = if (showRevenue) stat.validSales else stat.validOrders.toDouble()
            val ratio = (value / maxVal).toFloat().coerceIn(0f, 1f)
            val minVisibleHeight = if (value > 0) dp(6f) else dp(3f)
            val barHeight = (chartHeight * ratio).coerceAtLeast(minVisibleHeight)

            val centerX = chartLeft + slotWidth * index + slotWidth / 2f
            val left = centerX - barWidth / 2f
            val right = centerX + barWidth / 2f
            val top = chartBottom - barHeight

            val isSelected = index == selectedIndex
            barPaint.color = when {
                value <= 0.0 -> Color.parseColor("#E2EAE7")
                isSelected -> Color.parseColor("#0F766E")
                else -> Color.parseColor("#6EE7B7")
            }

            barRect.set(left, top, right, chartBottom)
            barPath.reset()
            val radii = floatArrayOf(
                cornerRadius, cornerRadius,
                cornerRadius, cornerRadius,
                0f, 0f,
                0f, 0f
            )
            barPath.addRoundRect(barRect, radii, Path.Direction.CW)
            canvas.drawPath(barPath, barPaint)

            // Value text above bar
            val valueStr = if (value <= 0.0) {
                "0"
            } else if (showRevenue) {
                OrderAnalyticsCalculator.formatCompactNumber(value)
            } else {
                stat.validOrders.toString()
            }
            valueLabelPaint.color = if (isSelected) {
                Color.parseColor("#065F46")
            } else {
                Color.parseColor("#475569")
            }
            canvas.drawText(valueStr, centerX, top - dp(6f), valueLabelPaint)

            // Day text below baseline
            dayLabelPaint.color = if (isSelected) {
                Color.parseColor("#0F766E")
            } else {
                Color.parseColor("#64748B")
            }
            dayLabelPaint.typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            canvas.drawText(stat.dayShortLabel, centerX, height - dp(6f), dayLabelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (items.isEmpty()) return super.onTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP) {
            val sidePad = dp(6f)
            val chartLeft = sidePad
            val chartRight = width - sidePad
            val slotWidth = ((chartRight - chartLeft) / items.size.toFloat()).coerceAtLeast(1f)
            val index = ((event.x - chartLeft) / slotWidth).toInt().coerceIn(0, items.lastIndex)
            selectedIndex = index
            invalidate()
            onBarSelected?.invoke(items[index])
            performClick()
            return true
        }
        return event.action == MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun dp(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        )
    }

    private fun sp(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            resources.displayMetrics
        )
    }
}
