package com.raspify.player.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Process
import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.raspify.player.MainActivity
import com.raspify.player.R
import com.raspify.player.playback.QueueStore
import com.raspify.player.playback.RaspifyMediaButtonReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The home screen widget, dark and rounded like the app, with three responsive layouts
 * ([WidgetSizeBucket]): a small tile (cover, title, play/pause), a 4x1 bar (cover, title/artist,
 * previous/play/next) and a 4x2 card (big cover, title/artist, previous/play/next).
 *
 * It renders only its Glance state ([WidgetSnapshot], written by [WidgetUpdater]), so it also draws after process
 * death, when no service runs. The cover is the widget's own small bitmap ([WidgetCovers]), loaded off the main
 * thread from the artwork URI, with a placeholder meanwhile.
 *
 * Buttons:
 * - the cover and the text open the app;
 * - play/pause broadcasts KEYCODE_MEDIA_PLAY_PAUSE explicitly to [RaspifyMediaButtonReceiver] (which also resumes
 *   a stopped service from the saved queue); with nothing saved it opens the app (see [playActionFor]);
 * - previous/next ([WidgetControlCallback], through a `MediaController`) appear only while the service runs: a skip
 *   on a stopped service would land on an empty player before its queue is restored.
 */
class RaspifyWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SMALL_SIZE, WIDE_SIZE, LARGE_SIZE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        // Only state and files are read here: this may run in a fresh process with no playback service.
        val seed = withContext(Dispatchers.IO) { WidgetStateStore.loadLast(app) } ?: WidgetSnapshot.EMPTY
        val savedAtStart = withContext(Dispatchers.IO) { queueSaved(app) }
        val pid = Process.myPid()
        provideContent {
            val snapshot = WidgetStateStore.read(currentState<Preferences>()) ?: seed
            val hasSavedQueue by produceState(savedAtStart, snapshot) {
                value = withContext(Dispatchers.IO) { queueSaved(app) }
            }
            val cover by produceState(WidgetCovers.cached(snapshot.artworkUri), snapshot.artworkUri) {
                val uri = snapshot.artworkUri
                value = if (uri == null) null else WidgetCovers.load(app, uri)
            }
            WidgetContent(
                snapshot = snapshot,
                live = snapshot.isLiveIn(pid),
                hasSavedQueue = hasSavedQueue,
                cover = cover,
            )
        }
    }

    private companion object {
        val SMALL_SIZE = DpSize(WidgetSizeBucket.SMALL_WIDTH_DP.dp, WidgetSizeBucket.ROW_HEIGHT_DP.dp)
        val WIDE_SIZE = DpSize(WidgetSizeBucket.WIDE_MIN_WIDTH_DP.dp, WidgetSizeBucket.ROW_HEIGHT_DP.dp)
        val LARGE_SIZE = DpSize(WidgetSizeBucket.WIDE_MIN_WIDTH_DP.dp, WidgetSizeBucket.LARGE_MIN_HEIGHT_DP.dp)

        fun queueSaved(context: Context): Boolean =
            try {
                QueueStore.hasSavedQueue(context)
            } catch (e: Exception) {
                false
            }
    }
}

// -------------------------------------------------------------------------------------------------------------
// Content

private val WidgetSurfaceVariant = Color(0xFF1E2027)
private val WidgetOnSurface = Color(0xFFE7E8EE)
private val WidgetOnSurfaceVariant = Color(0xFFA9ACB8)

/** Everything one layout needs, resolved once per composition. */
private class WidgetUi(
    val lines: WidgetLines,
    val cover: Bitmap?,
    @param:DrawableRes val coverIcon: Int,
    val playing: Boolean,
    val showSkip: Boolean,
    val openApp: Action,
    val playPause: Action,
    val next: Action,
    val previous: Action,
    val coverLabel: String,
    val playLabel: String,
    val pauseLabel: String,
    val nextLabel: String,
    val previousLabel: String,
)

