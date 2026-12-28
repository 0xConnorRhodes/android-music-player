package com.connor.music_player.ui

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.connor.music_player.data.AgentSendDefaults
import com.connor.music_player.data.AgentSendPayload
import com.connor.music_player.data.AgentSendResult
import com.connor.music_player.data.newAgentSendId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/**
 * Voice-first Ask agent. Tapping the menu item starts recording right
 * away; cancelling ("type instead") opens the text composer with the
 * same song context. The send delivers the message to the configured
 * agent endpoint with the song the menu was opened for attached
 * (path, title, artist, album), so the message arrives as being
 * about that song.
 *
 * Recorder setup: MediaRecorder, MIC source, the same 10-minute cap
 * at which the clip auto-stops and sends. Container and encoder are
 * chosen per device ([RecordFormat.preferenceOrder]). The endpoint
 * transcribes the audio and composes the message from the transcript,
 * so a voice send carries an empty message field.
 */

/** One voice/composer session's captured song context: everything
 *  read at the moment the menu item was tapped. */
data class AgentCapture(
    val trackPath: String,
    val trackTitle: String,
    val trackArtist: String,
    val trackAlbum: String,
)

/** Phases of the voice sheet. The text composer is not a phase here:
 *  it is the player screen's composer state, reached by cancelling
 *  ("type instead"). */
enum class AskAgentPhase { IDLE, RECORDING, SENDING, SENT, ERROR }

/** Level-indicator poll interval. */
private const val LEVEL_TICK_MS = 100L

/** Encoder mimes the format probes ask about. */
internal val OPUS_MIME = "audio/opus"
internal val AAC_MIME = "audio/mp4a-latm"

/** The recorder surface the controller drives; [AgentVoiceRecorder]
 *  is the production implementation, tests substitute a fake. */
interface AgentClipRecorder {
    fun start(): java.io.File?
    fun stop()
    fun discard()
    fun file(): java.io.File?
    fun level(): Float
    val lastError: String?
    val capReached: Boolean
}

/**
 * The voice recorder: MIC source, the duration cap, with the
 * container/encoder/sample-rate triple chosen per device. Each format
 * in [RecordFormat.preferenceOrder] gets its own recorder and file: a
 * failed attempt releases the recorder and deletes its partial file,
 * and the next format is tried, so a device without OGG/Opus support
 * records AAC/AMR instead of crashing with "Invalid output format".
 * [start] returns the recording file, or null when every attempt
 * failed ([lastError] then holds the raw message of the last try).
 */
class AgentVoiceRecorder(private val context: Context) : AgentClipRecorder {
    private var rec: MediaRecorder? = null
    private var file: java.io.File? = null
    override var lastError: String? = null
        private set

    /** Set by the recorder's info listener at the duration cap;
     *  the controller polls it from its ticker. */
    @Volatile
    override var capReached: Boolean = false
        private set

    override fun start(): java.io.File? {
        lastError = null
        capReached = false
        val formats = RecordFormat.preferenceOrder(
            Build.VERSION.SDK_INT,
            opusEncoder = hasEncoder(OPUS_MIME),
            aacEncoder = hasEncoder(AAC_MIME),
        )
        var lastFailure: Exception? = null
        for ((index, format) in formats.withIndex()) {
            val out = java.io.File(
                context.cacheDir,
                "agent_send_rec_${System.currentTimeMillis()}_$index.${format.fileExtension}",
            )
            val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION") MediaRecorder()
            }
            try {
                r.setAudioSource(MediaRecorder.AudioSource.MIC)
                r.setOutputFormat(format.outputFormat)
                r.setAudioEncoder(format.audioEncoder)
                pickSampleRate(advertisedSampleRates(format.encoderMime))?.let {
                    r.setAudioSamplingRate(it)
                }
                r.setOutputFile(out.absolutePath)
                r.setMaxDuration(AgentSendDefaults.MAX_RECORD_MS.toInt())
                r.setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        capReached = true
                    }
                }
                r.prepare()
                r.start()
                rec = r
                file = out
                return out
            } catch (e: Exception) {
                lastFailure = e
                runCatching { r.release() }
                out.delete()
            }
        }
        lastError = lastFailure?.let { "${it.javaClass.simpleName}: ${it.message}" }
            ?: "no supported record format"
        return null
    }

    /** Stops and releases the recorder; the file is kept (send or
     *  discard is the controller's decision). Safe to call twice. */
    override fun stop() {
        rec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        rec = null
    }

    override fun discard() {
        file?.delete()
        file = null
    }

    override fun file(): java.io.File? = file?.takeIf { it.isFile && it.length() > 0 }

    /** Peak amplitude since the previous call, normalized 0f..1f. */
    override fun level(): Float {
        val r = rec ?: return 0f
        return runCatching { r.maxAmplitude }.getOrDefault(0) / 32767f
    }
}

