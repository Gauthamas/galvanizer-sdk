# galvanizer-android

The command bar driven by galvanizer-core and a mapper:

```kotlin
val mapper = SlmMapper(SlmConfig(modelPath)).also { it.bindToProcess() }
GalvanizerBar.attach(this, registry, mapper) { currentScreenId }
```

## Model files and prompt formats

The mapper reads the prompt format from the model file's GGUF tag (`general.description`) when it loads the model, and
uses the matching prompt and answer parser:

| Model file | Tag | Missing detail |
|---|---|---|
| 100-app base (and older) | none | bare `ask`; the validator finds what is missing |
| generic100v2 base | `galv-format-2` | `water_plant\|name=?`: the action, the values given, `?` for each missing value; a bare `ask` only when no action can be named |

So old and new model files both keep working; swap them with `SlmConfig.modelPath`. A file tagged with any other
`galv-format-N` fails to load with "Unknown prompt format …" (state Failed), before llama.cpp opens it. A per-app adapter
must be trained on the same base as the model file. The validator checks the values of an ask that names an action the
same way as a call's, and asks one question for every missing required value.

## Parameter types (core 0.7.2)

| DSL | Handler gets | Stored as | Read from |
|---|---|---|---|
| `text(name)` | `String` | as said | must appear in the sentence; words used by another value are removed (0.7.0) |
| `number(name)` | `Double` | canonical (`2.5`) | the sentence: digits, `1,000`, number words, `two and a half`, `a dozen`; the model's value picks one |
| `choice(name, ..., labels, aliases)` | `String` | one option | the model's value, matched to the options, labels and aliases; else an option phrase in the sentence |
| `item(name, kind)` | `String` | the item's name | the sentence, matched to the app's current items |
| `date(name, direction)` | `LocalDate` | `2026-12-04` | the sentence only |
| `time(name)` | `LocalTime` | `19:30` | the sentence only |
| `dateTime(name, direction)` | `LocalDateTime` | `2026-12-04T09:00` | the sentence only |
| `duration(name)` | `java.time.Duration` | seconds (`5400`) | the sentence only |

The model sees time, date-time and duration params as `text`, so no retraining is needed; for these the model's value
only picks which of the sentence's values was meant when there are several. Anything that cannot be used as said
becomes a question for that param, with the reason in brackets ("Missing: when (a past date is not allowed here)"),
even for an optional param; nothing is dropped silently.

- **Dates**: today, tomorrow, yesterday, in ten days, 3 days ago, dec 3, 3rd of december, the 15th, on the twelfth,
  friday, next/last friday, 2026-12-10. `direction` (default `Future`): `Future` allows today and later ("friday" = the
  next Friday; yesterday or last friday is asked: "a past date is not allowed here"); `Past` allows today and earlier
  ("friday" = the last Friday); `Nearest` allows both ("friday" = the nearer one). Words it cannot read (weekend, end of
  the month, christmas, next month, 2026-02-30) are asked.
- **Slashed dates** (10/12, 10/12/2026, 12-07, 10.12.2026): read in the device locale's order (en-US month first,
  most others day first; `Validator.validate(..., locale)`). If both parts are 12 or below the user is asked which
  ("10 December 2026 or 12 October 2026?"); a date valid only in the other order is asked too, never swapped. A plain
  date param given "friday 9 am" keeps the date; the preview shows the date used.
- **Times**: 19:00, 07:30, 7 pm, 7:30 pm, seven thirty pm, half past seven, quarter to six, 7 o'clock, at 7, noon,
  midnight. Without am/pm the half of the day comes from the sentence (morning; evening, afternoon, tonight, night);
  otherwise the user is asked "half past seven in the morning or the evening?" and may answer "evening".
  A time relative to now ("in an hour") is asked.
