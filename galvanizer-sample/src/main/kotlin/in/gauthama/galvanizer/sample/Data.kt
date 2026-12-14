package `in`.gauthama.galvanizer.sample

import java.time.LocalDate

// The app's data, in memory only: nothing is saved, and it starts again when the process restarts.

/** The plants on the list. */
val plants = arrayListOf("fern", "basil")

/** The last day each plant was watered. */
val watered = LinkedHashMap<String, LocalDate>()

/** The last height of each plant, in cm. */
val heights = LinkedHashMap<String, Double>()

/** "metric" or "imperial". */
var units = "metric"

/** Care plans made with the guided form, one line each. */
val care = ArrayList<String>()

/** Reminders, one line each. */
val reminders = ArrayList<String>()