/**
 * The voice state machine: record, cancel to the composer, stop and
 * send, error with retry (the same send_id - the endpoint dedupes on
 * it, so a retry after a lost response cannot double-send), and the
 * sent confirmation with the echoed transcript. Framework-free core:
 * recorder, clock, scope, and the send call are injected, so the
 * state machine is unit-testable end to end.
 */
class AskAgentController(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val recorderFactory: () -> AgentClipRecorder,
    private val send: suspend (AgentSendPayload) -> AgentSendResult,
    private val confirmMs: Long = AgentSendDefaults.CONFIRM_MS,
) {
    var phase by mutableStateOf(AskAgentPhase.IDLE)
        private set
    var capture by mutableStateOf<AgentCapture?>(null)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    /** What the endpoint echoed back; null when it sent no transcript
     *  field (the confirmation still shows, with the context only). */
    var transcript by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Captured context waiting for a RECORD_AUDIO grant. */
    var pendingCapture: AgentCapture? = null

    /** Confirmation ended (or the sheet was dismissed): close the
     *  sheet. Read before the state resets. */
    var onDone: (() -> Unit)? = null

    /** Recording cancelled ("type instead", or a failed recorder
     *  start): discard the audio, open the text composer with the
     *  same context; [String] is the raw error to show there. */
    var onComposer: ((AgentCapture, String?) -> Unit)? = null

    internal var sendId: String? = null
    internal var recorder: AgentClipRecorder? = null
    internal var lastPayload: AgentSendPayload? = null
    // The recording ticker and the sent-confirmation timer are
    // internal so tests can cancel them after reaching a phase.
    internal var ticker: Job? = null
    internal var confirmJob: Job? = null
    private var startedAt = 0L

    /** Tap: capture in hand, recording starts now. False when the
     *  recorder could not start - [onComposer] fires with the raw
     *  recorder error and the same capture. */
    fun start(captured: AgentCapture): Boolean {
        if (phase != AskAgentPhase.IDLE) return false
        capture = captured
        val rec = recorderFactory()
        val file = rec.start()
        if (file == null) {
            val raw = rec.lastError ?: "MediaRecorder failed to start"
            capture = null
            onComposer?.invoke(captured, raw)
            return false
        }
        recorder = rec
        sendId = newAgentSendId()
        transcript = null
        error = null
        elapsedMs = 0L
        level = 0f
        phase = AskAgentPhase.RECORDING
        startedAt = clock()
        ticker = scope.launch {
            while (phase == AskAgentPhase.RECORDING) {
                delay(LEVEL_TICK_MS)
                elapsedMs = clock() - startedAt
                level = recorder?.level() ?: 0f
                if (recorder?.capReached == true || elapsedMs >= AgentSendDefaults.MAX_RECORD_MS) {
                    stopAndSend()
                }
            }
        }
        return true
    }

    /** Primary action: stop the recorder, keep the file, POST it.
     *  The send_id was minted at recording start and never changes,
     *  so a retry after a lost response cannot double-send. */
    fun stopAndSend() {
        if (phase != AskAgentPhase.RECORDING) return
        ticker?.cancel()
        ticker = null
        val rec = recorder
        rec?.stop()
        val c = capture ?: return
        val payload = AgentSendPayload(
            sendId = sendId ?: newAgentSendId(),
            message = "",  // the endpoint composes the message from the transcript
            trackPath = c.trackPath,
            trackTitle = c.trackTitle,
            trackArtist = c.trackArtist,
            trackAlbum = c.trackAlbum,
            audioFile = rec?.file(),
        )
        lastPayload = payload
        dispatch(payload)
    }

    /** Error action: POST the kept recording again, same send_id. */
    fun retry() {
        val payload = lastPayload ?: return
        if (phase != AskAgentPhase.ERROR) return
        dispatch(payload)
    }

    private fun dispatch(payload: AgentSendPayload) {
        error = null
        phase = AskAgentPhase.SENDING
        confirmJob = scope.launch {
            when (val result = send(payload)) {
                is AgentSendResult.Success -> {
                    transcript = result.transcript
                    level = 0f
                    phase = AskAgentPhase.SENT
                    delay(confirmMs)
                    if (phase == AskAgentPhase.SENT) dismiss()
                }
                is AgentSendResult.Failure -> {
                    // Raw status + body verbatim; the recording is
                    // kept so Retry can resend it unchanged.
                    error = buildString {
                        result.httpCode?.let { append("HTTP $it - ") }
                        append(result.rawError)
                    }
                    phase = AskAgentPhase.ERROR
                }
            }
        }
    }

    /** Cancel ("type instead", and the error leg's typing fallback):
     *  discard the audio, keep the capture, open the composer. */
    fun cancelToComposer() {
        if (phase == AskAgentPhase.IDLE) return
        ticker?.cancel()
        ticker = null
        confirmJob?.cancel()
        confirmJob = null
        recorder?.stop()
        recorder?.discard()
        recorder = null
        val c = capture
        reset()
        // The typing fallback is the composer, unchanged: the composer
        // shows only the context.
        onComposer?.invoke(c ?: return, null)
    }

    /** Sheet closed without typing (back, scrim, confirmation
     *  timeout): discard everything. */
    fun dismiss() {
        if (phase == AskAgentPhase.IDLE) return
        ticker?.cancel()
        ticker = null
        confirmJob?.cancel()
        confirmJob = null
        recorder?.stop()
        recorder?.discard()
        recorder = null
        reset()
        onDone?.invoke()
    }

    /** Leaving composition with a recorder alive: release it, discard
     *  the clip, no callbacks (the screen is gone either way). */
    fun dispose() {
        ticker?.cancel()
        ticker = null
        confirmJob?.cancel()
        confirmJob = null
        recorder?.stop()
        recorder?.discard()
        recorder = null
        reset()
    }

    private fun reset() {
        phase = AskAgentPhase.IDLE
        capture = null
        transcript = null
        error = null
        elapsedMs = 0L
        level = 0f
        lastPayload = null
        sendId = null
    }
}