- **Date-times**: a date and a time ("friday 9 am", "tomorrow 18:00"). A date without a time is asked ("a time is
  needed"); a time without a date is today. With the clock (the controller passes `LocalTime.now()`), a time alone that
  has already passed today is asked ("09:00 has already passed today: tomorrow?", "yes" takes tomorrow), and "today at
  9 am" after 9 am is asked for another time. A `Past` or `Nearest` date-time is not checked against the clock.
- **Numbers** (0.6.1): read from the sentence, outside its dates, times and durations ("ninety" is 90 even if the model
  wrote 9). With several number params the model's value picks which; a value in neither place is asked. "for an hour"
  is a number only when the param's name or label names a unit (`minutes` gets 60); otherwise asked.
- **No date words** (0.6.1): a date param is never taken from the model alone; required is asked, optional is left
  empty (or its declared default).
- **Items** (0.7.0): the name is matched to the current items (case, plural and one typo in a word of 5+ letters are
  allowed; one word of a longer name is enough). A name that matches none is asked with every current item as options,
  even for an optional item, and a word shared by two items is asked with both; the app's items are never added to.
  An optional item the model left out is still read when the user said the kind next to it ("in the travel category",
  "in category work"). A model value inside a date, time or choice ("friday", "week") or inside the text value is
  ignored. The options are buttons in the bar ("Missing: category (no match for 'travel'; options: ...)").
- **Choices** (0.7.0): `choice("repeat", "never", "weekly", labels = mapOf("weekly" to "Every week"), aliases =
  mapOf("weekly" to listOf("each week")))`. The preview and the option buttons show the label; a label counts as an
  alias. When the model's value matches nothing, an option phrase said in the sentence is used; a value the user said
  that matches nothing is asked with the options (no fallback to the default). A value the model made up is ignored.
- **Text** (0.7.0): words of the sentence used by a date, time, item or choice are removed from a text value, with a
  connector left hanging ("stretch today at 9 am" gives title "stretch"); a text left empty is asked.
  0.7.1: a title word that is also an item or an option stays in the title unless the user marked it. An item counts
  inside the title only with its kind next to it ("in the work category"; "buy work shoes" keeps "work" and sets no
  category, also when the model shortened the title to "buy shoes"). An option counts inside the title only as a
  phrase of two or more words ("every week") or after the param's own word ("repeat daily"); "read the daily news"
  keeps its title and the default repeat.
- **No loose matches** (0.7.2): a choice value picks an option only when its other words are filler or the param's own
  word: "every other week" is not "Every week". For a choice whose labels share a lead word ("Every day", "Every
  week"), a phrase after that word or after the param's own word ("repeat") that does not start with an option exactly
  is asked with the options, whatever the model gave ("every two weeks", "repeat fortnightly"); "every week" and
  "repeat daily" still work. An option after "non", "not", "no", "other" and similar is asked ("non metric"). The words
  of such a phrase are never taken by an item or a title. An item value or answer with a word the item does not have
  asks or fails instead of picking ("old work" is not Work); one word of a longer name is still enough.
- **Answers** (0.7.1): a typed answer that is exactly one of the question's options (name, label or alias, any case)
  skips the negation guard, so "never" answers the repeat question; any other answer meets the guard as before.
- **requires** (0.7.0): `requires("repeat", "due")`: when the user gives the dependent value (other than its default)
  and the needed one is missing, the needed one is asked ("Missing: due date and time (needed for the repeat)").
  `Galvanizer.check` warns about a requires whose dependent is required, whose needed param is already required, or
  that forms a cycle, and about a choice phrase that names two options.
- **Durations**: 30 minutes, 30 min, an hour, half an hour, an hour and a half, 1.5 hours, two hours, 1h30, 90 seconds,
  2 hours 15 minutes. Stored in whole seconds; the preview shows "1 h 30 min". "1:30" and "a few minutes" are asked.

## Answering a question (core 0.6.1)

A pending question takes one answer, read by `Validator.answer`. For a date-time the answer fills only the missing part
and keeps what the first sentence gave: "add a task pay rent on friday" asks for the time, and "at 9 am" gives Friday
09:00. A time-only answer keeps the date, a date-only answer keeps the time, an answer with both replaces both. If the
answer itself needs one more choice (no am/pm: "8"; or a time that has passed), it is asked once more, and that
follow-up's answer cannot ask again. An answer that fills nothing drops the command, as before. Other types have no
parts: their answer is read whole.

## Guided mode (core 0.8.0)

For an action with many values. Declare it explicitly with `guided()`; the bar never switches on its own. Every
optional param of a guided action declares a default: `default = "..."`, or `none = "No note"` when "nothing set" is
the default (the handler then sees no value, as for any optional param).

```kotlin
action("plan_care", "Plan care for a plant") {
    guided()
    item("plant", "plant", label = "which plant")
    choice("task", "water", "repot", "prune", label = "care task")
    date("day"); time("at", label = "time")
    text("note", required = false, none = "No note")
    handler { v -> /* build the object from v */ }
}
```

- The first sentence goes through the guard, the model and the validator as usual. Every value it gives is kept, and
  only the missing required values are asked, one card at a time, in declaration order ("Day (3 of 4)"). A value that
  a given dependent needs (`requires`) is asked too. No model call after the first sentence: each answer is read by its
  field's type (`Validator.field`). A first sentence with every required value goes straight to the summary, and
  Confirm gives the same call as the action without `guided()`.
- Choices and items show one button per option (the list scrolls); typing an option works too and skips the guard.
  Free text is taken exactly as typed. Any other answer the guard blocks counts as no value.
- Controls: Back, Skip (optional fields only), Done (when every required value is set), Cancel, fixed below the
  options. Typed control words count only as the whole answer ("back", "skip", "done", "cancel", "change day"); in
  quotes they are plain text. An answer that cannot be read is asked again twice, then an optional field keeps its
  default and a required one cancels the session.
- Optional fields are not asked: the summary lists every field with its value or default; tap a line to change it.
  Confirm runs the handler; it is always asked in guided mode.
- The session ends on Cancel, collapse, a screen change, or 90 s without input (`guidedTimeoutMs`; every keystroke
  and tap resets it). It survives rotation (kept in memory); after a process death the card says the form was closed.
- Voice: a spoken answer always waits in the field for review, whatever `voiceReview` says; the question and its
  buttons stay on the card. While a question with options waits, the recognizer is asked for 3 transcripts and the
  first that names an option is used (else the first); every other time it is asked for 1, as before.
- TalkBack: each question is said once with its progress ("Care task, 2 of 4, 10 options"; a re-ask with its reason
  first); drawing the same card again says nothing. The summary is said once; each line reads "Day: Fri 11 Dec" with
  "double tap to change".
- `Galvanizer.checkAll` gives findings with a severity. A non-guided action with 3 to 5 required values (required
  params plus `requires` edges) gets a NOTE, 6 or more an ERROR. In a guided action an optional param without a
  default is an ERROR. `attach` throws on an ERROR in debug builds and logs it in release.
- Not supported: wizards where a page commits to the app or a server before the next one; dependent options (planned).

## Hints (core 0.6.0)

Give each action a few sample sentences; they are for the bar only and are never sent to the model:

```kotlin
action("water_plant", "Mark a plant as watered") { item("name", "plant"); examples("water the plant basil at 7pm", "water fern"); handler { ... } }
```

- **Rotating hint**: the empty input shows one example at a time as its hint, changing every 4 s. The order is shuffled
  once per session and limited to the current screen's actions. It keeps changing while the input is empty, with or
  without focus; it stops while the input has text or the bar is busy, and keeps the example it shows. While a question waits for its answer
  ("Missing: ...") the input's hint is "Reply what is asked for" (`GalvanizerBar.ASK_HINT`), not an example; this
  also applies with the rotating hint turned off.
  An example wider than the input scrolls through once (after 1 s, at 60 dp/s), stays at its end for 1 s, and the next
  example follows straight away; the rotation waits for the scroll. With animations off it does not scroll.
- **Help** ("?" at the end of the input, 48 dp, described as "Example commands"): one button per example of the
  screen's actions, grouped by action, and the name and description for an action without examples. Tapping an example
  puts exactly that sentence in the input; nothing runs. Tapping "?" again closes the list.
- **Try: line**: "No matching action on this screen" and an Unsure without candidates (e.g. "Took too long") get a
  second line, `Try: "add a rose" or "water fern"`: examples of the screen's actions that share the most words with what
  was typed, otherwise the first ones of the session's order.
- **Accessibility**: the input gets one fixed description, "Type a command, for example <first example>", which is not
  updated when the hint changes, so TalkBack does not read every change. The hint fades in over 250 ms, and does not
  fade when animations are turned off.
- `Galvanizer.check(registry)` returns a warning for each action without examples; `GalvanizerBar.attach` logs them
  (tag Galvanizer). An empty or blank example, or one with no letters, fails when the registry is built.

```kotlin
GalvanizerBar.attach(this, registry, mapper, hints = HintOptions(intervalMs = 6_000, tryLine = false)) { screen }
GalvanizerBar.attach(this, registry, mapper, hints = HintOptions.OFF) { screen } // no hint, help or Try: line
handle.hints?.enabled = false                                                     // stop the rotating hint at run time
```

## Long commands in the field

Typed or dictated text wraps from one line to two (`GalvanizerBar.INPUT_LINES`), then scrolls inside the field with the
cursor kept in view; the panel grows with it. The keyboard keeps its Send key (plain text, no new line). An empty
field stays one line, so the rotating hint, its scrolling and the question's hint look as before. While the card shows
buttons (a preview, a question with options), the field stays one line so it never pushes them off the screen.

## Voice input

The app declares RECORD_AUDIO to turn the mic on; the permission is asked on the first tap. The bar uses the on-device
recognizer when Android 12+ has one, otherwise the phone's speech service (often Google's, which may go online). Partial
words show in the field while speaking; the final text is sent like a typed command. With
`GalvanizerBar.attach(..., voiceReview = true)` it waits in the field instead, keyboard open, under the card "Check the
words, then press Send", so a misheard word can be fixed first; nothing is sent until Send, as with typing.
`GalvanizerBar.attach(..., voiceLanguage = "en-IN")` asks either recognizer for that language (BCP 47); without it they
use their own default, which can differ from the phone's language. If the on-device recognizer lacks the language,
Android 13+ is asked to download it; on Android 12 it must be installed in the phone's speech settings. Debug builds of
the app log every transcript and alternative under the tag GalvanizerVoice; release builds do not.

## Safety: the negation guard and confirm

**Negation guard** (`NegationGuard`, core; on by default). Before the mapper runs, the sentence is checked; a match gets
"Please say what you want to do", no call and no model run. The answer to a pending question is checked the same way.
The default patterns (whole words, any case, ’ read as '):

- negation: do not, don't/dont, never, not, no need, was not, wasn't/wasnt, have not, haven't/havent, did not,
  didn't/didnt, will not, won't/wont, no longer, hold off;
- keep / leave: keep … as it is / as is / visible / saved / preference; leave … alone / as it is / as is;
- skip followed by an -ing verb … this time ("skip sharing my eta this time"; "skip the dose this time" still runs).

```kotlin
GalvanizerBar.attach(this, registry, mapper, guard = NegationGuard().plus(Regex("\\bforget it\\b"))) { screen } // extend
GalvanizerBar.attach(this, registry, mapper, guard = NegationGuard.OFF) { screen }                            // turn off
```

Known false block: a command that also contains one of these words is blocked too, e.g. "bin the pancakes recipe, never
making those again" gets "Please say what you want to do" instead of deleting the recipe; the user says it again
without the extra clause. `Galvanizer.propose` (core, without the bar) uses the same guard (`guard` parameter).

**Confirm.** A preview with Confirm and Cancel comes before the handler runs for:

- a `destructive()` action (always);
- an action marked `confirm()`: sensitive but not destructive, e.g. lock, unlock, stop navigation;
- every call, when `confirmEveryCall = true` is passed to `GalvanizerBar.attach` (default off; the sample turns it on).

A Confirm button acts only while its card is the visible one: a new command, a blocked sentence or a screen change makes
it stale. While the confirmed handler runs, a second tap and new commands are rejected as usual.

## Handlers and threads

- Handlers (and inverses) are called on the main thread, one at a time.
- `handler { }` is done when it returns. A synchronous handler that does slow work (a database write, a network call)
  blocks the main thread and the bar with it. Use `handlerAsync` or the suspend form for slow work.
- `handlerAsync { values, done -> ... }` is done when it calls `done.ok()` (or `done.fail(error)`), from any thread; the
  controller posts the result to the main thread. Only the first call counts. A throw before it is a failure.
- `handlerSuspend(scope) { values -> ... }` (this module, kotlinx-coroutines) is done when the block returns; a throw or
  a cancelled coroutine is a failure.
- `inverseAsync` and `inverseSuspend` work the same way for Undo.
- "Done" and Undo are shown only after the handler reports success. Each action has a timeout (`timeoutMs`, default
  10 s): past it the command ends as failed with a message that the app may still finish it, and no Undo. The work
  itself is not cancelled.
- The model has its own limit per command (`SlmConfig.timeLimitMs`, default 10 s, not counting the model load): past it
  the card says "Took too long, try again". It is separate from the handler timeout.
- The bar's own deadline per command (`deadlineMs` of `GalvanizerBar.attach`, default 11 s) is one second longer than the
  model's limit, so a slow command ends with the model's message rather than being cut by the deadline.
- While a handler runs, the bar is busy and a new command is rejected ("Still working on the last one"; the text goes
  back into the input box). A screen change or collapse does not stop it; its result is still shown.
