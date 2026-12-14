package com.example.notes

import android.content.Context
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import `in`.gauthama.galvanizer.android.GalvanizerBar
import `in`.gauthama.galvanizer.android.handlerSuspend
import `in`.gauthama.galvanizer.core.Registry
import `in`.gauthama.galvanizer.core.galvanizer
import `in`.gauthama.galvanizer.slm.SlmConfig
import `in`.gauthama.galvanizer.slm.SlmMapper
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** The operations of the app: one function per action. */
interface NoteActions {
    suspend fun addNote(title: String, day: LocalDate?)
}

/** The declarations: each handler calls one NoteActions function. */
fun notesRegistry(app: NoteActions): Registry = galvanizer {
    action("add_note", "Add a note") {
        val title = text("title", label = "note title", example = "buy milk")
        val day = date("day", label = "date").optional()
        confirm() // preview card with Confirm and Cancel first
        examples("add a note buy milk", "add a note call the bank tomorrow")
        handlerSuspend { v -> app.addNote(v[title], v[day]) }
    }
}

/** Stage one: shows the values it received and saves nothing. */
class ToastNoteActions(private val context: Context) : NoteActions {
    override suspend fun addNote(title: String, day: LocalDate?) {
        val shown = day?.format(DateTimeFormatter.ofPattern("dd-MM-yyyy")) // DD-MM-YYYY, like the card
        val text = "addNote(title=$title, day=$shown)"
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}

class NotesActivity : ComponentActivity() {
    private lateinit var mapper: SlmMapper
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Notes" })
        // Attach 1: the mapper, with the path of the pushed model file
        val model = File(getExternalFilesDir("models"), "base100v2.gguf")
        mapper = SlmMapper(SlmConfig(model.path))
        // Attach 2: release the model when the app goes to the background
        mapper.bindToProcess()
        // Attach 3: the bar, after setContentView; spoken words wait in the field for Send
        val registry = notesRegistry(ToastNoteActions(applicationContext))
        GalvanizerBar.attach(this, registry, mapper, voiceReview = true)
    }
    // Attach 4: close the mapper
    override fun onDestroy() {
        mapper.close()
        super.onDestroy()
    }
}
