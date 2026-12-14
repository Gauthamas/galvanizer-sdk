package `in`.gauthama.galvanizer.slm

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.Galvanizer
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.galvanizer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Scripted fake model: answers per suffix, records every call. */
class FakeEngine(private val answers: Map<String, String> = emptyMap(), var failLoad: Boolean = false, var completeMs: Long = 0, var prefillMs: Long = 0) : LlmEngine {
    /** True while a (slow) [prefill] runs. */
    @Volatile var prefilling = false
    @Volatile private var cancelled = false
    override fun cancel() { cancelled = true }
    override var loaded = false
    val calls = ArrayList<String>()
    var attached: String? = null
    var prefix: String? = null
    var grammar: String? = null
    /** The model file's format tag (GGUF general.description); null = untagged (format 1). */
    var tag: String? = null
    /** Number of [calls] when the tag was last read (it must be read before "load"). */
    var tagReadAt = -1
    override fun formatTag(modelPath: String): String? { tagReadAt = calls.size; return tag }
    override fun load(modelPath: String, threads: Int, nCtx: Int) {
        calls += "load $modelPath"; if (failLoad) error("no file"); loaded = true
    }
    override fun setAdapter(path: String?) { calls += "adapter $path"; attached = path; prefix = null }
    override fun prefill(prefix: String, grammar: String): Step {
        calls += "prefill"
        cancelled = false // as the native engine: a new prefill clears an old cancel
        prefilling = true
        try {
            val end = System.currentTimeMillis() + prefillMs
            while (System.currentTimeMillis() < end) { if (cancelled) { this.prefix = null; throw EngineCancelled() }; Thread.sleep(2) }
        } finally { prefilling = false }
        this.prefix = prefix; this.grammar = grammar; return Step(100, 50.0)
    }
    override fun complete(suffix: String, maxTokens: Int): Completion {
        check(prefix != null) { "no prefix" }
        calls += "complete"
        cancelled = false
        val end = System.currentTimeMillis() + completeMs
        while (System.currentTimeMillis() < end) { if (cancelled) throw EngineCancelled(); Thread.sleep(2) }
        val sentence = suffix.substringAfter('\n').substringBefore("<|im_end|>")
        return Completion(answers[sentence] ?: "none", Step(12, 6.0), Step(5, 20.0))
    }
    override fun release() { calls += "release"; loaded = false; prefix = null }
}

class SlmTest {
    private val expected = JSONObject(javaClass.getResource("/expected_prompt.json")!!.readText())
    private val noop: (String) -> Unit = {}

    /** Same actions as the frozen prompt copies (expected_prompt.json), declared with the core DSL. */
    private val reg = galvanizer {
        screens("home", "settings")
        action("lock_door", "Lock the front door") { availableOn("home"); handler {} }
        action("add_note", "Add a note to a plant") { text("plant"); text("note", required = false); availableOn("home"); handler {} }
        action("water_plant", "Water a plant on a date") { text("plant"); date("when", required = false); number("litres"); availableOn("home"); handler {} }
        action("set_light", "Set the grow light mode") { choice("mode", "off", "low", "full sun"); handler {} }
    }
    private val home: List<ActionSpec> get() = reg.available("home")
    private val today = LocalDate.parse("2026-12-02")

    // ---- Prompt: character for character with the frozen copy of the training and evaluation prompt ----
    @Test fun prefix_matches_eval_and_training() = assertEquals(expected.getString("prefix"), Prompt.prefix(home))
    @Test fun suffix_matches_eval_and_training() =
        assertEquals(expected.getString("suffix"), Prompt.suffix(expected.getString("sentence"), LocalDate.parse(expected.getString("today"))))
    @Test fun grammar_matches_eval() = assertEquals(expected.getString("grammar"), Prompt.grammar(home))
    @Test fun item_type_as_trained() = // training type string "item:plant"
        assertEquals("existing plant", Prompt.type(`in`.gauthama.galvanizer.core.ParamType.Item("plant") { emptyList() }))
    @Test fun suffix_flattens_newlines() = assertTrue(Prompt.suffix("a\nb", today).contains("\na b<|im_end|>"))
    @Test fun only_available_actions_in_prompt() {
        val p = Prompt.prefix(reg.available("settings"))
        assertTrue("set_light(" in p); assertFalse("lock_door" in p)
    }

