package `in`.gauthama.galvanizer.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/** The recognizer voice input uses: [speech] null means none, and [description] says why. */
internal class VoiceChoice(val speech: SpeechInput?, val description: String)

/**
 * On-device recognizer first (Android 12+, audio stays on the phone); otherwise the phone's default speech service
 * (often Google's, which may send audio to its servers; offline is asked for where the service supports it); otherwise
 * none. The app must declare RECORD_AUDIO.
 */
internal fun chooseVoice(activity: Activity, language: String? = null, onlineFallback: Boolean = false): VoiceChoice {
    @Suppress("DEPRECATION")
    val declared = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
        .requestedPermissions?.contains(Manifest.permission.RECORD_AUDIO) == true
    if (!declared) return VoiceChoice(null, "the app does not declare RECORD_AUDIO")
    if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(activity))
        return VoiceChoice(PlatformSpeech(activity, onDevice = true, language), "Voice input, on device")
    if (SpeechRecognizer.isRecognitionAvailable(activity))
        return VoiceChoice(PlatformSpeech(activity, onDevice = false, language, onlineFallback), "Voice input, uses the phone's speech service (may be online)")
    return VoiceChoice(null, "this phone has no speech recognizer")
}

/**
 * The platform recognizer: on-device ([onDevice], Android 12+) or the default speech service. [language] (BCP 47, e.g.
 * "en-IN") is asked of either; null: the recognizer's own default. If the on-device recognizer lacks that language,
 * Android 13+ is asked to download it (the user may see a system prompt); Android 12 has no such call, so the language
 * pack has to be installed in the phone's speech settings.
 *
 * [onlineFallback] (default service only, off by default): when the service says its offline model for the language is
 * missing, the same tap is tried once more without asking for offline, and later taps do not ask for it either. The
 * audio may then go to the service's servers.
 */
internal class PlatformSpeech(
    private val activity: Activity, private val onDevice: Boolean, private val language: String? = null,
    private val onlineFallback: Boolean = false,
) : SpeechInput {
    private var rec: SpeechRecognizer? = null
    /** Set once the default service reported no offline model and [onlineFallback] allows going online. */
    private var online = false

    /**
     * Debug builds of the host app only (android:debuggable, so never in a release build): every partial and final
     * transcript, each alternative with its confidence, and errors, under the tag "GalvanizerVoice". To have
     * alternatives at all, debug builds ask for up to [DEBUG_MAX_RESULTS] results; the first one is still the one used.
     */
    private val debug = activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private var partials = 0
    private fun dlog(msg: String) { if (debug) Log.d(TAG, msg) }

    private fun create(): SpeechRecognizer =
        if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)
        else SpeechRecognizer.createSpeechRecognizer(activity)

    override fun start(listener: SpeechInput.Listener) = start(listener, 1)

    /** [alternatives] > 1 only while a guided question with options waits; normal commands ask for 1 as before. */
    override fun start(listener: SpeechInput.Listener, alternatives: Int) {
        val max = maxOf(alternatives, if (debug) DEBUG_MAX_RESULTS else 1)
        val r = rec ?: create().also { rec = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(b: Bundle?) {
                if (debug) dlog("partial ${++partials}: \"${first(b)}\"")
                first(b)?.let(listener::onPartial)
            }
            override fun onResults(b: Bundle?) {
                if (debug) logResults(b)
                if (alternatives > 1) listener.onAlternatives(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                listener.onResult(first(b))
            }
            override fun onError(code: Int) {
                val noModel = code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                if (noModel && onlineFallback && !onDevice && !online) {
                    online = true
                    dlog("error $code: no offline model, trying again without asking for offline")
                    // a fresh recognizer, after this callback returns
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        rec?.destroy(); rec = null; start(listener, alternatives)
                    }
                    return
                }
                report(code)
            }
            private fun report(code: Int) = listener.onError(when (code) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceError.NO_MATCH
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceError.NO_PERMISSION
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> VoiceError.LANGUAGE
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> VoiceError.BUSY
                else -> VoiceError.OTHER
            }.also { dlog("error $code -> $it") }.also { if (it == VoiceError.LANGUAGE) requestLanguageDownload() }, code)
        })
        partials = 0
        dlog("start: ${if (onDevice) "on-device recognizer" else "default speech service"}${if (online) " (online allowed)" else ""}, language " +
            (language ?: "not set (recognizer default; phone ${java.util.Locale.getDefault().toLanguageTag()})") +
            ", max results $max")
        r.startListening(intent().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, max)
            // a hint only for the default service: its offline model for [language] if installed; dropped once [online]
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, !online))
    }

    /** The request: free form, and [language] for both the recognizer and its language preference. */
    private fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .apply { language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it); putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, it) } }

    /** On-device recognizer without [language]: Android 13+ downloads it (once asked; the next tap may work). */
    private fun requestLanguageDownload() {
        if (!onDevice || language == null || Build.VERSION.SDK_INT < 33) return
        runCatching { rec?.triggerModelDownload(intent()) }
            .onSuccess { dlog("asked to download on-device $language") }.onFailure { dlog("download request failed: $it") }
    }

    private fun logResults(b: Bundle?) {
        val texts = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        val conf = b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
        dlog("final after $partials partials: ${texts.size} result(s)")
        texts.forEachIndexed { i, t -> dlog("  ${if (i == 0) "used" else "alt $i"}: \"$t\"" + (conf?.getOrNull(i)?.let { " confidence $it" } ?: "")) }
    }

    private companion object {
        const val TAG = "GalvanizerVoice"
        const val DEBUG_MAX_RESULTS = 5
    }

    private fun first(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    override fun stop() { rec?.stopListening() }
    override fun cancel() { rec?.cancel() }
    override fun release() { rec?.destroy(); rec = null }
}

internal fun hasMicPermission(activity: Activity) =
    ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * The system permission dialog; the answer comes back through the activity's result registry (ComponentActivity only;
 * a plain Activity gets no answer here, so [onResult] is not called and the next tap checks again).
 */
internal fun requestMicPermission(activity: Activity, onResult: (Boolean) -> Unit) {
    val a = activity as? ComponentActivity
    if (a == null) {
        androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), 0x6a1)
        return // a plain Activity gets no callback here: the user allows, then taps the mic again
        return
    }
    var launcher: androidx.activity.result.ActivityResultLauncher<String>? = null
    launcher = a.activityResultRegistry.register("galvanizer-mic", ActivityResultContracts.RequestPermission()) { ok ->
        launcher?.unregister(); onResult(ok)
    }
    launcher.launch(Manifest.permission.RECORD_AUDIO)
}
