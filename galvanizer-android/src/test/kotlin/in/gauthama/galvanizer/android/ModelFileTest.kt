package `in`.gauthama.galvanizer.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelFileTest {
    private val appId = "com.example.notes"
    private val path = "/storage/emulated/0/Android/data/com.example.notes/files/models/base100v2.gguf"

    @Test fun bar_message_for_a_missing_file_is_short_and_points_to_logcat_only_when_debuggable() {
        val missing = File.createTempFile("galv", ".gguf").apply { delete() }.path
        assertEquals("Model file not found. See Logcat (tag Galvanizer) for the command.", ModelFile.barMessage(missing, true))
        assertEquals("Model file not found.", ModelFile.barMessage(missing, false))
    }

    @Test fun no_bar_message_when_the_file_exists() {
        val present = File.createTempFile("galv", ".gguf").apply { deleteOnExit() }.path
        assertNull(ModelFile.barMessage(present, true))
        assertNull(ModelFile.barMessage(present, false))
    }

    @Test fun warning_gives_the_device_path_and_both_adb_commands_with_a_placeholder_for_the_local_file() {
        assertEquals(
            "Model file not found: $path\n" +
                "Push it with tools/push-model.ps1 or tools/push-model.sh, or run:\n" +
                "adb shell mkdir -p /storage/emulated/0/Android/data/com.example.notes/files/models\n" +
                "adb push <path to base100v2.gguf> $path",
            ModelFile.warning(appId, path),
        )
    }

    @Test fun warning_for_a_folder_adb_cannot_write_gives_no_command() {
        val internal = "/data/user/0/com.example.notes/files/base100v2.gguf"
        val w = ModelFile.warning(appId, internal)
        assertEquals("Model file not found: $internal", w.lines().first())
        assert("adb push <" !in w && "mkdir" !in w)
    }

    @Test fun toast_text() {
        assertEquals("Galvanizer model file not found. See Logcat, tag Galvanizer, for the adb command.", ModelFile.TOAST)
    }
}
