package `in`.gauthama.galvanizer.core

import kotlin.random.Random

/**
 * The actions' example sentences ([ActionBuilder.examples]) for the user interface: shuffled once (one order per session,
 * not a new one on every use) and filtered to the actions of a screen. Never used by the mapper or the validator.
 */
class Hints(registry: Registry, random: Random = Random.Default) {
    /** Every (action name, example) of the registry, shuffled once. */
    val order: List<Pair<String, String>> = registry.actions.flatMap { a -> a.examples.map { a.name to it } }.shuffled(random)

    /** The examples of [actions], in the session's order. */
    fun examples(actions: List<ActionSpec>): List<String> {
        val names = actions.mapTo(HashSet()) { it.name }
        return order.filter { it.first in names }.map { it.second }
    }

    /**
     * Up to [n] examples from different actions for the Try: line: the actions whose name, description and examples
     * share the most words with [sentence] first; when none shares a word, the first ones of the session's order.
     */
    fun suggest(sentence: String, actions: List<ActionSpec>, n: Int = 2): List<String> {
        val said = words(sentence)
        val rank = order.withIndex().associate { (i, p) -> p to i }
        val scored = actions.filter { it.examples.isNotEmpty() }.map { a ->
            val known = words(a.name.replace('_', ' ') + " " + a.description + " " + a.examples.joinToString(" "))
            a to said.count { it in known }
        }
        val picked = scored.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<ActionSpec, Int>> { it.second }
            .thenBy { (a, _) -> a.examples.minOf { rank[a.name to it] ?: Int.MAX_VALUE } }).map { it.first }
            .ifEmpty { order.map { it.first }.distinct().mapNotNull { name -> actions.firstOrNull { it.name == name } } }
        return picked.take(n).map { a -> a.examples.minBy { rank[a.name to it] ?: Int.MAX_VALUE } }
    }

    private companion object {
        val STOP = setOf("the", "and", "for", "with", "this", "that", "please", "can", "you", "want", "would", "like", "some", "from", "into", "all")
        fun words(s: String): Set<String> =
            Regex("[a-z]+").findAll(s.lowercase()).map { it.value }.filter { it.length >= 3 && it !in STOP }.toSet()
    }
}
