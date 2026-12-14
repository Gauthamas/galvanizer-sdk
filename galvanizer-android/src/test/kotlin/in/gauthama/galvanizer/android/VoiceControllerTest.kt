package `in`.gauthama.galvanizer.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeSpeech : SpeechInput {
    var listener: SpeechInput.Listener? = null
    val calls = ArrayList<String>()
    override fun start(listener: SpeechInput.Listener) { calls += "start"; this.listener = listener }
    override fun start(listener: SpeechInput.Listener, alternatives: Int) { calls += "start $alternatives"; this.listener = listener }
    override fun stop() { calls += "stop" }
    override fun cancel() { calls += "cancel" }
    override fun release() { calls += "release" }
}

open class FakeVoiceHost(var granted: Boolean = true, var grant: Boolean? = true) : VoiceHost {
    data class Mic(val enabled: Boolean, val description: String, val listening: Boolean, val tap: (() -> Unit)?)
    var mic: Mic? = null
    val events = ArrayList<String>()
    var stop: (() -> Unit)? = null
    var field = ""
    override fun hasPermission() = granted
    override fun requestPermission(onResult: (Boolean) -> Unit) { events += "ask permission"; grant?.let { granted = it; onResult(it) } }
    override fun setMic(enabled: Boolean, description: String, listening: Boolean, onTap: (() -> Unit)?) { mic = Mic(enabled, description, listening, onTap) }
    override fun showListening(onStop: () -> Unit) { stop = onStop; events += "listening" }
    override fun showMessage(message: String) { events += "msg: $message" }
    override fun setText(text: String) { field = text }
    override fun send(text: String) { events += "send: $text" }
}

class VoiceControllerTest {
    private val speech = FakeSpeech()
    private val host = FakeVoiceHost()
    private fun voice(s: SpeechInput? = speech, why: String? = null) = VoiceController(s, why ?: "Voice input", host)

    @Test fun no_recognizer_keeps_the_mic_disabled_and_says_why() {
        voice(null, "this phone has no on-device speech recognizer")
        assertEquals(FakeVoiceHost.Mic(false, "Voice input not available: this phone has no on-device speech recognizer", false, null), host.mic)
    }

    @Test fun tap_listens_shows_partial_text_and_sends_the_result() {
        val v = voice()
        assertTrue(host.mic!!.enabled); assertEquals("Voice input", host.mic!!.description)
        host.mic!!.tap!!()
        assertEquals(listOf("start"), speech.calls); assertTrue(v.isListening)
        assertEquals(listOf("listening"), host.events)
        assertTrue(host.mic!!.listening); assertEquals("Stop listening", host.mic!!.description)
        speech.listener!!.onPartial("add a plant")
        assertEquals("add a plant", host.field)
        speech.listener!!.onResult(" add a plant called rose ")
        assertEquals("send: add a plant called rose", host.events.last())
        assertFalse(v.isListening); assertFalse(host.mic!!.listening); assertTrue(host.mic!!.enabled)
    }

    @Test fun stop_and_a_second_tap_end_the_speech() {
        voice()
        host.mic!!.tap!!(); host.stop!!()
        assertEquals(listOf("start", "stop"), speech.calls)
        host.mic!!.tap!!()
        assertEquals(listOf("start", "stop", "stop"), speech.calls)
    }

    @Test fun nothing_heard_or_an_error_says_so_and_sends_nothing() {
        voice()
        host.mic!!.tap!!(); speech.listener!!.onResult("  ")
        assertEquals("msg: Didn't catch that, try again", host.events.last())
        host.mic!!.tap!!(); speech.listener!!.onError(VoiceError.NO_MATCH)
        assertEquals("msg: Didn't catch that, try again", host.events.last())
        host.mic!!.tap!!(); speech.listener!!.onError(VoiceError.LANGUAGE)
        assertEquals("msg: On-device speech for this language is not installed", host.events.last())
        host.mic!!.tap!!(); speech.listener!!.onError(VoiceError.OTHER, 11)
        assertEquals("msg: Voice input failed (error 11)", host.events.last())
        assertTrue(host.events.none { it.startsWith("send:") }); assertEquals("", host.field)
    }

    @Test fun permission_is_asked_on_the_first_tap() {
        host.granted = false
        voice()
        host.mic!!.tap!!()
        assertEquals(listOf("ask permission", "listening"), host.events); assertEquals(listOf("start"), speech.calls)
    }

    @Test fun permission_denied_says_so_and_does_not_listen() {
        host.granted = false; host.grant = false
        voice()
        host.mic!!.tap!!()
        assertEquals(listOf("ask permission", "msg: Voice input needs the microphone permission"), host.events)
        assertTrue(speech.calls.isEmpty())
    }

    @Test fun mic_is_disabled_while_busy_and_a_tap_does_nothing() {
        val v = voice()
        val tap = host.mic!!.tap!!
        v.setBusy("Thinking")
        assertEquals(FakeVoiceHost.Mic(false, "Voice input, busy: Thinking", false, null), host.mic)
        tap() // a stale tap (backstop)
        assertTrue(speech.calls.isEmpty())
        v.setBusy(null)
        assertTrue(host.mic!!.enabled)
    }

    @Test fun collapse_or_busy_cancels_listening_and_drops_its_result() {
        val v = voice()
        host.mic!!.tap!!(); val first = speech.listener!!
        v.onCollapsed()
        assertEquals(listOf("start", "cancel"), speech.calls); assertFalse(v.isListening)
        first.onResult("delete the basil") // late result of the cancelled session
        assertTrue(host.events.none { it.startsWith("send:") })
        host.mic!!.tap!!(); val second = speech.listener!!
        v.setBusy("Working")
        second.onResult("delete the basil")
        assertTrue(host.events.none { it.startsWith("send:") })
        assertNull(host.mic!!.tap)
    }

    @Test fun release_cancels_and_frees_the_recognizer() {
        val v = voice()
        host.mic!!.tap!!(); v.release()
        assertEquals(listOf("start", "cancel", "release"), speech.calls)
    }

    @Test fun alternatives_only_when_the_host_asks_and_the_host_picks_among_them() {
        // normal commands: one transcript asked for, the first used, even if the recognizer gives more (debug builds)
        voice().tap()
        assertEquals(listOf("start"), speech.calls)
        speech.listener!!.onAlternatives(listOf("add a task", "never"))
        speech.listener!!.onResult("add a task")
        assertEquals("send: add a task", host.events.last())
        // a guided question with options: three asked for, the host's pick sent
        val picky = object : FakeVoiceHost() {
            override fun alternatives() = 3
            override fun choose(texts: List<String>) = texts.first { it == "basil" }
        }
        val s2 = FakeSpeech()
        VoiceController(s2, "Voice input", picky).tap()
        assertEquals(listOf("start 3"), s2.calls)
        s2.listener!!.onAlternatives(listOf("bezel", "basil"))
        s2.listener!!.onResult("bezel")
        assertEquals("send: basil", picky.events.last())
    }
}
