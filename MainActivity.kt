package com.example.studyflow

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                StudyFlowApp()
            }
        }
    }
}

enum class TimerMode(val label: String) {
    STOPWATCH("Stopwatch"),
    POMODORO("Pomodoro"),
    COUNTDOWN("Countdown")
}

enum class PomodoroPhase(val label: String, val minutes: Long) {
    FOCUS("Focus", 25L),
    SHORT_BREAK("Short Break", 5L),
    LONG_BREAK("Long Break", 15L)
}

data class StudySession(
    val id: String,
    val subject: String,
    val modeLabel: String,
    val durationSeconds: Long,
    val timestamp: String
)

private const val PREFS_NAME = "studyflow_offline_prefs"
private const val KEY_SESSIONS = "study_sessions_json"
private const val KEY_SUBJECTS = "study_subjects_json"

private fun loadSessions(context: Context): List<StudySession> {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SESSIONS, "[]") ?: "[]"
    return try {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    StudySession(
                        id = obj.optString("id", "$i"),
                        subject = obj.optString("subject", "General"),
                        modeLabel = obj.optString("modeLabel", "Stopwatch"),
                        durationSeconds = obj.optLong("durationSeconds", 0L),
                        timestamp = obj.optString("timestamp", "")
                    )
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun saveSessions(context: Context, sessions: List<StudySession>) {
    val arr = JSONArray()
    sessions.take(200).forEach { s ->
        arr.put(
            JSONObject().apply {
                put("id", s.id)
                put("subject", s.subject)
                put("modeLabel", s.modeLabel)
                put("durationSeconds", s.durationSeconds)
                put("timestamp", s.timestamp)
            }
        )
    }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SESSIONS, arr.toString())
        .apply()
}

private fun loadSubjects(context: Context): List<String> {
    val defaults = listOf("General", "Study", "Reading", "Practice")
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_SUBJECTS, null) ?: return defaults
    return try {
        val arr = JSONArray(raw)
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty()) add(item)
            }
        }
        parsed.ifEmpty { defaults }
    } catch (_: Exception) {
        defaults
    }
}

private fun saveSubjects(context: Context, subjects: List<String>) {
    val arr = JSONArray()
    subjects.forEach { arr.put(it) }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SUBJECTS, arr.toString())
        .apply()
}