/**
 * The recording sheet: a bottom sheet sized to its content (never
 * scrolling) - the captured song context, the elapsed time and level
 * indicator, "Stop and send" as the primary action, and Cancel
 * labeled "type instead". A failed send keeps the sheet up with the
 * RAW error and offers Retry (same send_id) and the typing fallback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskAgentRecordingSheet(controller: AskAgentController) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            // A send in flight cannot be cancelled from the sheet.
            if (controller.phase != AskAgentPhase.SENDING) controller.dismiss()
        },
        sheetState = sheetState,
    ) {
        AskAgentSheetContent(controller)
    }
}

/** The sheet's body, content-sized (never scrolling). Also rendered
 *  directly by the unit tests, without the modal window around it. */
@Composable
fun AskAgentSheetContent(controller: AskAgentController) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
    ) {
        // Captured context: the song the message is about, visible
        // the whole time.
        AgentContextRow(controller.capture)
        Spacer(Modifier.height(16.dp))

        when (controller.phase) {
            AskAgentPhase.RECORDING, AskAgentPhase.SENDING -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xFF8E1F1F)),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Recording", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatElapsed(controller.elapsedMs),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Spacer(Modifier.height(12.dp))
                LevelIndicator(controller.level)
            }
            AskAgentPhase.SENT -> {
                Text("Sent", style = MaterialTheme.typography.titleMedium)
                controller.transcript?.let { t ->
                    Spacer(Modifier.height(4.dp))
                    Text("\"$t\"", style = MaterialTheme.typography.bodyMedium)
                }
            }
            AskAgentPhase.ERROR -> {
                Text(
                    controller.error ?: "",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AskAgentPhase.IDLE -> {}
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (controller.phase) {
                AskAgentPhase.RECORDING -> {
                    TextButton(onClick = { controller.cancelToComposer() }) {
                        Text("type instead")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { controller.stopAndSend() }) { Text("Stop and send") }
                }
                AskAgentPhase.SENDING -> {
                    TextButton(enabled = false, onClick = {}) { Text("type instead") }
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = false, onClick = {}) { Text("Sending…") }
                }
                AskAgentPhase.ERROR -> {
                    TextButton(onClick = { controller.cancelToComposer() }) {
                        Text("type instead")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { controller.retry() }) { Text("Retry") }
                }
                else -> {}
            }
        }
    }
}

