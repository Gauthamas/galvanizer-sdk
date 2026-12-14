package `in`.gauthama.galvanizer.core

import java.time.LocalDate

/** What a mapper proposes, and (after the validator) what the bar shows. */
sealed interface MapResult {
    /** [values]: param name -> value as text. After validation: dates ISO (yyyy-mm-dd), times HH:mm, date-times
     *  yyyy-mm-ddTHH:mm, durations whole seconds, numbers canonical, choices one option. */
    data class Call(val action: String, val values: Map<String, String>) : MapResult
    /** [candidates]: action names to choose from. [reason]: why the mapper is unsure, shown to the user (e.g. a time limit);
     *  an Unsure with a reason survives the validator even with no candidates left. */
    data class Unsure(val candidates: List<String>, val reason: String? = null) : MapResult
    object None : MapResult { override fun toString() = "None" }
    /**
     * A detail is missing. With [action] (from the validator): [values] found so far and the ordered [missing] required
     * params, to be filled by one answer (Validator.fill). Without [action] (the model's bare "ask"): nothing is kept.
     * [options]: per missing param, the readings the answer may pick from ("7:30" -> 07:30 or 19:30: "evening" picks the
     * second; "10/12" -> two dates: "december" picks one).
     * [partial]: per missing date-time param, the part the sentence already gave: a date ("2026-12-04") when the time is
     * asked, a time ("09:00") when the date is asked. The answer fills only the other part (Validator.fill).
     * [followUp]: this is the one follow-up question of an answer (Validator.answer); its answer cannot ask again.
     */
    data class Ask(
        val question: String, val action: String? = null, val values: Map<String, String> = emptyMap(), val missing: List<String> = emptyList(),
        val options: Map<String, List<String>> = emptyMap(), val partial: Map<String, String> = emptyMap(),
        val followUp: Boolean = false,
    ) : MapResult
}

/** Maps a sentence to one of [actions] (only those available on the current screen). Blocking: call it off the main thread. */
interface Mapper {
    fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult
}