@Composable
private fun WidgetContent(snapshot: WidgetSnapshot, live: Boolean, hasSavedQueue: Boolean, cover: Bitmap?) {
    val context = LocalContext.current
    val openApp = actionStartActivity<MainActivity>()
    val playPause = when (playActionFor(hasSavedQueue = hasSavedQueue, live = live)) {
        WidgetPlayAction.MEDIA_BUTTON -> actionSendBroadcast(playPauseIntent(context))
        WidgetPlayAction.CONTROLLER -> controlAction(WidgetCommand.PLAY_PAUSE)
        WidgetPlayAction.OPEN_APP -> openApp
    }
    val emptyHint = context.getString(if (hasSavedQueue) R.string.widget_resume_hint else R.string.widget_open_app)
    val resourceIcon = WidgetCovers.resourceIdOf(context, snapshot.artworkUri)
    val ui = WidgetUi(
        lines = widgetLines(snapshot, context.getString(R.string.app_name), emptyHint),
        cover = cover,
        coverIcon = if (resourceIcon != 0) resourceIcon else R.drawable.ic_auto_note,
        // A stale "playing" from a dead process would show pause on a silent player.
        playing = snapshot.playing && live,
        showSkip = live,
        openApp = openApp,
        playPause = playPause,
        next = controlAction(WidgetCommand.NEXT),
        previous = controlAction(WidgetCommand.PREVIOUS),
        coverLabel = context.getString(R.string.widget_cover),
        playLabel = context.getString(R.string.widget_play),
        pauseLabel = context.getString(R.string.widget_pause),
        nextLabel = context.getString(R.string.widget_next),
        previousLabel = context.getString(R.string.widget_previous),
    )
    val size = LocalSize.current
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(20.dp)
            .background(ImageProvider(R.drawable.widget_bg)),
        contentAlignment = Alignment.Center,
    ) {
        when (WidgetSizeBucket.of(size.width.value, size.height.value)) {
            WidgetSizeBucket.SMALL -> SmallLayout(ui)
            WidgetSizeBucket.WIDE -> WideLayout(ui)
            WidgetSizeBucket.LARGE -> LargeLayout(ui)
        }
    }
}

/** The explicit media button broadcast: play/pause, also resuming a stopped service. */
private fun playPauseIntent(context: Context): Intent =
    Intent(Intent.ACTION_MEDIA_BUTTON)
        .setComponent(ComponentName(context, RaspifyMediaButtonReceiver::class.java))
        .setPackage(context.packageName)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))

private fun controlAction(command: WidgetCommand): Action =
    actionRunCallback<WidgetControlCallback>(actionParametersOf(WidgetControlCallback.COMMAND.to(command.name)))

/** Small tile: cover, title, play/pause. */
@Composable
private fun SmallLayout(ui: WidgetUi) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(ui, 36.dp)
        Spacer(GlanceModifier.width(8.dp))
        Column(
            modifier = GlanceModifier.defaultWeight().clickable(ui.openApp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TitleText(ui.lines.title, 13.sp, maxLines = 1)
        }
        Spacer(GlanceModifier.width(6.dp))
        PlayButton(ui, 36.dp)
    }
}

/** 4x1 bar: cover, title/artist, previous/play/next. */
@Composable
private fun WideLayout(ui: WidgetUi) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(ui, 40.dp)
        Spacer(GlanceModifier.width(10.dp))
        Column(
            modifier = GlanceModifier.defaultWeight().clickable(ui.openApp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TitleText(ui.lines.title, 14.sp, maxLines = 1)
            ui.lines.subtitle?.let { SubtitleText(it, 12.sp) }
        }
        Spacer(GlanceModifier.width(6.dp))
        if (ui.showSkip) {
            SkipButton(R.drawable.widget_ic_previous, ui.previousLabel, ui.previous, 34.dp)
            Spacer(GlanceModifier.width(4.dp))
        }
        PlayButton(ui, 40.dp)
        if (ui.showSkip) {
            Spacer(GlanceModifier.width(4.dp))
            SkipButton(R.drawable.widget_ic_next, ui.nextLabel, ui.next, 34.dp)
        }
    }
}

