package app.videolooper

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.NumberFormat
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false // no grey band behind the buttons
        Ads.start(this)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // Taking the top inset here stops the screens below from adding it again.
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
                        TopBanner()
                        Box(Modifier.weight(1f)) { LooperScreen() }
                    }
                }
            }
        }
    }
}

private val lengthPresets = listOf("10 min" to 600, "30 min" to 1800, "1 hour" to 3600, "3 hours" to 10800)
private val resolutions = listOf("Original" to 2160, "1080p" to 1080, "720p" to 720)

@Composable
private fun LooperScreen() {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var source by rememberSaveable { mutableStateOf<Uri?>(null) }
    var hours by rememberSaveable { mutableStateOf("1") }
    var minutes by rememberSaveable { mutableStateOf("0") }
    var seconds by rememberSaveable { mutableStateOf("0") }
    var maxShortSide by rememberSaveable { mutableStateOf(1080) }
    var keepAudio by rememberSaveable { mutableStateOf(true) }
    var info by remember { mutableStateOf<VideoInfo?>(null) }
    var openError by remember { mutableStateOf<String?>(null) }
    val status by LoopExportService.status.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            source = uri
            LoopExportService.clearResult()
        }
    }
    fun pick() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))

    LaunchedEffect(source) {
        info = null
        openError = null
        val uri = source ?: return@LaunchedEffect
        try {
            info = withContext(Dispatchers.IO) { VideoInfo.read(context, uri) }
        } catch (e: IOException) {
            openError = e.message
        }
    }

    val totalSeconds = (hours.toIntOrNull() ?: 0) * 3600 + (minutes.toIntOrNull() ?: 0) * 60 +
        (seconds.toIntOrNull() ?: 0)
    fun setLength(s: Int) {
        focus.clearFocus() // first, because leaving an empty field fills it with 0
        hours = "${s / 3600}"; minutes = "${s / 60 % 60}"; seconds = "${s % 60}"
        LoopExportService.clearResult()
    }

    var pending by remember { mutableStateOf<ExportOptions?>(null) }
    // The export works either way; the permission only decides whether its notification shows.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val uri = source
        val options = pending
        if (uri != null && options != null) LoopExportService.start(context, uri, options)
        pending = null
    }

    when (val s = status) {
        is ExportStatus.Encoding -> {
            ExportingScreen("Preparing the loop", s.progress) { LoopExportService.cancel(context) }
            return
        }
        is ExportStatus.Saving -> {
            ExportingScreen("Saving the video", s.progress) { LoopExportService.cancel(context) }
            return
        }
        else -> Unit
    }
    val uri = source
    if (uri == null) {
        WelcomeScreen(::pick)
        return
    }

    val lengthError = when {
        totalSeconds < 1 -> "Enter a length of at least 1 second."
        totalSeconds > YouTubeFormat.MAX_DURATION_SECONDS -> "YouTube accepts at most 12 hours."
        else -> null
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Video Looper", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = ::pick) { Text("Change video") }
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LoopPreview(uri, info, muted = !keepAudio)
            openError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Card {
                Text("Final length", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    val field = Modifier.weight(1f)
                    NumberField("hours", hours, field) { hours = it; LoopExportService.clearResult() }
                    Text(":", style = NumberStyle, color = MaterialTheme.colorScheme.outline)
                    NumberField("minutes", minutes, field) { minutes = it; LoopExportService.clearResult() }
                    Text(":", style = NumberStyle, color = MaterialTheme.colorScheme.outline)
                    NumberField("seconds", seconds, field) { seconds = it; LoopExportService.clearResult() }
                }
                Choices(lengthPresets, totalSeconds, ::setLength)
                if (lengthError != null) {
                    Text(lengthError, color = MaterialTheme.colorScheme.error)
                } else {
                    info?.let { Repeats(it, totalSeconds) }
                }
            }

            Card {
                Text("Resolution", style = MaterialTheme.typography.titleMedium)
                Choices(resolutions, maxShortSide) { maxShortSide = it; LoopExportService.clearResult() }
                if (info?.hasAudio == true) {
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).toggleable(
                            keepAudio, role = Role.Switch,
                            onValueChange = { keepAudio = it; LoopExportService.clearResult() },
                        ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Keep sound", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(keepAudio, onCheckedChange = null)
                    }
                }
            }
            if (totalSeconds > YouTubeFormat.UNVERIFIED_LIMIT_SECONDS && lengthError == null) {
                Text(
                    "YouTube needs a verified account for videos over 15 minutes.",
                    Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val s = status
            if (s is ExportStatus.Done) {
                Text(
                    "Saved to Movies/Video Looper, ${Formatter.formatShortFileSize(context, s.bytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PrimaryButton("Upload to YouTube") { shareToYouTube(context, s.uri) }
            } else {
                if (s is ExportStatus.Failed) {
                    Text(s.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                } else {
                    info?.takeIf { lengthError == null }?.let {
                        Text(
                            sizeEstimate(context, it, maxShortSide, keepAudio, totalSeconds),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                PrimaryButton("Create looped video", enabled = info != null && lengthError == null) {
                    val options = ExportOptions(totalSeconds, maxShortSide, keepAudio)
                    if (Build.VERSION.SDK_INT >= 33) {
                        pending = options
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        LoopExportService.start(context, uri, options)
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeScreen(onPick: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            LoopArt(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 32.dp))
            Text("Loop a clip for as long as you like", style = MaterialTheme.typography.displaySmall)
            Text(
                "Choose a video, set the final length, and save it ready for YouTube.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PrimaryButton("Choose video", onClick = onPick)
        if (Ads.privacyOptionsRequired) {
            val activity = LocalActivity.current
            TextButton(
                onClick = { activity?.let(Ads::showPrivacyOptions) },
                Modifier.align(Alignment.CenterHorizontally),
            ) { Text("Ad privacy choices") }
        }
    }
}

@Composable
private fun ExportingScreen(label: String, progress: Float, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LoopProgress(label, progress, Modifier.padding(bottom = 20.dp))
            Text(label, style = MaterialTheme.typography.titleLarge)
            Text(
                "You can leave the app while this runs.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = onCancel, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Cancel") }
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun PrimaryButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 60.dp), enabled = enabled) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Choices(options: List<Pair<String, Int>>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (label, value) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                colors = SegmentedButtonDefaults.colors(inactiveContainerColor = Color.Transparent),
                icon = {}, // the fill already marks the choice, and a tick would squeeze the label
            ) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val color = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        BasicTextField(
            value,
            onValueChange = { text -> onChange(text.filter { it in '0'..'9' }.take(2)) },
            Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
                .onFocusChanged {
                    // Typing should replace a 0, not follow it.
                    if (it.isFocused && !focused && value == "0") onChange("")
                    if (!it.isFocused && focused && value.isEmpty()) onChange("0")
                    focused = it.isFocused
                },
            singleLine = true,
            textStyle = NumberStyle.copy(color = color, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.tertiary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Repeats(info: VideoInfo, totalSeconds: Int) {
    val repeats = totalSeconds * 1000f / info.durationMs
    val clip = formatLength((info.durationMs / 1000f).roundToInt().coerceAtLeast(1))
    val times = NumberFormat.getIntegerInstance().format(repeats.toInt())
    RepeatStrip(repeats, Modifier.padding(top = 4.dp))
    Text(
        when {
            repeats < 1f -> "Shorter than your $clip clip, so only the start is used"
            repeats < 2f -> "Your $clip clip plays once, then starts again"
            else -> "Your $clip clip plays about $times times"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Shows the clip in its own shape. Tapping it pauses or resumes. */
@Composable
private fun LoopPreview(uri: Uri, info: VideoInfo?, muted: Boolean) {
    val context = LocalContext.current
    var paused by rememberSaveable(uri) { mutableStateOf(false) }
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
    LifecycleStartEffect(player, paused) {
        player.playWhenReady = !paused
        onStopOrDispose { player.pause() }
    }
    val shape = info?.let { it.width.toFloat() / it.height } ?: (16f / 9f)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .heightIn(max = 250.dp)
                .aspectRatio(shape)
                .clip(MaterialTheme.shapes.large)
                .background(Color.Black)
                .clickable(onClickLabel = if (paused) "Play" else "Pause") { paused = !paused }
                .semantics { contentDescription = "Video preview" },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                // From XML, because rounded corners need a TextureView and only XML can ask for one.
                factory = { LayoutInflater.from(it).inflate(R.layout.loop_preview, null) as PlayerView },
                modifier = Modifier.fillMaxSize(),
                update = { it.player = player },
                onRelease = { it.player = null },
            )
            if (paused) {
                Icon(
                    painterResource(R.drawable.ic_play), contentDescription = null,
                    Modifier.size(72.dp).background(Color(0x99000000), CircleShape).padding(16.dp),
                    tint = Color.White,
                )
            }
        }
    }
}

private fun sizeEstimate(
    context: Context, info: VideoInfo, maxShortSide: Int, keepAudio: Boolean, seconds: Int,
): String {
    val (w, h) = YouTubeFormat.outputSize(info.width, info.height, maxShortSide)
    val bitrate = YouTubeFormat.videoBitrate(w, h, info.frameRate)
    val bytes = YouTubeFormat.estimatedBytes(bitrate, keepAudio && info.hasAudio, seconds)
    return "$w × $h, about ${Formatter.formatShortFileSize(context, bytes)}"
}

private fun formatLength(seconds: Int): String = when {
    seconds >= 3600 -> "${seconds / 3600} h ${seconds / 60 % 60} min"
    seconds >= 60 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "$seconds s"
}

/** Opens YouTube's own upload screen, or the share sheet when the YouTube app is missing. */
private fun shareToYouTube(context: Context, video: Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, video)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent(send).setPackage("com.google.android.youtube"))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent.createChooser(send, "Upload video"))
    }
}