    // ---- Parser ----
    private fun parse(s: String) = OutputParser.parse(s, home, "Q?")
    @Test fun parses_calls() {
        assertEquals(MapResult.Call("lock_door", emptyMap()), parse("lock_door"))
        assertEquals(MapResult.Call("water_plant", mapOf("plant" to "fern", "litres" to "2")), parse(" water_plant|plant=fern |litres= 2\n"))
        assertEquals(MapResult.Call("add_note", mapOf("plant" to "fern", "note" to "a=b")), parse("add_note|plant=fern|note=a=b"))
    }
    @Test fun parses_none_and_ask() {
        assertEquals(MapResult.None, parse("none"))
        assertEquals(MapResult.Ask("Q?"), parse("ask"))
    }
    @Test fun malformed_is_none() {
        listOf("", "  ", "fly_me", "open_gate|mode=low" /* not offered */, "water_plant|plant", "water_plant|=fern",
            "water_plant|plant=", "water_plant|plant=a|Plant=b", "lock_door\nnone", "Lock_door", "none|x=1", "ask please")
            .forEach { assertEquals("'$it'", MapResult.None, parse(it)) }
    }

    // ---- SlmMapper with the fake model ----
    private fun mapper(engine: FakeEngine, cfg: SlmConfig = SlmConfig("/m/base.gguf", idleReleaseMs = 0)) = SlmMapper(cfg, engine, noop)

    @Test fun mapper_sends_exact_prompt_and_parses() {
        val e = FakeEngine(mapOf("water the fern tomorrow, 2 litres" to "water_plant|plant=fern|when=tomorrow|litres=2"))
        val m = mapper(e)
        val r = m.map("water the fern tomorrow, 2 litres", home, today)
        assertEquals(MapResult.Call("water_plant", mapOf("plant" to "fern", "when" to "tomorrow", "litres" to "2")), r)
        assertEquals(expected.getString("prefix"), e.prefix); assertEquals(expected.getString("grammar"), e.grammar)
        assertEquals(SlmState.Ready, m.state)
    }

    @Test fun prefix_cached_per_screen() {
        val e = FakeEngine(); val m = mapper(e)
        m.map("a", home, today); m.map("b", home, today)
        assertEquals(listOf("load /m/base.gguf", "prefill", "complete", "complete"), e.calls)
        assertTrue(m.lastTiming!!.prefix == null && m.lastTiming!!.load == null)
        m.map("c", reg.available("settings"), today) // other screen: new prefix
        assertEquals(2, e.calls.count { it == "prefill" })
    }

