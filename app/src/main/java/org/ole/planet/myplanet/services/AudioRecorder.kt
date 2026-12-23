package org.ole.planet.myplanet.services

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import org.ole.planet.myplanet.MainApplication.Companion.context
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnAudioRecordListener
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.Utilities

class AudioRecorder {
    private var outputFile: String? = null
    private var myAudioRecorder: MediaRecorder? = null
    private var audioRecordListener: OnAudioRecordListener? = null
    private var caller: ActivityResultCaller? = null
    private lateinit var permissionLauncher: ActivityResultLauncher<String>

    fun forceStop() {
        myAudioRecorder?.let { recorder ->
            try {
                recorder.stop()
            } catch (_: RuntimeException) {
            } finally {
                try {
                    recorder.release()
                } catch (_: Exception) {
                }
            }
        }
        myAudioRecorder = null
        audioRecordListener?.onError("Recording stopped")
    }

    fun setAudioRecordListener(audioRecordListener: OnAudioRecordListener): AudioRecorder {
        this.audioRecordListener = audioRecordListener
        return this
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun startRecording() {
        outputFile = createAudioFile()
        myAudioRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

        myAudioRecorder?.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(SAMPLE_RATE)
            setAudioEncodingBitRate(BIT_RATE)
            setOutputFile(outputFile)
            try {
                prepare()
                start()
                audioRecordListener?.onRecordStarted()
            } catch (e: Exception) {
                myAudioRecorder = null
                audioRecordListener?.onError(e.message)
            }
        }
    }

    private fun createAudioFile(): String? {
        var audioFileName: String
        var audioFile: File
        var attempt = 0
        do {
            audioFileName = "${UUID.randomUUID()}.aac"
            audioFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), audioFileName)
            attempt++
        } while (audioFile.exists() && attempt < 100)
        if (attempt >= 100) {
            return null
        }
        return audioFile.absolutePath
    }

    fun isRecording(): Boolean {
        return myAudioRecorder != null
    }

    fun stopRecording() {
        myAudioRecorder?.let { recorder ->
            var stoppedSuccessfully = false
            try {
                if (isRecording()) {
                    recorder.stop()
                    stoppedSuccessfully = true
                }
            } catch (e: RuntimeException) {
                audioRecordListener?.onError(e.message)
            } finally {
                try {
                    recorder.release()
                } catch (_: Exception) {
                }
                myAudioRecorder = null
            }
            if (stoppedSuccessfully) {
                audioRecordListener?.onRecordStopped(outputFile)
            }
        }
    }

    fun setCaller(caller: ActivityResultCaller, context: Context){
        this.caller = caller
        permissionLauncher =
            caller.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted){
                    toggleRecording()
                }
                else {
                    val activity = context as? Activity
                    if (activity != null && !shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) {
                        activity.confirmDialog(
                            title = activity.getString(R.string.permission_required),
                            message = activity.getString(R.string.microphone_permission_required),
                            positiveText = activity.getString(R.string.settings),
                            onPositive = {
                                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                val uri: Uri = Uri.fromParts("package", context.packageName, null)
                                intent.data = uri
                                context.startActivity(intent)
                            },
                            negativeText = activity.getString(R.string.cancel)
                        )
                    } else {
                        Utilities.toast(context, context.getString(R.string.microphone_permission_required))
                    }
                }
            }
    }

    fun onRecordClicked() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) {
            toggleRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun toggleRecording() {
        if (this.isRecording()) {
            this.stopRecording()
        } else {
            this.startRecording()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 44_100
        private const val BIT_RATE = 128_000
    }
}
