package `in`.gauthama.galvanizer.slm

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.ParamType
import java.time.LocalDate

/**
 * Prompt format of a model file, from its GGUF `general.description` tag (scripts/export_gguf.sh writes it).
 * - [V1]: no tag, or a description that is not a galv tag (the 100-app base and older): SYSTEM1, bare "ask".
 * - [V2]: "galv-format-2" (generic100v2 and later): SYSTEM2; a missing required value is written `key=?` after the action.
 * Any other "galv-format-N" is a model this SDK cannot drive: [of] throws.
 */
enum class PromptFormat(val tag: String, val system: String) {
    V1("galv-format-1", Prompt.SYSTEM1),
    V2("galv-format-2", Prompt.SYSTEM2);

    companion object {
        const val PREFIX = "galv-format-"
        /** [tag]: the model's general.description (null if absent); [source] names the file in the error. */
        fun of(tag: String?, source: String = "the model"): PromptFormat {
            val t = tag?.trim()
            if (t == null || !t.startsWith(PREFIX)) return V1
            return entries.firstOrNull { it.tag == t } ?: throw IllegalStateException(
                "Unknown prompt format '$t' in $source: this SDK reads ${entries.joinToString(" and ") { it.tag }}. " +
                    "Use a model made for this SDK version, or update the SDK.")
        }
    }
}

/**
 * The prompt of the 100-app base (format 1) and of generic100v2 (format 2), character for character, as the model
 * was trained and evaluated with. The training and evaluation scripts are not part of this repository.
 * The frozen copies in the tests (expected_prompt.json, expected_prompt2.json) were written by those scripts.
 * The two formats differ only in the SYSTEM text; the action lines, suffix and grammar are the same.
 * Core types map to the training type strings: Text "text", Number "number", Date "date", Choice "one of a/b/c",
 * Item(kind) "existing <kind>" (training "item:<kind>").
 */
object Prompt {
    const val SYSTEM1 = "Turn the user's sentence into one call from ACTIONS. Reply with one line: name|param=value|param=value, values " +
        "copied from the sentence; leave out a param that was not said. Reply none if no action fits. " +
        "Reply ask if a required value is missing or the request is unclear.\nACTIONS:\n"
    const val SYSTEM2 = "Turn the user's sentence into one call from ACTIONS. Reply with one line: name|param=value|param=value, values " +
        "copied from the sentence; leave out an optional param that was not said. If the action is clear but a required " +
        "param was not said, write param=? for it. Reply none if no action fits or the user says not to do it. " +
        "Reply ask only if the user wants something done but no action can be identified.\nACTIONS:\n"
    /** Format 1, kept for callers of the 0.3 API. */
    const val SYSTEM = SYSTEM1
    private val WEEK = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun type(t: ParamType): String = when (t) {
        ParamType.Text -> "text"
        ParamType.Number -> "number"
        ParamType.Date -> "date"
        ParamType.Time, ParamType.DateTime, ParamType.Duration -> "text" // shown as text: no retraining; the validator parses them
        is ParamType.Choice -> "one of " + t.options.joinToString("/")
        is ParamType.Item -> "existing " + t.kind
    }

    fun line(a: ActionSpec): String =
        a.name + "(" + a.params.joinToString(", ") { it.name + (if (it.required) "" else "?") + ": " + type(it.type) } + ") : " + a.description

    /** Cached per screen (per list of available actions). */
    fun prefix(actions: List<ActionSpec>, format: PromptFormat = PromptFormat.V1): String =
        "<|im_start|>system\n" + format.system + actions.joinToString("\n") { line(it) } + "<|im_end|>\n<|im_start|>user\n"

    fun suffix(sentence: String, today: LocalDate): String =
        "Today: $today, ${WEEK[today.dayOfWeek.value - 1]}\n" + sentence.replace("\n", " ") + "<|im_end|>\n<|im_start|>assistant\n"

    /** GBNF as the model was evaluated with: none | ask | name("|" key "=" value)*, keys limited to that action's params.
     *  The value class holds a raw newline, as the evaluation grammar does. The same for both formats: a format-2 "?" value
     *  is already in the value class (any characters but '|' and a newline), so the grammar the model was evaluated with is kept unchanged. */
    fun grammar(actions: List<ActionSpec>): String = buildString {
        append("root ::= \"none\" | \"ask\"")
        actions.indices.forEach { append(" | a$it") }
        append('\n')
        actions.forEachIndexed { i, a ->
            append("a$i ::= \"${a.name}\"")
            if (a.params.isNotEmpty()) append(" (\"|\" k$i \"=\" v)*\nk$i ::= " + a.params.joinToString(" | ") { "\"${it.name}\"" })
            append('\n')
        }
        append("v ::= [^|\n]+\n")
    }
}

/**
 * Model output -> MapResult. Both formats: `none` -> None, `ask` -> Ask([askQuestion]) with no action (nothing kept),
 * `action|key=value|...` -> Call. Format 2 only: `action|key=value|key=?` -> Ask(action, the values found, the `?` keys
 * in the action's declared order); `?` on a key the action does not have is dropped. Format 1 keeps the old reading (a
 * `?` is just a value, which the validator rejects). Anything malformed -> None: empty, an action not offered, a part
 * without '=', an empty key or value, a repeated key, or more than one line. Values are only parsed here; the core
 * Validator checks them (an Ask with an action included).
 */
object OutputParser {
    const val MISSING = "?"

    fun parse(output: String, actions: List<ActionSpec>, askQuestion: String, format: PromptFormat = PromptFormat.V1): MapResult {
        val s = output.trim()
        if (s.isEmpty() || '\n' in s) return MapResult.None
        if (s == "none") return MapResult.None
        if (s == "ask") return MapResult.Ask(askQuestion)
        val parts = s.split('|')
        val action = actions.firstOrNull { it.name == parts[0].trim() } ?: return MapResult.None
        val values = LinkedHashMap<String, String>()
        for (p in parts.drop(1)) {
            val i = p.indexOf('=')
            if (i < 0) return MapResult.None
            val k = p.substring(0, i).trim(); val v = p.substring(i + 1).trim()
            if (k.isEmpty() || v.isEmpty() || values.keys.any { it.equals(k, ignoreCase = true) }) return MapResult.None
            values[k] = v
        }
        if (format == PromptFormat.V1) return MapResult.Call(action.name, values)
        val marked = values.filterValues { it == MISSING }.keys.map { it.lowercase() }.toSet()
        if (marked.isEmpty()) return MapResult.Call(action.name, values)
        val missing = action.params.map { it.name }.filter { it.lowercase() in marked }
        val found = LinkedHashMap(values.filterValues { it != MISSING })
        return if (missing.isEmpty()) MapResult.Call(action.name, found) else MapResult.Ask(askQuestion, action.name, found, missing)
    }
}
