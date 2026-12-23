package org.ole.planet.myplanet.ui.settings

import android.app.Dialog
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.DialogCurrencyFormatBinding
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.AmountUtils
import org.ole.planet.myplanet.utils.CurrencyFormat
import org.ole.planet.myplanet.utils.Utilities

@AndroidEntryPoint
class CurrencyFormatDialogFragment : DialogFragment() {
    @Inject
    lateinit var sharedPrefManager: SharedPrefManager
    private val currencies by lazy { CurrencyFormat.availableCurrencies() }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogCurrencyFormatBinding.inflate(layoutInflater)
        val saved = sharedPrefManager.getCurrencyFormat()

        binding.etCurrency.setAdapter(ArrayAdapter(requireActivity(), R.layout.spinner_text, currencies.values.toList()))
        binding.etCurrency.setText(saved?.let { currencies[it.code] }.orEmpty(), false)
        binding.etSymbol.setText(saved?.symbol.orEmpty())
        setUpSeparators(binding.spnThousands, THOUSANDS_SEPARATORS, saved?.thousandsSeparator ?: ",") { updatePreview(binding) }
        setUpSeparators(binding.spnDecimal, DECIMAL_SEPARATORS, saved?.decimalSeparator ?: ".") { updatePreview(binding) }
        binding.etCurrency.setOnClickListener { binding.etCurrency.showDropDown() }
        binding.etCurrency.setOnItemClickListener { _, _, _, _ ->
            selectedCode(binding)?.let { binding.etSymbol.setText(CurrencyFormat.symbolFor(it)) }
        }
        binding.etSymbol.doAfterTextChanged { updatePreview(binding) }
        updatePreview(binding)

        val dialog = AlertDialog.Builder(requireActivity(), R.style.AlertDialogTheme)
            .setTitle(R.string.currency_format)
            .setView(binding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.currency_clear) { _, _ -> saveFormat(null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = selectedCode(binding)
                val format = readFormat(binding, code.orEmpty())
                if (code == null) {
                    Utilities.toast(activity, getString(R.string.currency_required))
                } else if (!format.hasDistinctSeparators) {
                    Utilities.toast(activity, getString(R.string.separators_must_differ))
                } else {
                    saveFormat(format)
                    dismiss()
                }
            }
        }
        return dialog
    }

    private fun selectedCode(binding: DialogCurrencyFormatBinding): String? {
        val text = binding.etCurrency.text.toString().trim()
        return currencies.entries.firstOrNull { it.value.equals(text, ignoreCase = true) || it.key.equals(text, ignoreCase = true) }?.key
    }

    private fun readFormat(binding: DialogCurrencyFormatBinding, code: String): CurrencyFormat {
        return CurrencyFormat(
            code = code,
            symbol = binding.etSymbol.text.toString().trim().ifEmpty { code },
            thousandsSeparator = THOUSANDS_SEPARATORS[binding.spnThousands.selectedItemPosition.coerceAtLeast(0)].first,
            decimalSeparator = DECIMAL_SEPARATORS[binding.spnDecimal.selectedItemPosition.coerceAtLeast(0)].first
        )
    }

    private fun updatePreview(binding: DialogCurrencyFormatBinding) {
        val format = readFormat(binding, selectedCode(binding).orEmpty())
        binding.tvPreview.text = if (format.hasDistinctSeparators) {
            getString(R.string.currency_preview, AmountUtils.format(1250.75, format))
        } else {
            getString(R.string.separators_must_differ)
        }
    }

    private fun setUpSeparators(spinner: Spinner, options: List<Pair<String, Int>>, selected: String, onChanged: () -> Unit) {
        spinner.adapter = ArrayAdapter(requireActivity(), R.layout.spinner_text, options.map { getString(it.second) })
        spinner.setSelection(options.indexOfFirst { it.first == selected }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onChanged()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun saveFormat(format: CurrencyFormat?) {
        sharedPrefManager.setCurrencyFormat(format)
        setFragmentResult(RESULT_KEY, bundleOf())
    }

    companion object {
        const val TAG = "currency_format"
        const val RESULT_KEY = "currency_format_result"
        private val THOUSANDS_SEPARATORS = listOf(
            "," to R.string.separator_comma,
            "." to R.string.separator_period,
            "\u00A0" to R.string.separator_space,
            "'" to R.string.separator_apostrophe,
            "" to R.string.none
        )
        private val DECIMAL_SEPARATORS = listOf("." to R.string.separator_period, "," to R.string.separator_comma)
    }
}
