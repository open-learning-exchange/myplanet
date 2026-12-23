package org.ole.planet.myplanet.ui.enterprises

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.RowFinanceBinding
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.utils.AmountUtils
import org.ole.planet.myplanet.utils.CurrencyFormat
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.ImageViewerUtils
import org.ole.planet.myplanet.utils.TimeUtils.formatDate
import org.ole.planet.myplanet.utils.Utilities

class EnterprisesFinancesAdapter(
    private val context: Context,
    private val currencyFormat: CurrencyFormat? = null,
    private val onEdit: (Transaction) -> Unit = {},
) : ListAdapter<Transaction, EnterprisesFinancesAdapter.FinanceViewHolder>(
    DiffUtils.itemCallback(
        areItemsTheSame = { oldItem, newItem -> oldItem.id == newItem.id },
        areContentsTheSame = { oldItem, newItem -> oldItem == newItem }
    )
) {
    private var canEdit = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FinanceViewHolder {
        val binding = RowFinanceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return FinanceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FinanceViewHolder, position: Int) {
        val item = getItem(position)
        val binding = holder.binding
        binding.date.text = item.date?.let { formatDate(it) } ?: ""
        binding.note.text = item.description
        if (item.type.equals("debit", ignoreCase = true)) {
            binding.debit.text = AmountUtils.format(item.amount, currencyFormat)
            binding.credit.text = context.getString(R.string.message_placeholder, " -")
        } else {
            binding.credit.text = AmountUtils.format(item.amount, currencyFormat)
            binding.debit.text = context.getString(R.string.message_placeholder, " -")
        }
        binding.balance.text = AmountUtils.format(item.balance, currencyFormat)
        binding.editTransaction.visibility = if (canEdit) View.VISIBLE else View.GONE
        binding.editTransaction.setOnClickListener { onEdit(item) }
        bindReceipts(binding, item)
        updateBackgroundColor(holder, position)
    }

    fun setCanEdit(canEdit: Boolean) {
        if (this.canEdit == canEdit) return
        this.canEdit = canEdit
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onViewRecycled(holder: FinanceViewHolder) {
        super.onViewRecycled(holder)
        holder.binding.receiptCount.setOnClickListener(null)
        holder.binding.editTransaction.setOnClickListener(null)
    }

    private fun bindReceipts(binding: RowFinanceBinding, item: Transaction) {
        val count = item.imageNames.size
        binding.receiptCount.visibility = if (count > 0) View.VISIBLE else View.GONE
        binding.receiptCount.text = context.resources.getQuantityString(R.plurals.receipt_count, count, count)
        binding.receiptCount.setOnClickListener { showReceipts(item) }
    }

    private fun showReceipts(item: Transaction) {
        val files = item.imageNames.mapNotNull { MyTeam.getAttachmentFile(context, item.id, it) }.filter { it.exists() }
        if (files.isEmpty()) {
            Utilities.toast(context, context.getString(R.string.receipt_not_downloaded))
        } else {
            ImageViewerUtils.showImages(context, files.map { it.absolutePath })
        }
    }

    private fun updateBackgroundColor(holder: FinanceViewHolder, position: Int) {
        if (position % 2 < 1) {
            holder.binding.llayout.background = holder.alternateColor
        } else {
            holder.binding.llayout.background = null
        }
    }

    class FinanceViewHolder(val binding: RowFinanceBinding) : RecyclerView.ViewHolder(
        binding.root
    ) {
        val alternateColor: Drawable by lazy {
            val border = GradientDrawable()
            border.setColor(-0x1) //white background
            border.setStroke(1, ContextCompat.getColor(binding.root.context, R.color.black_overlay))
            border.gradientType = GradientDrawable.LINEAR_GRADIENT
            val layerDrawable = LayerDrawable(arrayOf<Drawable>(border))
            layerDrawable.setLayerInset(0, -10, 0, -10, 0)
            layerDrawable.mutate()
        }
    }
}
