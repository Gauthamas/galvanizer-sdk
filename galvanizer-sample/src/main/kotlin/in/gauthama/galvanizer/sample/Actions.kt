package `in`.gauthama.galvanizer.sample

import `in`.gauthama.galvanizer.android.handlerSuspend
import `in`.gauthama.galvanizer.android.inverseSuspend
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.core.fail
import `in`.gauthama.galvanizer.core.galvanizer

/**
 * Every action of the sample. The handlers change the in-memory data in Data.kt, then call [render] so the screen
 * shows the change. The examples are what the bar shows users; they are never sent to the model.
 */
fun plantsRegistry(render: () -> Unit): Registry = galvanizer {
    // Several screens: each action says where it is available
    screens("plants", "settings", "care")
    // items(): item values must match one of the current plants
    items("plant") { plants }

    // text(); an inverse, so the Done card offers Undo
    action("add_plant", "Add a plant to the list") {
        val name = text("name", label = "plant name", example = "rose"); availableOn("plants")
        examples("add a rose", "add a plant called mint")
        handlerSuspend { v -> plants += v[name]; render() }
        inverseSuspend { v -> plants -= v[name]; render() }
    }
    // item(); date() with a default value
    action("water_plant", "Mark a plant as watered on a date") {
        val plant = item("name", "plant", label = "which plant"); val day = date("when").default("today"); availableOn("plants")
        examples("water fern", "water the basil today")
        handlerSuspend { v -> watered[v[plant]] = v[day]; render() }
    }
    // destructive(): a preview with Confirm and Cancel before it runs
    action("delete_plant", "Delete a plant from the list") {
        val plant = item("name", "plant", label = "which plant"); availableOn("plants"); destructive()
        examples("delete the fern", "remove basil from the list")
        handlerSuspend { v -> plants -= v[plant]; render() }
    }
    // number(); fail() with a message the bar shows
    action("log_height", "Record the height of a plant in cm") {
        val plant = item("name", "plant", label = "which plant"); val cm = number("cm", label = "height in cm", example = "30")
        availableOn("plants")
        examples("the fern is 30 cm tall", "log the basil at 12 cm")
        handlerSuspend { v ->
            if (v[cm] <= 0.0) fail("a height must be more than 0 cm")
            heights[v[plant]] = v[cm]; render()
        }
    }
    // choice()
    action("set_units", "Set the measurement units") {
        val choice = choice("units", "metric", "imperial"); availableOn("settings")
        examples("use imperial units", "switch to metric")
        handlerSuspend { v -> units = v[choice]; render() }
    }
    // guided(): a form for many values (4 required, optional ones with a default or a "none" label); time(), duration()
    action("plan_care", "Plan care for a plant") {
        guided()
        val plant = item("plant", label = "which plant")
        val task = choice("task", "water", "feed", "repot", "prune", "mist", "rotate", "clean", "pests", "propagate", "sun",
            label = "care task", labels = mapOf("water" to "Water", "feed" to "Feed", "repot" to "Repot", "prune" to "Prune",
                "mist" to "Mist the leaves", "rotate" to "Rotate the pot", "clean" to "Clean the leaves", "pests" to "Check for pests",
                "propagate" to "Take cuttings", "sun" to "Move to the sun"))
        val day = date("day", label = "day")
        val at = time("at", label = "time")
        duration("length", label = "how long").optional(none = "No length")
        val repeat = choice("repeat", "never", "daily", "weekly", "monthly",
            labels = mapOf("never" to "Never", "daily" to "Every day", "weekly" to "Every week", "monthly" to "Every month")).default("never")
        val note = text("note").optional(none = "No note")
        availableOn("care")
        examples("plan care for the fern", "plan to repot the basil on saturday at 10 am")
        handlerSuspend { v ->
            care += listOfNotNull(v[plant], v[task], v[day].toString(), v[at].toString(), v[repeat], v[note]).joinToString(", ")
            render()
        }
    }
    // dateTime() as an optional value; a choice with labels and aliases; requires(); confirm()
    action("add_reminder", "Add a reminder for a plant, optionally at a date and time and repeating") {
        val plant = item("plant", label = "which plant")
        val at = dateTime("at", label = "date and time").optional()
        val repeat = choice("repeat", "never", "daily", "weekly",
            labels = mapOf("never" to "Never", "daily" to "Every day", "weekly" to "Every week"),
            aliases = mapOf("daily" to listOf("each day"), "weekly" to listOf("once a week"))).default("never")
        requires(repeat, at) // a repeat needs a date and time
        confirm()
        availableOn("care")
        examples("remind me about the fern", "remind me about the basil friday at 9 am every week")
        handlerSuspend { v -> reminders += listOfNotNull(v[plant], v[at]?.toString(), v[repeat]).joinToString(", "); render() }
    }
}
