package `in`.gauthama.galvanizer.sample

import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.bar.Galvanizer as Bar
import `in`.gauthama.galvanizer.slm.SlmConfig
import `in`.gauthama.galvanizer.slm.SlmMapper
import java.io.File

/**
 * Three screens in one activity: "plants", "settings" and "care". They only show the data in Data.kt; the actions in
 * Actions.kt change it.
 */
class PlantsActivity : ComponentActivity() {
    private var screen = "plants"
    private val registry = plantsRegistry { render() }
    private lateinit var mapper: SlmMapper
    private lateinit var handle: GalvanizerBar.Handle
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var corner: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("screen")?.let { screen = it } // the screen survives rotation (a guided form resumes on it)
        title = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); setTextColor(Color.BLACK) }
        body = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(Color.DKGRAY) }
        corner = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(Color.DKGRAY); setPadding(32, 32, 32, 32) }
        val tabs = LinearLayout(this).apply {
            addView(Button(context).apply { text = "Plants"; setOnClickListener { show("plants") } })
            addView(Button(context).apply { text = "Settings"; setOnClickListener { show("settings") } })
            addView(Button(context).apply { text = "Care"; setOnClickListener { show("care") } })
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48); gravity = Gravity.TOP
            addView(tabs); addView(title); addView(body)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(column)
            addView(corner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END))
        })
        // Galvanizer.avoid: the collapsed bar button keeps clear of the view in the bottom corner
        Bar.avoid(corner)
        // The model is not in the APK: push it to <external files>/models/base100v2.gguf (see the README)
        mapper = SlmMapper(SlmConfig(File(getExternalFilesDir("models"), "base100v2.gguf").path)).also { it.bindToProcess() }
        // screen = { ... }: the screen showing now; confirmEveryCall: a preview before every call, not only confirm() ones;
        // voiceReview: spoken words wait in the field for Send
        handle = GalvanizerBar.attach(this, registry, mapper, confirmEveryCall = true, voiceReview = true) { screen }
        render()
    }

    private fun show(s: String) {
        // onScreenChanged(): cancels a question or card from the old screen
        if (s != screen) { screen = s; handle.controller.onScreenChanged() }
        render()
    }

    private fun render() {
        title.text = when (screen) { "plants" -> "Plants"; "care" -> "Care"; else -> "Settings" }
        body.text = when (screen) {
            "plants" -> plants.joinToString("\n") { p ->
                p + (watered[p]?.let { ", watered $it" } ?: "") + (heights[p]?.let { ", $it cm" } ?: "")
            }.ifEmpty { "No plants" }
            "care" -> (care.map { "Care: $it" } + reminders.map { "Reminder: $it" }).joinToString("\n").ifEmpty { "No care planned" }
            else -> "Units: $units"
        }
        corner.text = "${plants.size} plants, ${reminders.size} reminders"
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("screen", screen) }

    override fun onDestroy() { mapper.close(); super.onDestroy() }
}