    @Test fun cache_off_prefills_every_call() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, prefixCache = false))
        m.map("a", home, today); m.map("b", home, today)
        assertEquals(2, e.calls.count { it == "prefill" })
    }

    @Test fun adapter_attached_on_load_and_swappable() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", "/m/car.gguf", idleReleaseMs = 0))
        m.map("a", home, today)
        assertEquals(listOf("load /m/base.gguf", "adapter /m/car.gguf", "prefill", "complete"), e.calls)
        assertTrue(m.lastTiming!!.load != null)
        e.calls.clear()
        m.configure(m.config.copy(adapterPath = null)) // detach: base stays loaded, prefix recomputed
        m.map("a", home, today)
        assertEquals(listOf("adapter null", "prefill", "complete"), e.calls)
        e.calls.clear()
        m.configure(m.config.copy(modelPath = "/m/other.gguf")) // new base: release, load on next use
        assertEquals(SlmState.Idle, m.state)
        m.map("a", home, today)
        assertEquals(listOf("release", "load /m/other.gguf", "prefill", "complete"), e.calls)
    }

    @Test fun lifecycle_states_and_release() {
        val e = FakeEngine(); val m = mapper(e); val seen = ArrayList<SlmState>()
        m.onState = { seen += it }
        m.map("a", home, today)
        assertEquals(listOf(SlmState.GettingReady, SlmState.Ready), seen)
        m.release()
        assertFalse(e.loaded); assertEquals(SlmState.Idle, m.state)
        m.map("a", home, today) // reloads on its own
        assertTrue(e.loaded); assertEquals(2, e.calls.count { it.startsWith("load") })
    }

    @Test fun prepare_loads_in_background() {
        val e = FakeEngine(); val m = mapper(e)
        m.prepare()
        val t = System.currentTimeMillis()
        while (m.state != SlmState.Ready && System.currentTimeMillis() - t < 2000) Thread.sleep(5)
        assertEquals(SlmState.Ready, m.state); assertTrue(e.loaded)
        m.close()
    }

    // ---- prefix warm-up: Ready only with the prefix cached; rebuilt after a screen change ----
    private fun until(ms: Long = 2000, cond: () -> Boolean) {
        val t = System.currentTimeMillis()
        while (!cond() && System.currentTimeMillis() - t < ms) Thread.sleep(5)
        assertTrue(cond())
    }
    private val settings: List<ActionSpec> get() = reg.available("settings")

    @Test fun prepare_with_actions_builds_the_prefix_before_ready() {
        val e = FakeEngine(mapOf("lock it" to "lock_door")); val m = mapper(e)
        var callsAtReady: List<String>? = null
        m.onState = { if (it == SlmState.Ready) callsAtReady = synchronized(e.calls) { e.calls.toList() } }
        m.prepare(home)
        until { m.state == SlmState.Ready }
        assertEquals(listOf("load", "prefill"), callsAtReady!!.map { it.substringBefore(' ') })
        assertTrue(m.isWarm(home))
        assertEquals(MapResult.Call("lock_door", emptyMap()), m.map("lock it", home, today))
        assertNull(m.lastTiming!!.prefix) // the first command did not prefill
        assertEquals(1, e.calls.count { it == "prefill" })
        m.close()
    }

    @Test fun warm_rebuilds_the_prefix_after_a_screen_change() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, warmDelayMs = 20))
        m.prepare(home); until { m.state == SlmState.Ready }
        m.warm(settings)
        until { m.isWarm(settings) }
        m.map("full sun", settings, today)
        assertNull(m.lastTiming!!.prefix)
        assertEquals(2, e.calls.count { it == "prefill" })
        m.close()
    }

    @Test fun only_the_latest_warm_runs() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, warmDelayMs = 100))
        m.prepare(home); until { m.state == SlmState.Ready }
        m.warm(settings); m.warm(home) // back on home before the first ran
        Thread.sleep(300)
        assertEquals(1, e.calls.count { it == "prefill" }); assertTrue(m.isWarm(home))
        m.close()
    }

    @Test fun a_closed_model_refuses_to_load_again() {
        val e = FakeEngine(mapOf("lock it" to "lock_door"))
        val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 50, warmDelayMs = 0))
        val states = java.util.Collections.synchronizedList(ArrayList<SlmState>())
        m.onState = { states += it }
        assertEquals(MapResult.Call("lock_door", emptyMap()), m.map("lock it", home, today))
        m.close(); assertTrue(m.isClosed); assertFalse(e.loaded)
        val loads = e.calls.count { it.startsWith("load") }
        states.clear()

        assertEquals(MapResult.None, m.map("lock it", home, today)) // no exception, no reload
        assertTrue((m.state as SlmState.Failed).error is SlmClosedException)
        m.prepare(home); m.warm(home) // no RejectedExecutionException from the stopped worker
        Thread.sleep(100)
        assertEquals(loads, e.calls.count { it.startsWith("load") }); assertFalse(e.loaded)
        assertFalse(SlmState.Ready in states); assertFalse(SlmState.GettingReady in states)
        assertTrue(states.all { it is SlmState.Failed && it.error is SlmClosedException })
        m.close() // twice is safe
    }

    @Test fun warm_does_not_load_the_model() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, warmDelayMs = 0))
        m.warm(home); Thread.sleep(100)
        assertTrue(e.calls.isEmpty()); assertEquals(SlmState.Idle, m.state)
        m.close()
    }

    @Test fun warm_prefix_off_keeps_the_old_behaviour() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, warmPrefix = false))
        m.prepare(home); until { m.state == SlmState.Ready }
        assertEquals(0, e.calls.count { it == "prefill" })
        m.map("lock it", home, today)
        assertNotNull(m.lastTiming!!.prefix)
        m.close()
    }

    // ---- closing never waits for the model (0.9.1) ----
    private fun timedMs(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }

    @Test fun close_during_a_long_warm_up_does_not_wait_for_it() {
        val e = FakeEngine(prefillMs = 20_000); val m = mapper(e)
        val states = java.util.Collections.synchronizedList(ArrayList<SlmState>())
        m.onState = { states += it }
        m.prepare(home)
        until { e.prefilling } // the 20 s warm-up holds the model
        val ms = timedMs { m.close() } // as onDestroy, on the calling (main) thread
        assertTrue("close took $ms ms", ms < 200)
        until { !e.loaded } // warm-up cancelled, model released on the mapper's thread
        assertEquals(SlmState.Idle, m.state)
        assertFalse(states.any { it is SlmState.Failed }) // a cancelled warm-up is not a failure
        assertEquals(MapResult.None, m.map("lock it", home, today)) // still closed for good
        assertEquals(1, e.calls.count { it.startsWith("load") })
    }

    @Test fun release_during_a_warm_up_after_a_screen_change_does_not_wait_and_the_next_command_reloads() {
        val e = FakeEngine(mapOf("lock it" to "lock_door")); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, warmDelayMs = 0))
        m.prepare(home); until { m.state == SlmState.Ready }
        e.prefillMs = 20_000
        m.warm(settings); until { e.prefilling }
        val ms = timedMs { m.release() } // as the app going to the background (onStop, main thread)
        assertTrue("release took $ms ms", ms < 200)
        until { !e.loaded }; assertEquals(SlmState.Idle, m.state)
        e.prefillMs = 0
        assertEquals(MapResult.Call("lock_door", emptyMap()), m.map("lock it", home, today)) // loads again
        assertEquals(2, e.calls.count { it.startsWith("load") })
        m.close()
    }

    @Test fun release_during_a_command_does_not_wait_and_the_command_still_finishes() {
        val e = FakeEngine(mapOf("lock it" to "lock_door"), completeMs = 500); val m = mapper(e)
        var r: MapResult? = null
        val t = Thread { r = m.map("lock it", home, today) }.apply { start() }
        until { e.calls.contains("complete") }
        val ms = timedMs { m.release() }
        assertTrue("release took $ms ms", ms < 200)
        t.join(5000)
        assertEquals(MapResult.Call("lock_door", emptyMap()), r) // the command is not cancelled
        until { !e.loaded }; assertEquals(SlmState.Idle, m.state)
        m.close()
    }

    @Test fun idle_release() {
        val e = FakeEngine(); val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 50))
        m.map("a", home, today)
        val t = System.currentTimeMillis()
        while (e.loaded && System.currentTimeMillis() - t < 2000) Thread.sleep(5)
        assertFalse(e.loaded); assertEquals(SlmState.Idle, m.state)
        m.close()
    }

    @Test fun load_failure_gives_none_and_failed() {
        val e = FakeEngine(failLoad = true); val m = mapper(e)
        assertEquals(MapResult.None, m.map("a", home, today))
        assertTrue(m.state is SlmState.Failed); assertNull(m.lastTiming)
    }

    @Test fun time_limit_cancels_and_gives_unsure_with_reason() {
        val e = FakeEngine(mapOf("a" to "lock_door"), completeMs = 2000)
        val m = mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, timeLimitMs = 100))
        val t0 = System.currentTimeMillis()
        assertEquals(MapResult.Unsure(emptyList(), "Took too long, try again"), m.map("a", home, today))
        assertTrue(System.currentTimeMillis() - t0 < 1000)
        assertEquals(SlmState.Ready, m.state) // a timeout is not a failure
        // the next command works and re-prefills (the cancelled run's cache is dropped)
        e.completeMs = 0
        assertEquals(MapResult.Call("lock_door", emptyMap()), m.map("a", home, today))
        assertEquals(2, e.calls.count { it == "prefill" })
        // through the core: the reason survives validation with no candidates
        e.completeMs = 2000
        assertEquals(MapResult.Unsure(emptyList(), "Took too long, try again"), Galvanizer(reg, m) { today }.propose("a", "home"))
        m.close()
    }

    @Test fun no_limit_when_zero() {
        val e = FakeEngine(mapOf("a" to "lock_door"), completeMs = 150)
        assertEquals(MapResult.Call("lock_door", emptyMap()), mapper(e, SlmConfig("/m/base.gguf", idleReleaseMs = 0, timeLimitMs = 0)).map("a", home, today))
    }

    @Test fun through_core_validator() {
        // the model copies a value not in the sentence: the core turns it into Ask; an unsure "ask" stays Ask
        val e = FakeEngine(mapOf("water the fern 2 litres" to "water_plant|plant=rose|litres=2", "water it" to "ask"))
        val g = Galvanizer(reg, mapper(e)) { today }
        assertEquals(MapResult.Ask("Missing: plant. Try: <plant>", "water_plant", mapOf("litres" to "2"), listOf("plant")), g.propose("water the fern 2 litres", "home"))
        assertEquals(MapResult.Ask("Please say the whole command"), g.propose("water it", "home"))
    }

    @Test fun default_time_limit_is_10_s() {
        assertEquals(10_000L, SlmConfig("/m/base.gguf").timeLimitMs)
    }

    // ---- Format 2 (generic100v2, galv-format-2): prompt, parser, format from the model file ----
    private val expected2 = JSONObject(javaClass.getResource("/expected_prompt2.json")!!.readText())
    @Test fun format2_prefix_matches_eval_and_training() = assertEquals(expected2.getString("prefix"), Prompt.prefix(home, PromptFormat.V2))
    @Test fun format2_suffix_and_grammar_as_format1() {
        assertEquals(expected2.getString("suffix"), Prompt.suffix(expected2.getString("sentence"), LocalDate.parse(expected2.getString("today"))))
        assertEquals(expected2.getString("grammar"), Prompt.grammar(home))
        assertEquals(expected.getString("grammar"), expected2.getString("grammar"))
    }
    @Test fun formats_differ_only_in_the_system_text() =
        assertEquals(expected.getString("prefix").replace(Prompt.SYSTEM1, Prompt.SYSTEM2), expected2.getString("prefix"))
    @Test fun format1_prompt_is_the_default() = assertEquals(expected.getString("prefix"), Prompt.prefix(home))

    @Test fun format_from_tag() {
        assertEquals(PromptFormat.V1, PromptFormat.of(null))
        assertEquals(PromptFormat.V1, PromptFormat.of("SmolLM2 fine-tune")) // a description that is not a galv tag
        assertEquals(PromptFormat.V1, PromptFormat.of("galv-format-1"))
        assertEquals(PromptFormat.V2, PromptFormat.of("galv-format-2"))
        assertEquals(PromptFormat.V2, PromptFormat.of(" galv-format-2\n"))
        for (bad in listOf("galv-format-3", "galv-format-", "galv-format-2b")) {
            val e = runCatching { PromptFormat.of(bad, "m.gguf") }.exceptionOrNull()
            assertTrue("$bad: $e", e is IllegalStateException && "Unknown prompt format '$bad' in m.gguf" in e.message!! &&
                "galv-format-1 and galv-format-2" in e.message!!)
        }
    }

    private fun parse2(s: String) = OutputParser.parse(s, home, "Q?", PromptFormat.V2)
    @Test fun format2_missing_values_give_ask_with_action() {
        assertEquals(MapResult.Ask("Q?", "water_plant", emptyMap(), listOf("plant")), parse2("water_plant|plant=?"))
        // values kept; missing in the action's declared order, whatever the order in the answer
        assertEquals(MapResult.Ask("Q?", "water_plant", mapOf("when" to "tomorrow"), listOf("plant", "litres")),
            parse2("water_plant|litres=?|when=tomorrow|plant=?"))
        assertEquals(MapResult.Ask("Q?", "water_plant", mapOf("plant" to "fern"), listOf("litres")), parse2(" water_plant|plant=fern|litres= ? "))
        assertEquals(MapResult.Ask("Q?", "set_light", emptyMap(), listOf("mode")), parse2("set_light|Mode=?"))
    }
    @Test fun format2_calls_none_and_bare_ask() {
        assertEquals(MapResult.Call("water_plant", mapOf("plant" to "fern", "litres" to "2")), parse2("water_plant|plant=fern|litres=2"))
        assertEquals(MapResult.Call("lock_door", emptyMap()), parse2("lock_door"))
        assertEquals(MapResult.None, parse2("none"))
        assertEquals(MapResult.Ask("Q?"), parse2("ask")) // bare: no action could be named
        // only a value that is exactly "?" marks a missing value
        assertEquals(MapResult.Call("add_note", mapOf("plant" to "fern", "note" to "why?")), parse2("add_note|plant=fern|note=why?"))
        // "?" on a key the action does not have is dropped (the grammar does not allow it; the parser does not rely on that)
        assertEquals(MapResult.Call("lock_door", emptyMap()), parse2("lock_door|code=?"))
    }
    @Test fun format2_malformed_is_none() {
        listOf("", "  ", "fly_me|x=?", "water_plant|plant=?|Plant=fern", "water_plant|plant", "water_plant|plant=", "water_plant|=?",
            "water_plant|plant=?\nnone", "ask please", "none|x=?", "ask|plant=?")
            .forEach { assertEquals("'$it'", MapResult.None, parse2(it)) }
    }
    @Test fun format1_reads_question_mark_as_a_plain_value() {
        // format-1 models never write "?"; if one did, it stays a value and the validator rejects it (text not in sentence)
        assertEquals(MapResult.Call("water_plant", mapOf("plant" to "?")), parse("water_plant|plant=?"))
        assertEquals(MapResult.Ask("Q?"), parse("ask"))
    }

    @Test fun mapper_uses_the_format_of_the_model_file() {
        val e = FakeEngine(mapOf("water the plant" to "water_plant|plant=?|litres=?")).apply { tag = "galv-format-2" }
        val m = mapper(e)
        assertEquals(MapResult.Ask("Please say the whole command", "water_plant", emptyMap(), listOf("plant", "litres")), m.map("water the plant", home, today))
        assertEquals(PromptFormat.V2, m.format)
        assertEquals(expected2.getString("prefix"), e.prefix)
        assertEquals(0, e.tagReadAt); assertEquals("load /m/base.gguf", e.calls[0]) // the tag is read before the model loads
    }
    @Test fun untagged_model_keeps_format_1() {
        val e = FakeEngine(mapOf("water the plant" to "ask", "water the fern" to "water_plant|plant=?")); val m = mapper(e)
        assertEquals(MapResult.Ask("Please say the whole command"), m.map("water the plant", home, today))
        assertEquals(MapResult.Call("water_plant", mapOf("plant" to "?")), m.map("water the fern", home, today))
        assertEquals(PromptFormat.V1, m.format)
        assertEquals(expected.getString("prefix"), e.prefix)
    }
    @Test fun unknown_format_fails_before_loading() {
        val e = FakeEngine().apply { tag = "galv-format-9" }; val m = mapper(e)
        assertEquals(MapResult.None, m.map("lock the door", home, today))
        val s = m.state
        assertTrue("$s", s is SlmState.Failed && "Unknown prompt format 'galv-format-9' in /m/base.gguf" in s.error.message!!)
        assertFalse(e.calls.any { it.startsWith("load") }); assertNull(m.format)
        // the same through prepare(): Failed with the message, no load
        val m2 = mapper(FakeEngine().apply { tag = "galv-format-9" })
        m2.prepare(home); until { m2.state is SlmState.Failed }
        assertTrue("Unknown prompt format" in (m2.state as SlmState.Failed).error.message!!)
    }
    @Test fun another_model_file_reads_its_format_again() {
        val e = FakeEngine(mapOf("water the plant" to "water_plant|plant=?")); val m = mapper(e)
        m.map("water the plant", home, today); assertEquals(PromptFormat.V1, m.format)
        e.tag = "galv-format-2"; m.configure(m.config.copy(modelPath = "/m/base2.gguf"))
        assertNull(m.format)
        assertEquals(MapResult.Ask("Please say the whole command", "water_plant", emptyMap(), listOf("plant")), m.map("water the plant", home, today))
        assertEquals(PromptFormat.V2, m.format)
        assertTrue(m.isWarm(home))
    }
    @Test fun format2_ask_through_core_validator() {
        // values the model kept are checked like a call's: a value not in the sentence is dropped and asked for as well
        val e = FakeEngine(mapOf("water the fern" to "water_plant|plant=fern|litres=?", "water the plant" to "water_plant|plant=rose|litres=?",
            "water it" to "ask")).apply { tag = "galv-format-2" }
        val g = Galvanizer(reg, mapper(e)) { today }
        assertEquals(MapResult.Ask("Missing: litres. Try: 2", "water_plant", mapOf("plant" to "fern"), listOf("litres")), g.propose("water the fern", "home"))
        assertEquals(MapResult.Ask("Missing: plant, litres. Try: <plant> 2", "water_plant", emptyMap(), listOf("plant", "litres")), g.propose("water the plant", "home"))
        assertEquals(MapResult.Ask("Please say the whole command"), g.propose("water it", "home"))
    }

    // ---- GGUF tag reader ----
    private fun gguf(vararg kv: Pair<String, Any>): ByteArray {
        val b = java.io.ByteArrayOutputStream()
        fun le(n: Int) = java.nio.ByteBuffer.allocate(n).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun u32(x: Int) = b.write(le(4).putInt(x).array())
        fun u64(x: Long) = b.write(le(8).putLong(x).array())
        fun str(s: String) { val a = s.toByteArray(); u64(a.size.toLong()); b.write(a) }
        b.write("GGUF".toByteArray()); u32(3); u64(0); u64(kv.size.toLong())
        for ((k, v) in kv) {
            str(k)
            when (v) {
                is String -> { u32(8); str(v) }
                is Int -> { u32(4); u32(v) }
                is FloatArray -> { u32(9); u32(6); u64(v.size.toLong()); v.forEach { u32(java.lang.Float.floatToIntBits(it)) } }
                is List<*> -> { u32(9); u32(8); u64(v.size.toLong()); v.forEach { str(it as String) } }
                else -> error("$v")
            }
        }
        return b.toByteArray()
    }
    @Test fun gguf_reads_the_tag_after_other_keys() {
        val bytes = gguf("general.architecture" to "llama", "llama.block_count" to 30, "tokenizer.ggml.tokens" to listOf("a", "bb", "ccc"),
            "tokenizer.ggml.scores" to floatArrayOf(1f, 2f, 3f), "general.description" to "galv-format-2", "general.name" to "x")
        assertEquals("galv-format-2", Gguf.read(bytes.inputStream(), Gguf.DESCRIPTION))
        assertNull(Gguf.read(gguf("general.architecture" to "llama").inputStream(), Gguf.DESCRIPTION))
        assertTrue(runCatching { Gguf.read("GGML0000".toByteArray().inputStream(), "x") }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { Gguf.read(bytes.copyOf(40).inputStream(), Gguf.DESCRIPTION) }.exceptionOrNull() is java.io.EOFException)
    }
    /** The real model files, when present next to the repo (skipped otherwise). */
    @Test fun gguf_real_model_files_if_present() {
        val new = java.io.File("../../GalvanizerModels/generic100v2/gguf/smollm2-135m-generic100v2-q4_0.gguf")
        val old = java.io.File("../../GalvanizerKaggle/generic100v2/models/smollm2-135m-generic100-q4_0.gguf")
        org.junit.Assume.assumeTrue(new.exists() && old.exists())
        assertEquals(PromptFormat.V2, PromptFormat.of(Gguf.string(new.path)))
        assertEquals(PromptFormat.V1, PromptFormat.of(Gguf.string(old.path)))
        assertNull(Gguf.string(old.path))
    }

    // ---- core 0.5.0 types: shown to the model as plain text (no retraining); the validator parses them ----
    @Test fun time_date_time_and_duration_are_text_in_the_prompt() {
        val r = galvanizer {
            screens("s")
            action("snooze_email", "Snooze an email") { text("email"); dateTime("until"); handler {} }
            action("set_dose_time", "Set the dose time") { time("time"); handler {} }
            action("log_walk", "Log a walk") { duration("length", required = false); handler {} }
        }
        assertEquals(listOf("snooze_email(email: text, until: text) : Snooze an email", "set_dose_time(time: text) : Set the dose time",
            "log_walk(length?: text) : Log a walk"), r.actions.map { Prompt.line(it) })
    }

    @Test fun examples_are_never_in_the_prompt() {
        val r = galvanizer {
            screens("s")
            action("water_plant", "Water a plant") { text("name"); examples("water the plant basil at 7pm", "water fern"); handler {} }
        }
        for (f in PromptFormat.values()) {
            val p = Prompt.prefix(r.available("s"), f) + Prompt.grammar(r.available("s"))
            assertFalse(f.name, p.contains("basil") || p.contains("water fern"))
        }
    }
    /** Core 0.6.1: "key=?" for every param type, through the parser (V1 and V2) and the validator: an Ask, never a crash. */
    @Test fun question_mark_for_every_type_through_parser_and_validator() {
        val reg = `in`.gauthama.galvanizer.core.galvanizer {
            screens("main")
            items("plant") { listOf("fern") }
            action("every_type", "One param of every type") {
                text("t"); number("n"); choice("c", "red", "blue"); item("i", "plant"); date("d"); time("tm"); dateTime("dt"); duration("du"); handler {}
            }
        }
        val acts = reg.actions
        val today = java.time.LocalDate.parse("2026-11-30")
        for (k in listOf("t", "n", "c", "i", "d", "tm", "dt", "du")) for (f in listOf(PromptFormat.V1, PromptFormat.V2)) {
            val parsed = OutputParser.parse("every_type|$k=?", acts, "Q?", f)
            val r = runCatching { `in`.gauthama.galvanizer.core.Validator.validate(parsed, "do the thing", acts, today, now = java.time.LocalTime.NOON) }
                .getOrElse { throw AssertionError("$f $k=? threw $it") }
            assertTrue("$f $k=?: $r", r is MapResult.Ask && k in (r as MapResult.Ask).missing)
        }
    }
}
