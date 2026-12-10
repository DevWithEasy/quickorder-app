package com.example.adapter

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.databinding.ItemOrderBinding
import com.example.model.Order
import java.util.Locale

/**
 * Compact, high-density Multi-Website OrderAdapter matching the FlowCart reference layout:
 * - Row 1: #OrderID pill, Globe + Store Name, Date/Time, and color-coded Status Pill with inline icon
 * - Row 2: Circular mint avatar + Customer Name & Phone (left), COD/Total amount (right)
 * - Row 3: Pin icon + single-line Delivery Address + right chevron
 * - Row 4: Box icon + total quantity & product names/quantities + compact Steadfast ID pill when booked
 */
class OrderAdapter(
    private val onOrderClicked: (Order) -> Unit
) : ListAdapter<Order, OrderAdapter.OrderViewHolder>(OrderDiffCallback) {

    private var statusLabels: Map<String, String> = emptyMap()

    fun updateStatusLabels(labels: Map<String, String>) {
        statusLabels = labels
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): OrderViewHolder {
        val binding = ItemOrderBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return OrderViewHolder(binding)
    }

    override fun onBindViewHolder(holder: OrderViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class OrderViewHolder(
        private val binding: ItemOrderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(order: Order) {
            val context = binding.root.context

            binding.tvOrderId.text = "#${order.id}"

            // Store / Website tag
            val siteLabel = order.safeSiteName.ifEmpty {
                order.safeSiteUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
            }
            if (siteLabel.isNotEmpty()) {
                binding.layoutSiteTag.visibility = View.VISIBLE
                binding.tvOrderSiteName.text = siteLabel
            } else {
                binding.layoutSiteTag.visibility = View.GONE
            }

            binding.tvOrderDate.text = order.safeDate.ifEmpty { "—" }
            binding.tvCustomerName.text = order.safeCustomerName.ifEmpty { "Guest Customer" }
            binding.tvCustomerPhone.text = order.safePhone.ifEmpty { "No phone number" }
            binding.tvCustomerAddress.text = order.safeAddress.ifEmpty { "No delivery address provided" }
            binding.tvOrderTotal.text = "৳ ${order.safeTotal}"

            val items = order.safeItems
            binding.tvItemsSummary.text = if (items.isEmpty()) {
                "No items listed"
            } else {
                val totalQty = items.sumOf { it.qty }
                val preview = items.joinToString(", ") { "${it.safeName} ×${it.qty}" }
                "$totalQty item(s): $preview"
            }

            val rawStatusKey = order.safeStatus.lowercase(Locale.ROOT)
            val displayStatus = when (rawStatusKey) {
                "completed" -> "DONE"
                else -> statusLabels[order.safeStatus]
                    ?: statusLabels[rawStatusKey]
                    ?: rawStatusKey.replace('-', ' ').replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                    }.ifEmpty { "Unknown" }
            }

            binding.tvStatusBadge.text = displayStatus

            val (textColorRes, bgColorRes, iconRes) = when (rawStatusKey) {
                "processing" -> Triple(
                    R.color.status_processing,
                    R.color.status_processing_bg,
                    R.drawable.ic_tab_processing
                )
                "on-hold" -> Triple(
                    R.color.status_on_hold,
                    R.color.status_on_hold_bg,
                    R.drawable.ic_tab_on_hold
                )
                "pending", "pending-payment" -> Triple(
                    R.color.status_on_hold,
                    R.color.status_on_hold_bg,
                    R.drawable.ic_tab_pending
                )
                "completed" -> Triple(
                    R.color.status_completed,
                    R.color.status_completed_bg,
                    R.drawable.ic_tab_completed
                )
                "cancelled", "failed", "refunded" -> Triple(
                    R.color.status_cancelled,
                    R.color.status_cancelled_bg,
                    R.drawable.ic_tab_cancelled
                )
                else -> Triple(
                    R.color.brand_primary_dark,
                    R.color.brand_primary_light,
                    R.drawable.ic_tab_orders
                )
            }

            val tintColor = ContextCompat.getColor(context, textColorRes)
            binding.tvStatusBadge.setTextColor(tintColor)
            binding.ivStatusIcon.setImageResource(iconRes)
            ImageViewCompat.setImageTintList(binding.ivStatusIcon, ColorStateList.valueOf(tintColor))
            ViewCompat.setBackgroundTintList(
                binding.layoutStatusBadge,
                ColorStateList.valueOf(ContextCompat.getColor(context, bgColorRes))
            )

            // Courier ID badge (Pathao or Steadfast) if already booked
            val consignmentId = order.safeConsignmentId
            if (consignmentId.isNotEmpty()) {
                val isPathao = order.isPathaoBooked
                val badgeBg = ContextCompat.getColor(
                    context,
                    if (isPathao) R.color.pathao_red_bg else R.color.steadfast_green_bg
                )
                val badgeTextColor = ContextCompat.getColor(
                    context,
                    if (isPathao) R.color.pathao_red else R.color.steadfast_green
                )
                binding.layoutSteadfastBadge.visibility = View.VISIBLE
                binding.tvSteadfastBadge.text = if (isPathao) {
                    "Pathao #$consignmentId"
                } else {
                    "Steadfast #$consignmentId"
                }
                binding.tvSteadfastBadge.setTextColor(badgeTextColor)
                ImageViewCompat.setImageTintList(
                    binding.ivCourierBadgeIcon,
                    ColorStateList.valueOf(badgeTextColor)
                )
                ViewCompat.setBackgroundTintList(
                    binding.layoutSteadfastBadge,
                    ColorStateList.valueOf(badgeBg)
                )
            } else {
                binding.layoutSteadfastBadge.visibility = View.GONE
            }

            binding.cardOrderItem.setOnClickListener {
                onOrderClicked(order)
            }
        }
    }

    private object OrderDiffCallback : DiffUtil.ItemCallback<Order>() {
        override fun areItemsTheSame(oldItem: Order, newItem: Order): Boolean {
            return oldItem.id == newItem.id && oldItem.safeSiteUrl == newItem.safeSiteUrl
        }

        override fun areContentsTheSame(oldItem: Order, newItem: Order): Boolean {
            return oldItem == newItem
        }
    }
}
