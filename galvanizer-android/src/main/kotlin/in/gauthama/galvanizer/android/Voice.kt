package `in`.gauthama.galvanizer.android

/** One utterance at a time. Callbacks on the main thread. */
interface SpeechInput {
    fun start(listener: Listener)
    /** 0.8.0: ask for up to [alternatives] transcripts ([Listener.onAlternatives]); default: as [start]. */
    fun start(listener: Listener, alternatives: Int) = start(listener)
    /** End of speech now: the result still comes. */
    fun stop()
    /** Drop: no result. */
    fun cancel()
    fun release()

    interface Listener {
        fun onPartial(text: String)
        /** Every transcript the recognizer gave, best first, just before [onResult] (which gets the first). */
        fun onAlternatives(texts: List<String>) {}
        fun onResult(text: String?)
        fun onError(error: VoiceError, code: Int = 0)
    }
}

enum class VoiceError { NO_MATCH, NO_PERMISSION, LANGUAGE, BUSY, OTHER }

/** What voice input needs from the bar and the activity. Main thread. */
interface VoiceHost {
    fun hasPermission(): Boolean
    fun requestPermission(onResult: (Boolean) -> Unit)
    fun setMic(enabled: Boolean, description: String, listening: Boolean, onTap: (() -> Unit)?)
    /** The card says "Listening…" with a Stop button. */
    fun showListening(onStop: () -> Unit)
    fun showMessage(message: String)
    /** Partial text in the field, without focus or keyboard. */
    fun setText(text: String)
    /** The recognized text runs like a typed command (field + Send). */
    fun send(text: String)
    /** 0.8.0: transcripts to ask the recognizer for (more than 1 only while a guided question with options waits). */
    fun alternatives(): Int = 1
    /** 0.8.0: the transcript to use among [texts] (best first); default the first. */
    fun choose(texts: List<String>): String = texts.first()
}

/**
 * Mic button -> speech -> command. Tap: microphone permission if needed, then "Listening…" (Stop, or a second tap,
 * ends the speech); partial text shows in the field; the result is sent at once like a typed command. Nothing heard:
 * "Didn't catch that, try again". The mic is disabled (shown dimmed, with a description saying why) when there is no
 * recognizer ([description] says why) and while the bar is busy; collapse cancels listening.
 */
class VoiceController(
    private val speech: SpeechInput?,
    /** With [speech]: what the mic is called ("Voice input, on device"). Without: why there is no voice input. */
    private val description: String?,
    private val host: VoiceHost,
    private val log: (String) -> Unit = {},
) {
    private var listening = false
    private var busyLabel: String? = null
    /** Results of an older session (after a cancel or collapse) are dropped. */
    private var session = 0
    val isListening: Boolean get() = listening

    init { updateMic() }

    /** The bar is busy ([label], e.g. "Thinking") or not (null): the mic is disabled while busy. */
    fun setBusy(label: String?) {
        busyLabel = label
        if (label != null && listening) { log("voice: cancelled, bar busy"); cancel() }
        updateMic()
    }

    fun onCollapsed() { if (listening) { log("voice: cancelled, collapsed"); cancel() } }

    fun release() { cancel(); speech?.release() }

    private fun updateMic() = when {
        speech == null -> host.setMic(false, "Voice input not available: $description", false, null)
        busyLabel != null -> host.setMic(false, "Voice input, busy: $busyLabel", false, null)
        listening -> host.setMic(true, "Stop listening", true, ::tap)
        else -> host.setMic(true, description ?: "Voice input", false, ::tap)
    }

    fun tap() {
        val s = speech ?: return
        if (busyLabel != null) { log("voice: tap ignored, busy"); return }
        if (listening) { s.stop(); return }
        if (host.hasPermission()) start(s)
        else host.requestPermission { ok ->
            if (ok) { if (!listening && busyLabel == null) start(s) }
            else host.showMessage("Voice input needs the microphone permission")
        }
    }

    private fun cancel() {
        if (!listening) return
        session++; listening = false
        speech?.cancel(); host.setText(""); updateMic()
    }

    private fun start(s: SpeechInput) {
        val id = ++session
        listening = true; updateMic()
        host.setText("")
        host.showListening { if (session == id && listening) s.stop() }
        val wanted = host.alternatives()
        var alts: List<String> = emptyList()
        val listener = object : SpeechInput.Listener {
            override fun onPartial(text: String) { if (session == id && listening) host.setText(text) }
            override fun onAlternatives(texts: List<String>) { if (session == id) alts = texts.map { it.trim() }.filter { it.isNotEmpty() } }
            override fun onResult(text: String?) {
                if (!end(id)) return
                // more than one transcript only when asked for (a guided question with options): the host picks one
                val t = if (wanted > 1 && alts.size > 1) host.choose(alts).also { if (it != alts[0]) log("voice: \"$it\" chosen over \"${alts[0]}\"") }
                    else text?.trim().orEmpty()
                log("voice: \"$t\"")
                if (t.isEmpty()) { host.setText(""); host.showMessage("Didn't catch that, try again") } else host.send(t)
            }
            override fun onError(error: VoiceError, code: Int) {
                if (!end(id)) return
                log("voice: error $error $code")
                host.setText("")
                host.showMessage(when (error) {
                    VoiceError.NO_MATCH -> "Didn't catch that, try again"
                    VoiceError.NO_PERMISSION -> "Voice input needs the microphone permission"
                    VoiceError.LANGUAGE -> "On-device speech for this language is not installed"
                    VoiceError.BUSY -> "The speech recognizer is busy, try again"
                    VoiceError.OTHER -> "Voice input failed (error $code)"
                })
            }
        }
        if (wanted > 1) s.start(listener, wanted) else s.start(listener)
    }

    /** True if [id] is the current listening session; ends it. */
    private fun end(id: Int): Boolean {
        if (session != id || !listening) return false
        listening = false; updateMic(); return true
    }
}
