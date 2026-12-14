package `in`.gauthama.galvanizer.bardemo

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import `in`.gauthama.galvanizer.bar.Galvanizer
import `in`.gauthama.galvanizer.bar.galvanizerAvoid

/** Test-only: legacy options and "avoid" come from intent extras so the matrix can compare default vs declared obstacles. */
fun Activity.barOptions() = Galvanizer.Options(end = intent.getBooleanExtra("end", true), bottomOffsetDp = intent.getIntExtra("offset", 0))
fun Activity.avoidOn() = intent.getBooleanExtra("avoid", true)
fun Modifier.avoidIf(on: Boolean) = if (on) galvanizerAvoid() else this

@Composable
fun Rows(n: Int, modifier: Modifier = Modifier) = LazyColumn(modifier.fillMaxSize()) {
    items(n) { i -> ListItem(headlineContent = { Text("Important row ${i + 1}") }, supportingContent = { Text("Host content that must stay readable and tappable") }) }
}

/** Compose, edge-to-edge, bottom navigation + the host's own FAB, both declared as obstacles. */
class NavActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(); super.onCreate(savedInstanceState)
        val avoid = avoidOn()
        setContent { MaterialTheme {
            var tab by remember { mutableIntStateOf(0) }
            Scaffold(
                topBar = { TopAppBar(title = { Text("Host: bottom nav") }) },
                bottomBar = { NavigationBar(Modifier.avoidIf(avoid)) { listOf("Home", "Search", "Profile").forEachIndexed { i, s ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text("●") }, label = { Text(s) }) } } },
                floatingActionButton = { ExtendedFloatingActionButton(onClick = {}, Modifier.avoidIf(avoid)) { Text("Host FAB") } },
            ) { pad -> Box(Modifier.padding(pad)) { Rows(30) } }
        } }
        Galvanizer.attach(this, barOptions())
    }
}

/** Compose, no bottom nav and no obstacles; its own text field is focused with the keyboard open on start. */
class PlainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(); super.onCreate(savedInstanceState)
        setContent { MaterialTheme {
            val fr = remember { FocusRequester() }
            var q by remember { mutableStateOf("") }
            Scaffold(topBar = { TopAppBar(title = { Text("Host: own text field") }) }) { pad ->
                Column(Modifier.padding(pad).imePadding()) {
                    OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(8.dp).focusRequester(fr), label = { Text("Host search") })
                    Rows(20)
                }
            }
            if (intent.getBooleanExtra("focus", true)) LaunchedEffect(Unit) { fr.requestFocus() }
        } }
        Galvanizer.attach(this, barOptions())
    }
}

/** Compose chat-style screen: the host's own bottom input row (rides above the keyboard) is an obstacle. */
class ChatActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(); super.onCreate(savedInstanceState)
        val avoid = avoidOn()
        setContent { MaterialTheme {
            var msg by remember { mutableStateOf("") }
            Scaffold(topBar = { TopAppBar(title = { Text("Host: bottom input") }) }) { pad ->
                Column(Modifier.padding(top = pad.calculateTopPadding()).fillMaxSize()) {
                    Rows(20, Modifier.weight(1f))
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).navigationBarsPadding().imePadding()
                            .avoidIf(avoid).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(msg, { msg = it }, Modifier.weight(1f), placeholder = { Text("Host message") }, singleLine = true)
                        Button(onClick = { msg = "" }, Modifier.padding(start = 8.dp)) { Text("Send") }
                    }
                }
            }
        } }
        Galvanizer.attach(this, barOptions())
    }
}

/** Compose: an obstacle at the bottom-right that can be shown/hidden and resized from buttons at the top. */
class ObstacleActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(); super.onCreate(savedInstanceState)
        setContent { MaterialTheme {
            var show by remember { mutableStateOf(intent.getBooleanExtra("show", true)) }
            var big by remember { mutableStateOf(false) }
            Scaffold(topBar = { TopAppBar(title = { Text("Host: obstacle box") }) }) { pad ->
                Box(Modifier.padding(pad).fillMaxSize()) {
                    Column {
                        Row {
                            Button(onClick = { show = !show }, Modifier.padding(8.dp)) { Text("Toggle box") }
                            Button(onClick = { big = !big }, Modifier.padding(8.dp)) { Text("Grow box") }
                        }
                        Rows(20)
                    }
                    if (show) Box(
                        Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
                            .size(if (big) 200.dp else 96.dp, if (big) 260.dp else 96.dp)
                            .background(androidx.compose.ui.graphics.Color(0xFFFFB74D)).galvanizerAvoid(),
                    ) { Text("Obstacle", Modifier.align(Alignment.Center)) }
                }
            }
        } }
        Galvanizer.attach(this, barOptions())
    }
}

/** Classic Views host: a bottom input bar and a floating host button, both declared with Galvanizer.avoid(view). */
class ViewsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        col.addView(TextView(this).apply { text = "Host: classic Views"; textSize = 22f })
        repeat(25) { col.addView(TextView(this).apply { text = "Views row ${it + 1}"; textSize = 18f; setPadding(0, 24, 0, 24) }) }
        val bottom = LinearLayout(this).apply {
            setBackgroundColor(0xFFE0E0E0.toInt()); setPadding(16, 8, 16, 8); gravity = Gravity.CENTER_VERTICAL
            addView(EditText(context).apply { hint = "Host bottom input" }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "Send" })
        }
        val hostButton = Button(this).apply { text = "Host button" }
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        main.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        main.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE); fitsSystemWindows = true }
        root.addView(main)
        root.addView(hostButton, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = 200; rightMargin = 24 })
        setContentView(root)
        Galvanizer.attach(this, barOptions())
        if (avoidOn()) { Galvanizer.avoid(bottom); Galvanizer.avoid(hostButton) }
    }
}
