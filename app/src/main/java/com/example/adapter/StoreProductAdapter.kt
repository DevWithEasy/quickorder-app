package com.example.adapter

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.analytics.OrderAnalyticsCalculator
import com.example.databinding.ItemStoreProductBinding
import com.example.model.StoreProduct
import com.example.network.ProductImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren

class StoreProductAdapter(
    private val actionLabel: String,
    private val onProductClicked: (StoreProduct) -> Unit
) : ListAdapter<StoreProduct, StoreProductAdapter.ProductViewHolder>(ProductDiffCallback) {

    private val adapterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        adapterScope.coroutineContext.cancelChildren()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProductViewHolder {
        val binding = ItemStoreProductBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ProductViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ProductViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ProductViewHolder(
        private val binding: ItemStoreProductBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(product: StoreProduct) {
            val ctx = binding.root.context
            binding.tvProductName.text = product.safeName.ifEmpty { "Product #${product.id}" }

            ProductImageLoader.loadInto(
                imageView = binding.ivProductThumb,
                imageUrl = product.image,
                scope = adapterScope,
                placeholderRes = R.drawable.ic_package_box
            )

            val skuText = if (product.safeSku.isNotEmpty()) {
                "SKU: ${product.safeSku}"
            } else {
                "ID: #${product.id}"
            }
            binding.tvProductSku.text = skuText

            val inStock = !product.safeStockStatus.equals("outofstock", ignoreCase = true)
            binding.tvProductStock.text = if (inStock) "In Stock" else "Out of Stock"
            binding.tvProductStock.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (inStock) R.color.status_completed else R.color.status_cancelled
                )
            )

            val catSummary = product.categorySummary
            if (catSummary.isNotEmpty()) {
                binding.tvProductCategories.visibility = View.VISIBLE
                binding.tvProductCategories.text = catSummary
            } else {
                binding.tvProductCategories.visibility = View.GONE
            }

            val activePrice = product.effectiveUnitPrice
            binding.tvProductPrice.text = OrderAnalyticsCalculator.formatTaka(activePrice)

            val regularNum = product.safeRegularPrice.replace(",", "").toDoubleOrNull() ?: 0.0
            val saleNum = product.safeSalePrice.replace(",", "").toDoubleOrNull() ?: 0.0
            if (saleNum > 0.0 && regularNum > saleNum) {
                binding.tvProductRegularPrice.visibility = View.VISIBLE
                binding.tvProductRegularPrice.text = OrderAnalyticsCalculator.formatTaka(regularNum)
                binding.tvProductRegularPrice.paintFlags =
                    binding.tvProductRegularPrice.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                binding.tvProductRegularPrice.visibility = View.GONE
                binding.tvProductRegularPrice.paintFlags =
                    binding.tvProductRegularPrice.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }

            binding.tvProductActionChip.text = actionLabel
            binding.cardStoreProduct.setOnClickListener {
                onProductClicked(product)
            }
        }
    }

    private object ProductDiffCallback : DiffUtil.ItemCallback<StoreProduct>() {
        override fun areItemsTheSame(oldItem: StoreProduct, newItem: StoreProduct): Boolean {
            return oldItem.id == newItem.id && oldItem.variationId == newItem.variationId
        }

        override fun areContentsTheSame(oldItem: StoreProduct, newItem: StoreProduct): Boolean {
            return oldItem == newItem
        }
    }
}