private fun formatDurationShort(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return when {
        h > 0 -> "${h}h ${m}m ${s}s"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

@Composable
fun StudyFlowApp() {
    val context = LocalContext.current
    val activity = context as? Activity
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    var subjects by remember { mutableStateOf(loadSubjects(context)) }
    var selectedSubject by remember { mutableStateOf(subjects.firstOrNull() ?: "General") }
    var newSubjectName by remember { mutableStateOf("") }

    var sessions by remember { mutableStateOf(loadSessions(context)) }

    var mode by remember { mutableStateOf(TimerMode.STOPWATCH) }
    var pomoPhase by remember { mutableStateOf(PomodoroPhase.FOCUS) }
    var completedFocusCount by remember { mutableIntStateOf(0) }
    var autoCyclePomodoro by remember { mutableStateOf(true) }
    var autoFullscreen by remember { mutableStateOf(true) }

    var isRunning by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var hudVisible by remember { mutableStateOf(true) }

    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    var countdownPresetMinutes by remember { mutableLongStateOf(45L) }
    var remainingSeconds by remember { mutableLongStateOf(45L * 60L) }

    fun recordSession(durationSec: Long, labelOverride: String? = null) {
        if (durationSec < 5L) return
        val stamp = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date())
        val entry = StudySession(
            id = "${System.currentTimeMillis()}_${sessions.size}",
            subject = selectedSubject,
            modeLabel = labelOverride ?: mode.label,
            durationSeconds = durationSec,
            timestamp = stamp
        )
        val updated = listOf(entry) + sessions
        sessions = updated
        saveSessions(context, updated)
    }

    fun switchMode(newMode: TimerMode) {
        mode = newMode
        isRunning = false
        elapsedSeconds = 0L
        pomoPhase = PomodoroPhase.FOCUS
        remainingSeconds = when (newMode) {
            TimerMode.STOPWATCH -> 0L
            TimerMode.POMODORO -> PomodoroPhase.FOCUS.minutes * 60L
            TimerMode.COUNTDOWN -> countdownPresetMinutes * 60L
        }
    }

    DisposableEffect(isRunning, isFullscreen) {
        val window = activity?.window
        if (window != null) {
            if (isRunning) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (isFullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(isRunning, mode, pomoPhase) {
        while (isRunning) {
            delay(1000L)
            when (mode) {
                TimerMode.STOPWATCH -> elapsedSeconds++
                TimerMode.POMODORO -> {
                    if (remainingSeconds > 1L) {
                        remainingSeconds--
                    } else {
                        if (pomoPhase == PomodoroPhase.FOCUS) {
                            recordSession(PomodoroPhase.FOCUS.minutes * 60L, "Pomodoro Focus")
                            completedFocusCount++
                            val nextPhase = if (completedFocusCount % 4 == 0) {
                                PomodoroPhase.LONG_BREAK
                            } else {
                                PomodoroPhase.SHORT_BREAK
                            }
                            pomoPhase = nextPhase
                            remainingSeconds = nextPhase.minutes * 60L
                            isRunning = autoCyclePomodoro
                        } else {
                            pomoPhase = PomodoroPhase.FOCUS
                            remainingSeconds = PomodoroPhase.FOCUS.minutes * 60L
                            isRunning = autoCyclePomodoro
                        }
                    }
                }
                TimerMode.COUNTDOWN -> {
                    if (remainingSeconds > 1L) {
                        remainingSeconds--
                    } else {
                        remainingSeconds = 0L
                        isRunning = false
                        recordSession(countdownPresetMinutes * 60L, "Countdown")
                    }
                }
            }
        }
    }

    LaunchedEffect(isFullscreen, isRunning, hudVisible) {
        if (isFullscreen && isRunning && hudVisible) {
            delay(3000L)
            hudVisible = false
        }
    }

    val displaySeconds = if (mode == TimerMode.STOPWATCH) elapsedSeconds else remainingSeconds
    val hours = String.format(Locale.US, "%02d", displaySeconds / 3600)
    val minutes = String.format(Locale.US, "%02d", (displaySeconds % 3600) / 60)
    val seconds = String.format(Locale.US, "%02d", displaySeconds % 60)

    if (isFullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { hudVisible = !hudVisible },
            contentAlignment = Alignment.Center
        ) {
            if (isLandscape) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    ClockDigits("$hours:$minutes", fontSize = 132)
                    Spacer(Modifier.width(12.dp))
                    ClockDigits(":$seconds", fontSize = 96, color = Color(0xFF818CF8))
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ClockDigits(hours, fontSize = 118)
                    ClockDigits(minutes, fontSize = 118)
                    ClockDigits(seconds, fontSize = 118, color = Color(0xFF818CF8))
                }
            }

            AnimatedVisibility(
                visible = hudVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 32.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .background(Color(0xDD18181B), RoundedCornerShape(50))
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    TextButton(onClick = { isRunning = !isRunning }) {
                        Text(if (isRunning) "Pause" else "Resume", color = Color.White)
                    }
                    TextButton(onClick = {
                        isRunning = false
                        val loggedSec = when {
                            mode == TimerMode.STOPWATCH -> elapsedSeconds
                            mode == TimerMode.POMODORO && pomoPhase == PomodoroPhase.FOCUS ->
                                (PomodoroPhase.FOCUS.minutes * 60L) - remainingSeconds
                            else -> 0L
                        }
                        recordSession(loggedSec)
                        elapsedSeconds = 0L
                        remainingSeconds = when (mode) {
                            TimerMode.STOPWATCH -> 0L
                            TimerMode.POMODORO -> pomoPhase.minutes * 60L
                            TimerMode.COUNTDOWN -> countdownPresetMinutes * 60L
                        }
                    }) {
                        Text("Log & Reset", color = Color(0xFF34D399))
                    }
                    TextButton(onClick = { isFullscreen = false }) {
                        Text("Exit", color = Color(0xFF818CF8))
                    }
                }
            }
        }
    } else {
        val totalLoggedSeconds = remember(sessions) { sessions.sumOf { it.durationSeconds } }

        Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF09090B)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "StudyFlow (Offline)",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Total logged: ${formatDurationShort(totalLoggedSeconds)}",
                            fontSize = 12.sp,
                            color = Color(0xFFA1A1AA)
                        )
                    }
                    TextButton(onClick = {
                        hudVisible = true
                        isFullscreen = true
                    }) {
                        Text("Fullscreen Clock", color = Color(0xFF818CF8))
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TimerMode.entries.forEach { item ->
                        FilterChip(
                            selected = mode == item,
                            onClick = { switchMode(item) },
                            label = { Text(item.label) }
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    subjects.forEach { subj ->
                        FilterChip(
                            selected = selectedSubject == subj,
                            onClick = { selectedSubject = subj },
                            label = { Text(subj) }
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = newSubjectName,
                        onValueChange = { newSubjectName = it },
                        placeholder = { Text("New subject tag...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = newSubjectName.trim()
                            if (clean.isNotEmpty() && clean !in subjects) {
                                val updated = subjects + clean
                                subjects = updated
                                selectedSubject = clean
                                saveSubjects(context, updated)
                                newSubjectName = ""
                            }
                        }
                    ) {
                        Text("Add")
                    }
                }

                if (mode == TimerMode.POMODORO) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF18181B)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "${pomoPhase.label} • Cycle #${(completedFocusCount % 4) + 1}",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "Completed focus blocks: $completedFocusCount",
                                    color = Color(0xFFA1A1AA),
                                    fontSize = 12.sp
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Auto-cycle", color = Color(0xFFD4D4D8), fontSize = 13.sp)
                                Spacer(Modifier.width(6.dp))
                                Switch(
                                    checked = autoCyclePomodoro,
                                    onCheckedChange = { autoCyclePomodoro = it }
                                )
                            }
                        }
                    }
                } else if (mode == TimerMode.COUNTDOWN) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(25L, 45L, 60L, 90L).forEach { mins ->
                            FilterChip(
                                selected = countdownPresetMinutes == mins,
                                onClick = {
                                    isRunning = false
                                    countdownPresetMinutes = mins
                                    remainingSeconds = mins * 60L
                                },
                                label = { Text("${mins}m") }
                            )
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF121215)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Subject: $selectedSubject",
                            fontSize = 13.sp,
                            color = Color(0xFF818CF8),
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "$hours:$minutes:$seconds",
                            fontSize = 52.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = Color.White
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text("Auto fullscreen on start", color = Color(0xFFA1A1AA), fontSize = 12.sp)
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = autoFullscreen,
                                onCheckedChange = { autoFullscreen = it }
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = {
                            isRunning = !isRunning
                            if (isRunning && autoFullscreen) {
                                hudVisible = true
                                isFullscreen = true
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6366F1))
                    ) {
                        Text(
                            text = if (isRunning) "Pause" else "Start",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            isRunning = false
                            val secToLog = when {
                                mode == TimerMode.STOPWATCH -> elapsedSeconds
                                mode == TimerMode.POMODORO && pomoPhase == PomodoroPhase.FOCUS ->
                                    (PomodoroPhase.FOCUS.minutes * 60L) - remainingSeconds
                                else -> 0L
                            }
                            recordSession(secToLog)
                            elapsedSeconds = 0L
                            remainingSeconds = when (mode) {
                                TimerMode.STOPWATCH -> 0L
                                TimerMode.POMODORO -> pomoPhase.minutes * 60L
                                TimerMode.COUNTDOWN -> countdownPresetMinutes * 60L
                            }
                        },
                        modifier = Modifier.height(50.dp)
                    ) {
                        Text("Log & Reset")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Session History (${sessions.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    if (sessions.isNotEmpty()) {
                        TextButton(onClick = {
                            sessions = emptyList()
                            saveSessions(context, emptyList())
                        }) {
                            Text("Clear", color = Color(0xFFF87171))
                        }
                    }
                }

                if (sessions.isEmpty()) {
                    Text(
                        text = "No study sessions logged yet. Everything saves locally offline.",
                        color = Color(0xFF71717A),
                        fontSize = 13.sp
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        items(sessions, key = { it.id }) { session ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF18181B)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "${session.subject} • ${session.modeLabel}",
                                            color = Color.White,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = session.timestamp,
                                            color = Color(0xFFA1A1AA),
                                            fontSize = 12.sp
                                        )
                                    }
                                    Text(
                                        text = formatDurationShort(session.durationSeconds),
                                        color = Color(0xFF34D399),
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ClockDigits(text: String, fontSize: Int, color: Color = Color.White) {
    Text(
        text = text,
        fontSize = fontSize.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        color = color,
        lineHeight = (fontSize * 0.95f).sp
    )
}
