package `in`.gauthama.galvanizer.slm

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.galvanizer
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * EXPERIMENT (report only, not in the mapper). Held-out phrases whose answer is ask: where the model gives a bare
 * "ask", a second pass with the same prompt and a grammar that allows one action name only. Is the chosen action the
 * intended one (labels fixed before the run, ask_labels.json), and what does the second pass cost?
 * The engine has no grammar swap, so the second pass re-prefills the prompt prefix: its time is reported with and
 * without that prefix prefill (without = what a grammar swap on the cached prefix would cost).
 * Files in the test app's external files dir: base.gguf, heldout/<app>.json, ask_labels.json. Logs tag GalvEXP.
 */
@RunWith(AndroidJUnit4::class)
class AskSecondPassExperiment {
    private fun actions(app: JSONObject): List<ActionSpec> = galvanizer {
        screens("main")
        app.optJSONObject("items")?.let { it -> it.keys().forEach { k -> val a = it.getJSONArray(k); val l = (0 until a.length()).map(a::getString); items(k) { l } } }
        val acts = app.getJSONArray("actions")
        for (i in 0 until acts.length()) {
            val a = acts.getJSONObject(i)
            action(a.getString("name"), a.getString("description")) {
                val ps = a.getJSONArray("params")
                for (j in 0 until ps.length()) {
                    val p = ps.getJSONObject(j); val n = p.getString("name"); val req = p.optBoolean("required", true); val t = p.getString("type")
                    when {
                        t == "text" -> text(n, req); t == "number" -> number(n, req); t == "date" -> date(n, req)
                        t.startsWith("choice:") -> choice(n, *t.removePrefix("choice:").split('/').toTypedArray(), required = req)
                        t.startsWith("item:") -> item(n, t.removePrefix("item:"), req)
                        else -> error("type $t")
                    }
                }
                handler {}
            }
        }
    }.available("main")

    private fun namesGrammar(actions: List<ActionSpec>) = "root ::= " + actions.joinToString(" | ") { "\"${it.name}\"" } + "\n"

    @Suppress("DEPRECATION")
    @Test fun bare_ask_second_pass() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = ctx.getExternalFilesDir(null)!!
        val labels = File(dir, "ask_labels.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) }
        assumeTrue(File(dir, "base.gguf").exists() && labels != null)
        val e = LlamaEngine()
        e.load(File(dir, "base.gguf").path, 4, 2048)
        fun line(s: String) = Log.i("GalvEXP", "|$s")
        line("| id | phrase | first pass raw | second pass | intended | right | 2nd pass ms (with prefix re-prefill) | prefix ms | 2nd pass ms without prefix |")
        var bare = 0; var right = 0; var total = 0
        val extra = ArrayList<Double>(); val extraNoPrefix = ArrayList<Double>(); val firstPass = ArrayList<Double>()
        File(dir, "heldout").listFiles()!!.filter { it.name.endsWith(".json") }.sortedBy { it.name }.forEach { f ->
            val app = JSONObject(f.readText())
            val today = LocalDate.parse(app.getString("reference_date"))
            val acts = actions(app)
            val prefix = Prompt.prefix(acts)
            val ph = app.getJSONArray("phrases")
            for (i in 0 until ph.length()) {
                val p = ph.getJSONObject(i)
                if (p.getString("expected") != "ask") continue
                total++
                val suffix = Prompt.suffix(p.getString("text"), today)
                e.prefill(prefix, Prompt.grammar(acts)) // full grammar (not timed: same as the normal path's cached prefix)
                val t0 = System.nanoTime()
                val first = e.complete(suffix, 48)
                firstPass += (System.nanoTime() - t0) / 1e6
                if (first.text.trim() != "ask") { line("| ${p.getString("id")} | ${p.getString("text")} | ${first.text} | - | ${labels!!.optString(p.getString("id"))} | - | - | - | - |"); continue }
                bare++
                val t1 = System.nanoTime()
                val pre = e.prefill(prefix, namesGrammar(acts))
                val second = e.complete(suffix, 16)
                val ms = (System.nanoTime() - t1) / 1e6
                val want = labels!!.optString(p.getString("id"))
                val ok = second.text.trim() == want
                if (ok) right++
                extra += ms; extraNoPrefix += ms - pre.ms
                line("| ${p.getString("id")} | ${p.getString("text")} | ask | ${second.text} | $want | ${if (ok) "yes" else "no"} | ${"%.0f".format(ms)} | ${"%.0f".format(pre.ms)} | ${"%.0f".format(ms - pre.ms)} |")
            }
        }
        fun med(x: List<Double>) = x.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        line("")
        line("ask phrases $total; bare ask $bare; second pass right $right/$bare")
        line("median first pass ${"%.0f".format(med(firstPass))} ms; median second pass ${"%.0f".format(med(extra))} ms with prefix re-prefill, ${"%.0f".format(med(extraNoPrefix))} ms without")
        e.release()
    }
}
