package `in`.gauthama.galvanizer.slm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.gauthama.galvanizer.core.Galvanizer
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.core.Validator
import `in`.gauthama.galvanizer.core.galvanizer
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * Real model on the emulator. Files are pushed to the test app's external files dir (never in the APK or repo):
 * base.gguf (100-app base q4_0), adapter.gguf (optional runtime LoRA), app.json (held-out app, direct phrases),
 * merged.tsv (text TAB raw output of the merged app GGUF from the earlier evaluation), merged_same.tsv (merged GGUF
 * from the same training run as adapter.gguf). Writes m3_report.md there and to logcat (tag GalvM3).
 */
@RunWith(AndroidJUnit4::class)
class SlmDeviceTest {
    private val dir: File = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)!!

    data class Phrase(val id: String, val text: String, val expected: String, val params: Map<String, String>)
    data class Row(val raw: String, val result: MapResult, val ms: Double, val t: SlmTiming? = null)

    private fun norm(s: String?) = s?.lowercase()?.trim()?.replace(Regex("[^a-z0-9.\\- ]"), "")?.replace(Regex("\\s+"), " ")
    private fun full(p: Phrase, r: MapResult) = r is MapResult.Call && r.action == p.expected &&
        r.values.keys == p.params.keys && p.params.all { (k, v) -> norm(r.values[k]) == norm(v) }
    private fun rightAction(p: Phrase, raw: String) = raw.trim().substringBefore('|').trim() == p.expected
    private fun show(r: MapResult) = when (r) {
        is MapResult.Call -> r.action + r.values.entries.joinToString("") { "|${it.key}=${it.value}" }
        else -> r.toString()
    }

    private fun registry(app: JSONObject): Registry = galvanizer {
        screens("main")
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
                        else -> error("type $t not supported in M3")
                    }
                }
                handler {}
            }
        }
    }

    private fun run(m: SlmMapper, g: Galvanizer, phrases: List<Phrase>): List<Row> = phrases.map { p ->
        val r = g.propose(p.text, "main")
        val t = m.lastTiming!!
        Row(t.raw, r, t.totalMs, t)
    }

    @Suppress("DEPRECATION")
    @Test fun direct_commands() {
        // screen on for the whole run: a sleeping or throttled phone makes the timings meaningless
        val pm = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        val wl = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "galv:m3")
        wl.acquire(30 * 60 * 1000L)
        try { runAll() } finally { wl.release() }
    }

    private fun runAll() {
        val base = File(dir, "base.gguf"); val adapter = File(dir, "adapter.gguf")
        assumeTrue("push base.gguf and app.json to $dir", base.exists() && File(dir, "app.json").exists())
        val app = JSONObject(File(dir, "app.json").readText())
        val today = LocalDate.parse(app.getString("reference_date"))
        val reg = registry(app)
        val actions = reg.available("main")
        val phrases = app.getJSONArray("phrases").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { o ->
            val pa = o.optJSONObject("params")
            Phrase(o.getString("id"), o.getString("text"), o.getString("expected"), pa?.keys()?.asSequence()?.associateWith { pa.get(it).toString() } ?: emptyMap())
        }
        fun tsv(name: String) = File(dir, name).takeIf { it.exists() }?.readLines()?.filter { '\t' in it }
            ?.associate { it.substringBefore('\t') to it.substringAfter('\t') } ?: emptyMap()
        val merged = tsv("merged.tsv"); val same = tsv("merged_same.tsv")
        val log = StringBuilder()

        fun session(adapterPath: String?, cache: Boolean): Pair<List<Row>, SlmTiming?> {
            val m = SlmMapper(SlmConfig(base.path, adapterPath, idleReleaseMs = 0, prefixCache = cache, debug = true), log = { log.appendLine(it) })
            val g = Galvanizer(reg, m) { today }
            g.propose(phrases[0].text, "main") // load + prefix (+ warm-up)
            val first = m.lastTiming
            val rows = run(m, g, phrases)
            m.close()
            return rows to first
        }

        val (baseRows, baseFirst) = session(null, true)
        val (adRows, adFirst) = if (adapter.exists()) session(adapter.path, true) else (emptyList<Row>() to null)
        val (noCacheRows, _) = session(null, false)
        fun rows(m: Map<String, String>) = phrases.map { p ->
            val raw = m[p.text]
            if (raw == null) null else Row(raw, Validator.validate(OutputParser.parse(raw, actions, SlmConfig("").askQuestion), p.text, actions, today), 0.0)
        }
        val mergedRows = rows(merged); val sameRows = rows(same)

        fun med(xs: List<Double>) = xs.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        fun counts(rows: List<Row?>) = "full ${phrases.indices.count { rows.getOrNull(it)?.let { r -> full(phrases[it], r.result) } == true }}/${phrases.size}, " +
            "right action ${phrases.indices.count { rows.getOrNull(it)?.let { r -> rightAction(phrases[it], r.raw) } == true }}/${phrases.size}"
        val out = StringBuilder()
        out.appendLine("# M3 run on ${android.os.Build.MODEL} ${android.os.Build.SUPPORTED_ABIS[0]}: ${app.optString("app")} direct phrases (${phrases.size}), 100-app base q4_0, today $today\n")
        out.appendLine("| Run | Counts | Median ms per command |")
        out.appendLine("|---|---|---|")
        out.appendLine("| base | ${counts(baseRows)} | %.0f |".format(med(baseRows.map { it.ms })))
        if (adRows.isNotEmpty()) out.appendLine("| base + runtime adapter | ${counts(adRows)} | %.0f |".format(med(adRows.map { it.ms })))
        if (merged.isNotEmpty()) out.appendLine("| merged car GGUF, earlier eval (results100d) | ${counts(mergedRows)} | - |")
        if (same.isNotEmpty()) out.appendLine("| merged car GGUF, same training run as the runtime adapter | ${counts(sameRows)} | - |")
        out.appendLine("\n(merged rows: raw outputs from Kaggle, graded with the same parser + core validator)")
        out.appendLine()
        out.appendLine("| id | phrase | expected | base raw | base result | adapter raw | adapter result | merged (results100d) raw | result | adapter vs results100d | merged same-run raw | result | adapter vs same-run |")
        out.appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        phrases.forEachIndexed { i, p ->
            val b = baseRows[i]; val a = adRows.getOrNull(i); val mg = mergedRows[i]; val sm = sameRows[i]
            fun cell(r: Row?, ph: Phrase) = if (r == null) "-" to "-" else "`${r.raw}`" to (show(r.result) + if (full(ph, r.result)) " ✓" else " ✗")
            val (br, bv) = cell(b, p); val (ar, av) = cell(a, p); val (mr, mv) = cell(mg, p); val (sr, sv) = cell(sm, p)
            fun cmp(x: Row?) = if (a == null || x == null) "-" else if (a.raw.trim() == x.raw.trim()) "same" else "**differs**"
            val exp = p.expected + p.params.entries.joinToString("") { "|${it.key}=${it.value}" }
            out.appendLine("| ${p.id} | ${p.text} | $exp | $br | $bv | $ar | $av | $mr | $mv | ${cmp(mg)} | $sr | $sv | ${cmp(sm)} |")
        }
        out.appendLine()
        out.appendLine("## Timing (${android.os.Build.MODEL} ${android.os.Build.SUPPORTED_ABIS[0]}, 4 threads)\n")
        fun first(name: String, t: SlmTiming?) = t?.let { "| $name | %.0f | %d tok / %.0f ms | %d tok / %.0f ms | %d tok / %.0f ms |".format(
            it.load ?: 0.0, it.prefix?.tokens ?: 0, it.prefix?.ms ?: 0.0, it.suffix.tokens, it.suffix.ms, it.decode.tokens, it.decode.ms) }
        out.appendLine("First command (load, prefix prefill, suffix prefill, decode):\n")
        out.appendLine("| Run | Load ms | Prefix prefill | Suffix prefill | Decode |")
        out.appendLine("|---|---|---|---|---|")
        first("base", baseFirst)?.let { out.appendLine(it) }
        first("base + adapter", adFirst)?.let { out.appendLine(it) }
        out.appendLine()
        out.appendLine("Per-screen prompt cache, ${phrases.size} commands after the first (base):\n")
        out.appendLine("| | Median ms | Total ms | Median prefill ms (prefix + suffix) | Median decode ms |")
        out.appendLine("|---|---|---|---|---|")
        fun line(n: String, rs: List<Row>) = out.appendLine("| $n | %.0f | %.0f | %.0f | %.0f |".format(med(rs.map { it.ms }), rs.sumOf { it.ms },
            med(rs.map { (it.t!!.prefix?.ms ?: 0.0) + it.t.suffix.ms }), med(rs.map { it.t!!.decode.ms })))
        line("cache on", baseRows); line("cache off", noCacheRows)
        out.appendLine("\nSpeedup (median): %.1fx. Outputs identical with and without cache: %s".format(
            med(noCacheRows.map { it.ms }) / med(baseRows.map { it.ms }), baseRows.map { it.raw } == noCacheRows.map { it.raw }))
        out.appendLine("\n## Debug log\n\n```\n$log```")
        File(dir, "m3_report.md").writeText(out.toString())
        out.lines().forEach { android.util.Log.i("GalvM3", "|" + it) } // the shell cannot read the app's files on a non-root image
    }
}