/** The captured song context: title, artist, album (the same context
 *  the send attaches). */
@Composable
private fun AgentContextRow(capture: AgentCapture?) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            capture?.trackTitle ?: "",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            listOfNotNull(
                capture?.trackArtist?.takeIf { it.isNotBlank() },
                capture?.trackAlbum?.takeIf { it.isNotBlank() },
            ).joinToString(" - "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "The message is about this song.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The Ask agent composer: one fixed panel, the captured song context
 * at the top, the message field below, and Cancel / Send. Sized to
 * its content, never scrollable. A failed send keeps the composer
 * open with the RAW server error shown (never a sanitized message)
 * and the draft intact, so Send can be retried as-is.
 *
 * [send] performs the actual POST (the player screen wires it to
 * [com.connor.music_player.data.sendToAgent] with the configured
 * endpoint and token; tests pass a fake). The composer is the
 * fallback path of the voice-first flow: [initialError] carries the
 * raw permission/recorder error when it opened as a fallback, shown
 * where a failed send's raw error appears.
 */
@Composable
fun AgentComposer(
    capture: AgentCapture,
    initialError: String? = null,
    onDismiss: () -> Unit,
    send: suspend (AgentSendPayload) -> AgentSendResult,
) {
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember(initialError) { mutableStateOf(initialError) }

    Dialog(
        onDismissRequest = { if (!sending) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                AgentContextRow(capture)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Message your agent") },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { e ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        e,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = !sending,
                        onClick = onDismiss,
                    ) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = !sending && draft.isNotBlank(),
                        onClick = {
                            val payload = AgentSendPayload(
                                sendId = newAgentSendId(),
                                message = draft.trim(),
                                trackPath = capture.trackPath,
                                trackTitle = capture.trackTitle,
                                trackArtist = capture.trackArtist,
                                trackAlbum = capture.trackAlbum,
                            )
                            sending = true
                            error = null
                            scope.launch {
                                val result = send(payload)
                                sending = false
                                when (result) {
                                    is AgentSendResult.Success -> onDismiss()
                                    is AgentSendResult.Failure -> error = result.rawError
                                }
                            }
                        },
                    ) { Text(if (sending) "Sending…" else "Send") }
                }
            }
        }
    }
}

/** Live level meter: one bar per band, heights following the polled
 *  mic amplitude. */
@Composable
private fun LevelIndicator(level: Float) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics { contentDescription = "Recording level" },
    ) { drawBars(level) }
}

private fun DrawScope.drawBars(level: Float) {
    val bars = 28
    val gap = 3.dp.toPx()
    val w = (size.width - gap * (bars - 1)) / bars
    val mid = size.height / 2
    val clamped = level.coerceIn(0f, 1f)
    for (i in 0 until bars) {
        // Deterministic per-bar wobble driven by the level itself, so
        // the meter visibly moves as the amplitude changes.
        val wobble = abs(sin(i * 12.9898 + clamped * 78.233)).toFloat()
        val h = size.height * (0.10f + 0.90f * clamped * (0.55f + 0.45f * wobble))
        drawRoundRect(
            color = Color(0xFF8E1F1F),
            topLeft = Offset(i * (w + gap), mid - h / 2),
            size = Size(w, h),
            cornerRadius = CornerRadius(w / 2, w / 2),
        )
    }
}

internal fun formatElapsed(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
