package org.ole.planet.myplanet.utils

import android.app.Activity
import android.app.AlertDialog as AndroidAlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StyleRes
import androidx.appcompat.app.AlertDialog
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.MainApplication
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.DialogProgressBinding
import org.ole.planet.myplanet.model.MyPlanet
import org.ole.planet.myplanet.services.DownloadService
import org.ole.planet.myplanet.ui.sync.SyncActivity
import org.ole.planet.myplanet.ui.user.LearnerRegistrationActivity

object DialogUtils {
    fun Dialog.fitAboveKeyboard() {
        val window = window ?: return
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                fitInsetsTypes = fitInsetsTypes or WindowInsets.Type.ime()
            }
        }
    }

    fun getProgressDialog(context: Context): CustomProgressDialog {
        val prgDialog = CustomProgressDialog(context)
        prgDialog.setTitle(context.getString(R.string.downloading_file))
        prgDialog.setMax(100)
        prgDialog.setNegativeButton(context.getString(R.string.stop_download), isVisible = true) {
            DownloadUtils.stopDownloads(context)
            prgDialog.dismiss()
            Utilities.toast(context, context.getString(R.string.download_stopped), Toast.LENGTH_SHORT)
        }
        return prgDialog
    }

    fun guestDialog(context: Context) {
        val builder = AndroidAlertDialog.Builder(context, R.style.CustomAlertDialog)
        builder.setTitle(context.getString(R.string.become_a_member))
        builder.setMessage(context.getString(R.string.to_access_this_feature_become_a_member))
        builder.setCancelable(false)
        builder.setPositiveButton(context.getString(R.string.become_a_member), null)
        builder.setNegativeButton(context.getString(R.string.cancel), null)

        val dialog = builder.create()
        dialog.show()

        val becomeMember = dialog.getButton(AndroidAlertDialog.BUTTON_POSITIVE)
        val cancel = dialog.getButton(AndroidAlertDialog.BUTTON_NEGATIVE)
        becomeMember.contentDescription = context.getString(R.string.confirm_membership)
        cancel.contentDescription = context.getString(R.string.cancel)

        becomeMember.setOnClickListener {
            val guest = true
            val intent = Intent(context, LearnerRegistrationActivity::class.java)
            intent.putExtra("guest", guest)
            context.startActivity(intent)
        }
        cancel.setOnClickListener {
            dialog.dismiss()
        }
    }

    fun Context.confirmDialog(
        message: CharSequence,
        title: CharSequence? = null,
        @StyleRes styleRes: Int = R.style.AlertDialogTheme,
        cancelable: Boolean = true,
        positiveText: CharSequence = getString(R.string.yes),
        positiveContentDescription: CharSequence = positiveText,
        onPositive: (() -> Unit)? = null,
        negativeText: CharSequence = getString(R.string.no),
        negativeContentDescription: CharSequence = negativeText,
        onNegative: (() -> Unit)? = null
    ): AlertDialog {
        val builder = AlertDialog.Builder(this, styleRes)
        title?.let { builder.setTitle(it) }
        builder.setMessage(message)
        builder.setCancelable(cancelable)
        builder.setPositiveButton(positiveText, null)
        builder.setNegativeButton(negativeText, null)

        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            contentDescription = positiveContentDescription
            setOnClickListener {
                dialog.dismiss()
                onPositive?.invoke()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
            contentDescription = negativeContentDescription
            setOnClickListener {
                dialog.dismiss()
                onNegative?.invoke()
            }
        }
        return dialog
    }

    fun showError(prgDialog: CustomProgressDialog?, message: String?) {
        prgDialog?.setTitle(message)
        prgDialog?.disableNegativeButton()
    }

    fun showWifiSettingDialog(context: Context) {
        if (!NetworkUtils.isWifiBluetoothEnabled()) return
        showDialog(context)
    }

    private fun showDialog(context: Context) {
        if (MainApplication.syncFailedCount > 3) {
            val pd = AlertDialog.Builder(context, R.style.AlertDialogTheme)
            val isBluetoothEnabled = NetworkUtils.isBluetoothEnabled()
            val isWifiEnabled = NetworkUtils.isWifiEnabled()

            val message = buildString {
                if (isBluetoothEnabled) append("Bluetooth")
                if (isWifiEnabled) {
                    if (isBluetoothEnabled) append(" and ")
                    append("Wi-Fi")
                }
            }

            val suffix = context.getString(R.string.is_on_please_turn_of_to_save_battery)
            val finalMessage = if (message.isNotEmpty()) {
                "$message$suffix"
            } else {
                suffix
            }
            pd.setMessage(finalMessage)
            pd.setPositiveButton(context.getString(R.string.go_to_settings)) { _, _ ->
                MainApplication.syncFailedCount = 0
                val intent = Intent(Settings.ACTION_WIFI_SETTINGS)
                context.startActivity(intent)
            }.setNegativeButton(context.getString(R.string.cancel), null)
            pd.setCancelable(false)
            val d = pd.create()
            d.show()
        }
    }

    fun showSnack(v: View?, s: String?) {
        if (v != null) {
            s?.let { Snackbar.make(v, it, Snackbar.LENGTH_LONG).show() }
        }
    }

    fun showAlert(context: Context?, title: String?, message: String?) {
        if (context is Activity && !context.isFinishing) {
            AlertDialog.Builder(context, R.style.AlertDialogTheme)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.finish) { _, _ ->
                    if (context is SyncActivity && message == context.getString(R.string.invalid_configuration)) {
                        context.settingDialog()
                    }
                }
                .show()
        }
    }

    fun getDialog(
        context: Context,
        message: String,
        pos: String,
        listener: DialogInterface.OnClickListener?
    ): AlertDialog {
        return AlertDialog.Builder(ContextThemeWrapper(context, R.style.CustomAlertDialog))
            .setMessage(message)
            .setIcon(R.drawable.courses)
            .setPositiveButton(pos, listener)
            .setNegativeButton(R.string.button_cancel, null)
            .create()
    }

    fun getDialog(context: Context, title: String, v: View): AlertDialog {
        return AlertDialog.Builder(ContextThemeWrapper(context, R.style.CustomAlertDialog))
            .setTitle(title)
            .setIcon(R.drawable.ic_edit)
            .setView(v)
            .setPositiveButton(R.string.submit, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
    }

    fun getUpdateDialog(
        context: Context,
        info: MyPlanet?,
        progressDialog: CustomProgressDialog?,
        scope: CoroutineScope,
        checkCheckSum: suspend (String) -> Boolean
    ): AlertDialog.Builder {
        return AlertDialog.Builder(context, R.style.CustomAlertDialog)
            .setTitle(R.string.new_version_of_my_planet_available)
            .setMessage(R.string.download_first_to_continue)
            .setNeutralButton(R.string.upgrade_local) { _, _ ->
                startDownloadUpdate(context, UrlUtils.getApkUpdateUrl(info?.localapkpath), progressDialog, scope, checkCheckSum)
            }
            .setPositiveButton(R.string.upgrade) { _, _ ->
                info?.apkpath?.let { path ->
                    startDownloadUpdate(context, path, progressDialog, scope, checkCheckSum)
                }
            }
    }

    fun startDownloadUpdate(
        context: Context,
        path: String,
        progressDialog: CustomProgressDialog?,
        scope: CoroutineScope,
        checkCheckSum: suspend (String) -> Boolean
    ) {
        scope.launch {
            val checksumMatch = checkCheckSum(path)
            if (checksumMatch) {
                Utilities.toast(context, context.getString(R.string.apk_already_exists))
                FileUtils.installApk(context, path)
            } else {
                val urls = arrayListOf(path)
                if (progressDialog != null) {
                    progressDialog.setText(context.getString(R.string.downloading_file))
                    progressDialog.setCancelable(false)
                    progressDialog.show()
                }
                DownloadService.startService(context, "$urls", false)
            }
        }
    }

    fun getCustomProgressDialog(context: Context): CustomProgressDialog {
        return CustomProgressDialog(context)
    }

    class CustomProgressDialog(context: Context) {
        private val binding: DialogProgressBinding = DialogProgressBinding.inflate(LayoutInflater.from(context))
        private val dialogBuilder: AlertDialog.Builder = AlertDialog.Builder(context, R.style.CustomAlertDialog)
        private val progressBar = binding.progressBar
        private val progressText = binding.progressText
        private val progressTitle = binding.progressTitle
        private var dialog: AlertDialog? = null
        private var positiveButtonAction: (() -> Unit)? = null
        private var negativeButtonAction: (() -> Unit)? = null

        init {
            dialogBuilder.setView(binding.root)
            dialogBuilder.setCancelable(false)
            binding.buttonPositive.setOnClickListener {
                positiveButtonAction?.invoke()
            }
            binding.buttonNegative.setOnClickListener {
                negativeButtonAction?.invoke()
            }
        }
        fun setPositiveButton(text: String, isVisible: Boolean = true, listener: () -> Unit) {
            binding.buttonPositive.text = text
            positiveButtonAction = listener
            binding.buttonPositive.visibility = if (isVisible) View.VISIBLE else View.GONE
        }

        fun setNegativeButton(text: String = "Cancel", isVisible: Boolean = true, listener: () -> Unit) {
            binding.buttonNegative.text = text
            negativeButtonAction = listener
            binding.buttonNegative.visibility = if (isVisible) View.VISIBLE else View.GONE
        }

        fun show() {
            if (dialog == null) {
                dialog = dialogBuilder.create()
            }
            if (dialog?.isShowing == false) {
                dialog?.show()
            }
        }

        fun dismiss() {
            dialog?.dismiss()
        }

        fun setCancelable(state: Boolean) {
            dialog?.setCancelable(state)
        }

        fun setMax(maxValue: Int) {
            progressBar.max = maxValue
        }

        fun setProgress(value: Int) {
            if (value < 0) {
                progressBar.isIndeterminate = true
            } else {
                progressBar.isIndeterminate = false
                progressBar.progress = value
            }
        }

        fun setText(text: String) {
            progressText.text = text
            progressText.visibility = View.VISIBLE
        }

        fun setTitle(text: String?) {
            progressTitle.visibility = View.VISIBLE
            progressTitle.text = text
        }
        fun isShowing(): Boolean {
            return dialog?.isShowing == true
        }

        fun setIndeterminateMode(indeterminate: Boolean) {
            progressBar.isIndeterminate = indeterminate
        }

        fun disableNegativeButton() {
            binding.buttonNegative.isEnabled = false
        }

        fun setSyncPhase(phase: String, phaseIndex: Int, totalPhases: Int, stepLabel: String) {
            progressText.visibility = View.GONE
            binding.syncPhaseLabel.text = phase
            binding.syncPhaseLabel.visibility = View.VISIBLE
            binding.syncItemCountRow.visibility = View.VISIBLE
            binding.syncStepText.text = stepLabel
            binding.syncItemProgressBar.visibility = View.GONE
            binding.syncItemCountText.text = ""
        }

        fun setSyncItemProgress(done: Int, total: Int, countLabel: String) {
            binding.syncItemProgressBar.visibility = View.VISIBLE
            binding.syncItemCountRow.visibility = View.VISIBLE
            binding.syncItemCountText.text = countLabel
            if (total > 0) {
                binding.syncItemProgressBar.progress = (done * 100 / total)
            }
        }

        fun resetSyncProgress() {
            binding.syncPhaseLabel.visibility = View.GONE
            binding.syncItemProgressBar.visibility = View.GONE
            binding.syncItemCountRow.visibility = View.GONE
            progressBar.isIndeterminate = true
        }
    }
}
