package `in`.gauthama.galvanizer.sample

import `in`.gauthama.galvanizer.core.ActionSpec
import `in`.gauthama.galvanizer.core.MapResult
import `in`.gauthama.galvanizer.core.Mapper
import java.time.LocalDate

/**
 * Moved from src/debug (DebugMappers): a scripted mapper, so a test does not depend on what the model answers. Its
 * results still go through the real validator. The sample app no longer reads intent extras to choose it: a test must
 * attach the bar with it itself, as BusyBarTest does.
 */
object DebugMappers {
    /** sentence -> what a model would have proposed */
    val SCRIPT: Map<String, MapResult> = mapOf(
        "water the plant" to MapResult.Call("water_plant", emptyMap()),            // no name -> validator Ask with the action
        "water the fern" to MapResult.Call("water_plant", mapOf("name" to "fern")),
        "order a pizza" to MapResult.None,
        // the guided form on the "care" screen
        "plan care" to MapResult.Call("plan_care", emptyMap()),
        "plan to repot the basil on saturday at 10 am" to
            MapResult.Call("plan_care", mapOf("plant" to "basil", "task" to "repot", "day" to "saturday", "at" to "10 am")),
    )

    class Scripted : Mapper {
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        override fun map(sentence: String, actions: List<ActionSpec>, today: LocalDate): MapResult {
            seen += sentence
            return SCRIPT[sentence] ?: MapResult.None
        }
    }
}
