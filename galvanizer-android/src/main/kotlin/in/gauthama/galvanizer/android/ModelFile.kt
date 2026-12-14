package `in`.gauthama.galvanizer.android

import android.app.Activity
import android.util.Log
import android.widget.Toast
import java.io.File

/**
 * The model file is missing (0.9.x): what a debuggable app logs at [GalvanizerBar.attach], its one Toast per start, and
 * the bar's short message when the model cannot load because of it. Release builds (not debuggable) get the short bar
 * message only: no Toast, no command.
 */
internal object ModelFile {
    const val TAG = "Galvanizer"
    const val TOAST = "Galvanizer model file not found. See Logcat, tag Galvanizer, for the adb command."
    const val MISSING = "Model file not found. See Logcat (tag Galvanizer) for the command."
    const val MISSING_RELEASE = "Model file not found."
    const val LOCAL_PLACEHOLDER = "<path to base100v2.gguf>"

    @Volatile private var toastShown = false

    /** The bar's message when the model could not load because [modelPath] does not exist; null when it exists. */
    fun barMessage(modelPath: String, debuggable: Boolean): String? =
        if (File(modelPath).exists()) null else if (debuggable) MISSING else MISSING_RELEASE

    /** The Logcat warning: the exact path the app reads, and the adb commands for [appId] (local file: a placeholder). */
    fun warning(appId: String, devicePath: String): String {
        val dir = devicePath.substringBeforeLast('/')
        return if ("/Android/data/$appId/" in devicePath) {
            "Model file not found: $devicePath\n" +
                "Push it with tools/push-model.ps1 or tools/push-model.sh, or run:\n" +
                "adb shell mkdir -p $dir\n" +
                "adb push $LOCAL_PLACEHOLDER $devicePath"
        } else {
            "Model file not found: $devicePath\n" +
                "adb push cannot write to this folder. Keep the model in the external files folder of the app, " +
                "getExternalFilesDir(\"models\"), and push it there."
        }
    }

    /** At attach, debuggable apps only: the warning with the command, and one Toast per process start. */
    fun checkAtAttach(activity: Activity, modelPath: String, debuggable: Boolean) {
        if (!debuggable || File(modelPath).exists()) return
        Log.w(TAG, warning(activity.packageName, modelPath))
        if (toastShown) return
        toastShown = true
        Toast.makeText(activity.applicationContext, TOAST, Toast.LENGTH_LONG).show()
    }
}