/** 4x2 card: big cover, title/artist, previous/play/next. */
@Composable
private fun LargeLayout(ui: WidgetUi) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(ui, (WidgetSizeBucket.LARGE_MIN_HEIGHT_DP - 24f).dp)
        Spacer(GlanceModifier.width(12.dp))
        Column(
            modifier = GlanceModifier.defaultWeight().fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = GlanceModifier.clickable(ui.openApp)) {
                TitleText(ui.lines.title, 15.sp, maxLines = 2)
                ui.lines.subtitle?.let { SubtitleText(it, 13.sp) }
            }
            Spacer(GlanceModifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.showSkip) {
                    SkipButton(R.drawable.widget_ic_previous, ui.previousLabel, ui.previous, 38.dp)
                    Spacer(GlanceModifier.width(8.dp))
                }
                PlayButton(ui, 46.dp)
                if (ui.showSkip) {
                    Spacer(GlanceModifier.width(8.dp))
                    SkipButton(R.drawable.widget_ic_next, ui.nextLabel, ui.next, 38.dp)
                }
            }
        }
    }
}

/** The cover (or a placeholder tile), opening the app. */
@Composable
private fun Cover(ui: WidgetUi, size: Dp) {
    val modifier = GlanceModifier.size(size).cornerRadius(12.dp).clickable(ui.openApp)
    val bitmap = ui.cover
    if (bitmap != null) {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = ui.coverLabel,
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
        return
    }
    Box(
        modifier = modifier.background(ImageProvider(R.drawable.widget_bg_cover)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(ui.coverIcon),
            contentDescription = ui.coverLabel,
            modifier = GlanceModifier.size(size * 0.5f),
            colorFilter = ColorFilter.tint(ColorProvider(WidgetOnSurfaceVariant)),
        )
    }
}

/** The raspberry play/pause circle. */
@Composable
private fun PlayButton(ui: WidgetUi, size: Dp) {
    Box(
        modifier = GlanceModifier
            .size(size)
            .cornerRadius(size / 2)
            .background(ImageProvider(R.drawable.widget_bg_play))
            .clickable(ui.playPause),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(if (ui.playing) R.drawable.widget_ic_pause else R.drawable.widget_ic_play),
            contentDescription = if (ui.playing) ui.pauseLabel else ui.playLabel,
            modifier = GlanceModifier.size(size * 0.55f),
            colorFilter = ColorFilter.tint(ColorProvider(Color.White)),
        )
    }
}

/** A previous/next circle. */
@Composable
private fun SkipButton(@DrawableRes icon: Int, label: String, action: Action, size: Dp) {
    Box(
        modifier = GlanceModifier
            .size(size)
            .cornerRadius(size / 2)
            .background(ImageProvider(R.drawable.widget_bg_button))
            .clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(icon),
            contentDescription = label,
            modifier = GlanceModifier.size(size * 0.55f),
            colorFilter = ColorFilter.tint(ColorProvider(WidgetOnSurface)),
        )
    }
}

@Composable
private fun TitleText(text: String, fontSize: TextUnit, maxLines: Int) {
    Text(
        text = text,
        style = TextStyle(color = ColorProvider(WidgetOnSurface), fontSize = fontSize, fontWeight = FontWeight.Bold),
        maxLines = maxLines,
    )
}

@Composable
private fun SubtitleText(text: String, fontSize: TextUnit) {
    Text(
        text = text,
        style = TextStyle(color = ColorProvider(WidgetOnSurfaceVariant), fontSize = fontSize),
        maxLines = 1,
    )
}
