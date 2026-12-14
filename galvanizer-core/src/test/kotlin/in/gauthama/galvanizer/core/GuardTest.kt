package `in`.gauthama.galvanizer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class GuardTest {
    private val g = NegationGuard()
    private fun blocked(vararg s: String) = s.forEach { assertTrue("should block: '$it'", g.blocks(it)) }
    private fun passes(vararg s: String) = s.forEach { assertFalse("should not block: '$it' (${g.match(it)})", g.blocks(it)) }

    // ---- every pattern ----
    @Test fun negation_words_and_their_short_forms() = blocked(
        "do not delete the fern", "please don't remove luna", "dont lock the car", "never mind the climate",
        "not the fern", "no need to honk", "max was not fed yet", "max wasn't fed yet", "max wasnt fed",
        "i have not started dune", "i haven't started dune", "i havent started dune", "i did not take the metformin",
        "i didn't take it", "i didnt take it", "i will not need the hotel", "i won't need the hotel", "i wont need it",
        "i no longer need the reminder", "hold off on starting the climate", "Hold off, please")
    @Test fun keep_and_leave() = blocked(
        "keep it as it is", "keep my seat as is", "keep the receipts album visible", "keep the chocolate cake recipe saved",
        "keep my window seat preference", "leave it alone", "leave the sam message as it is", "leave the plan as is")
    @Test fun skip_an_ing_verb_this_time() = blocked("skip sharing my eta this time", "skip logging the walk this time")
    @Test fun case_and_typographic_apostrophe() = blocked("DON'T LOCK IT", "don’t lock it", "I haven‘t started")

    // ---- commands that use the same words and must not be blocked ----
    @Test fun commands_with_the_same_words_pass() = passes(
        "add a note about the fern", "notify tom", "nothing", "save the chocolate cake recipe", "set my seat preference to window",
        "skip the dose of metformin", "uh skip the ibuprofen dose this time", "skip this song", "skip the walk this time",
        "hold the door", "keep track of my walk", "keep going to the gym", "keep a log of my mood", "book a hotel this time next week",
        "leave a note for sam", "leave work at 5", "nevermind is a band, play it", "knot the rope", "show my nearest charger")

    // ---- configuration ----
    @Test fun off_and_extended() {
        assertFalse(NegationGuard.OFF.blocks("don't lock the car"))
        assertNull(NegationGuard.OFF.check("don't lock the car"))
        val mine = NegationGuard().plus(Regex("\\bforget it\\b"))
        assertTrue(mine.blocks("forget it, lock the car")); assertTrue(mine.blocks("don't lock the car"))
        assertFalse(NegationGuard().blocks("forget it, lock the car"))
        assertFalse(NegationGuard(enabled = false, extraPatterns = listOf(Regex("lock"))).blocks("lock the car")) // off is off
        assertEquals(MapResult.Unsure(emptyList(), "Please say what you want to do"), NegationGuard().check("don't lock the car"))
    }

    @Test fun known_false_block_is_documented() =
        assertTrue(g.blocks("bin the pancakes recipe, never making those again")) // see README: the command gets the reason

    // ---- in the facade: before the mapper ----
    private val reg = galvanizer { screens("car"); action("lock_car", "Lock the car") { handler {} } }
    private class Counting(val r: MapResult) : Mapper {
        var calls = 0
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult { calls++; return r }
    }
    @Test fun facade_checks_before_the_mapper() {
        val m = Counting(MapResult.Call("lock_car", emptyMap()))
        assertEquals(MapResult.Unsure(emptyList(), NegationGuard.REASON), Galvanizer(reg, m).propose("don't lock the car", "car"))
        assertEquals(0, m.calls)
        assertEquals(MapResult.Call("lock_car", emptyMap()), Galvanizer(reg, m).propose("lock the car", "car"))
        assertEquals(MapResult.Call("lock_car", emptyMap()), Galvanizer(reg, m, NegationGuard.OFF).propose("don't lock the car", "car"))
        assertEquals(2, m.calls)
    }

    // ---- no dev phrase (all direct commands) is blocked; the dev set stays outside the repo, skipped when absent ----
    @Test fun none_of_the_560_dev_phrases_is_blocked() {
        val dir = File("../../GalvanizerHeldout/retrain4/sets/dev")
        assumeTrue(dir.isDirectory)
        val text = Regex("\"text\": \"((?:[^\"\\\\]|\\\\.)*)\"")
        val phrases = dir.listFiles { f -> f.name.endsWith(".json") }!!.flatMap { f -> text.findAll(f.readText()).map { unescape(it.groupValues[1]) }.toList() }
        assertEquals(560, phrases.size)
        assertEquals(emptyList<String>(), phrases.filter { g.blocks(it) })
    }
    private fun unescape(s: String) = Regex("\\\\(u[0-9a-fA-F]{4}|.)").replace(s) { m ->
        val e = m.groupValues[1]; if (e.length == 5) e.substring(1).toInt(16).toChar().toString() else when (e) { "n" -> "\n"; "t" -> "\t"; else -> e }
    }

    // ---- confirm() marker ----
    private val creg = galvanizer {
        screens("car")
        action("lock_car", "Lock the car") { confirm(); handler { ran += "lock" } }
        action("honk", "Honk") { handler { ran += "honk" } }
        action("sell_car", "Sell the car") { destructive(); handler { ran += "sell" } }
    }
    private val ran = ArrayList<String>()
    @Test fun confirm_marker_needs_confirm_like_destructive() {
        val lock = creg.action("lock_car")!!; val honk = creg.action("honk")!!; val sell = creg.action("sell_car")!!
        assertTrue(lock.confirm && lock.needsConfirm && !lock.destructive)
        assertFalse(honk.needsConfirm); assertTrue(sell.needsConfirm && !sell.confirm)
        val ex = Executor(creg)
        assertEquals(ExecResult.NeedsConfirm, ex.execute(MapResult.Call("lock_car", emptyMap()), "car"))
        assertEquals(emptyList<String>(), ran)
        assertTrue(ex.execute(MapResult.Call("lock_car", emptyMap()), "car", confirmed = true) is ExecResult.Done)
        assertTrue(ex.execute(MapResult.Call("honk", emptyMap()), "car") is ExecResult.Done)
        assertEquals(listOf("lock", "honk"), ran)
    }
}
