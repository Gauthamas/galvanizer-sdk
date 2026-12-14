package `in`.gauthama.galvanizer.core

/**
 * A check on the user's sentence before the mapper: a sentence that says not to do something, or to keep or leave
 * something as it is, never becomes a call. It gives Unsure with no candidates and [REASON]; the mapper does not run.
 *
 * Default patterns ([NEGATION], [KEEP]; from the report-only guard of the evaluation, tested on the dev set):
 * - negation: do not, don't/dont, never, not, no need, was not, wasn't/wasnt, have not, haven't/havent, did not,
 *   didn't/didnt, will not, won't/wont, no longer, hold off;
 * - keep / leave: keep ... as it is / as is / visible / saved / preference; leave ... alone / as it is / as is;
 *   skip <word>ing ... this time ("skip sharing my eta this time"; not "skip the dose this time", a real command).
 * Matching is on whole words, case-insensitive, with a typographic apostrophe read as '.
 *
 * Known false block: a command that also contains a negation word, e.g. "bin the pancakes recipe, never making those
 * again" (it gets the reason instead of running). Turn the guard off with [OFF], or extend it with [plus].
 */
class NegationGuard(val enabled: Boolean = true, val extraPatterns: List<Regex> = emptyList()) {
    val patterns: List<Regex> get() = if (enabled) DEFAULT_PATTERNS + extraPatterns else emptyList()

    /** The pattern that blocks [sentence], or null. */
    fun match(sentence: String): Regex? {
        if (!enabled) return null
        val s = sentence.lowercase().replace('’', '\'').replace('‘', '\'')
        return patterns.firstOrNull { it.containsMatchIn(s) }
    }

    fun blocks(sentence: String): Boolean = match(sentence) != null

    /** Unsure([REASON]) when [sentence] is blocked, else null (go on to the mapper). */
    fun check(sentence: String): MapResult.Unsure? = if (blocks(sentence)) MapResult.Unsure(emptyList(), REASON) else null

    /** This guard with more patterns (matched against the lowercased sentence). */
    fun plus(vararg patterns: Regex): NegationGuard = NegationGuard(enabled, extraPatterns + patterns)

    companion object {
        const val REASON = "Please say what you want to do"
        val NEGATION = Regex("\\b(do not|don'?t|never|not|no need|was not|wasn'?t|have not|haven'?t|did not|didn'?t|will not|won'?t|no longer|hold off)\\b")
        val KEEP = Regex("\\bkeep\\b.*\\b(as it is|as is|visible|saved|preference)\\b|\\bleave\\b.*\\b(alone|as it is|as is)\\b|\\bskip [a-z]+ing\\b.*\\bthis time\\b")
        val DEFAULT_PATTERNS: List<Regex> = listOf(NEGATION, KEEP)
        /** No check: every sentence goes to the mapper. */
        val OFF = NegationGuard(enabled = false)
    }
}
