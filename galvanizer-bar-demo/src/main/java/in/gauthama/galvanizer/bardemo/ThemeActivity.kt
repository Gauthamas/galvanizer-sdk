package `in`.gauthama.galvanizer.bardemo

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import `in`.gauthama.galvanizer.bar.Galvanizer

/** Plain Views host whose theme comes from the intent extra "theme": light, dark or plain (see res/values/themes.xml). */
class ThemeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(when (intent.getStringExtra("theme")) {
            "dark" -> R.style.Theme_Demo_MaterialDark
            "plain" -> R.style.Theme_Demo_Plain
            else -> R.style.Theme_Demo_MaterialLight
        })
        super.onCreate(savedInstanceState)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48)
            addView(TextView(context).apply { text = "Host: theme ${intent.getStringExtra("theme") ?: "light"}"; textSize = 22f })
            repeat(6) { addView(TextView(context).apply { text = "Host row ${it + 1}"; textSize = 18f; setPadding(0, 24, 0, 24) }) }
        })
        Galvanizer.attach(this, Galvanizer.Options(screenId = "theme"))
    }
}
