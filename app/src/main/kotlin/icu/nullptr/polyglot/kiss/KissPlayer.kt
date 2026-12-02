package icu.nullptr.polyglot.kiss

import android.graphics.Rect
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import icu.nullptr.polyglot.util.logW
import icu.nullptr.polyglot.youtube.settings.activityOrNull
import icu.nullptr.polyglot.youtube.settings.resourceEntryName
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal object KissPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val captionWindows = WeakHashMap<View, Unit>()
    private val translatedCues = LinkedHashMap<String, CueEntry>()

    private var activeCaption: CueEntry? = null
    private var isBilingual = false
    private var displayOrder = "original-first"
    private var overlay: Overlay? = null

    private var director: DirectorController? = null
    private var videoId: String? = null
    private var title: String? = null
    private var durationMs = 0L
    private var speed = 1f
    private var playingAd = false
    private var ended = false
    private var playbackMode = PlaybackMode.PAUSED

    private var anchorPositionMs = 0L
    private var anchorAtElapsed = 0L

    private var lastMediaPlaybackState: PlaybackState? = null
    private var lastMediaMetadata: MediaMetadata? = null
    private var mediaSessionState = PlaybackState.STATE_NONE
    private var mediaSessionPositionMs = -1L
    private var mediaSessionUpdatedAtElapsed = 0L
    private var mediaSessionSpeed: Float? = null
    private var mediaSessionMediaId: String? = null
    private var mediaSessionDurationMs = 0L

    private var lastDirectorPositionMs = -1L
    private var lastDirectorMovedAtUptime = 0L

    private var track: Track? = null
    private var cues: JSONArray? = null
    private var captionRequested = false

    fun attach(anchor: View, shorts: Boolean = false, button: View? = null) {
        if (!anchor.isAttachedToWindow || overlay?.anchor === anchor) return
        val activity = anchor.context.activityOrNull() ?: return
        val parent = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val player = if (shorts) anchor else generateSequence(anchor) { it.parent as? View }
            .firstOrNull { it.context.resourceEntryName(it.id) in setOf("player_view", "player_view_container", "watch_player") }
            ?: return
        val web = runCatching { KissWebView(activity, player = true, onPlayerMessage = ::receive) }.getOrElse {
            logW("KissPlayer", "Unable to create the KISS overlay", it)
            return
        }
        overlay?.close()
        val active = Overlay(anchor, player, parent, web, shorts, button)
        overlay = active
        parent.addView(web, FrameLayout.LayoutParams(1, 1))
        active.start()
        web.load("watch")
    }

    fun toggleMenu(button: View) {
        overlay?.takeIf { it.button === button }?.toggleMenu()
    }

    fun onMediaPlaybackState(state: PlaybackState) = onMain {
        lastMediaPlaybackState = state
        val prevMode = playbackMode
        val prevSpeed = speed
        val prevPos = currentPositionMs()

        mediaSessionState = state.state
        mediaSessionPositionMs = state.position
        mediaSessionUpdatedAtElapsed = state.lastPositionUpdateTime.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
        if (state.playbackSpeed in 0.25f..4.0f) {
            mediaSessionSpeed = state.playbackSpeed
            speed = state.playbackSpeed
        }

        val nextMode = when (state.state) {
            PlaybackState.STATE_PLAYING -> PlaybackMode.PLAYING
            PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> PlaybackMode.BUFFERING
            else -> PlaybackMode.PAUSED
        }
        playbackMode = nextMode
        if (nextMode == PlaybackMode.PLAYING && ended) ended = false

        val liveMediaPos = mediaSessionLivePositionMs()
        val directorSnapshot = readDirector(hintPositionMs = liveMediaPos)
        val resolvedPos = directorSnapshot?.positionMs ?: liveMediaPos ?: prevPos
        anchorAt(resolvedPos)

        val posChanged = abs(resolvedPos - prevPos) > 150L
        if (prevMode != playbackMode || prevSpeed != speed || posChanged) {
            overlay?.sendPlaybackState(includePosition = true)
        }
        overlay?.syncDriftTimer()
    }

    fun onMediaMetadata(metadata: MediaMetadata) = onMain {
        lastMediaMetadata = metadata
        val nextDuration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val nextTitle = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
        val nextMediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { it.length == 11 }

        var changed = false
        if (nextMediaId != null) mediaSessionMediaId = nextMediaId
        if (nextDuration > 0L) {
            mediaSessionDurationMs = nextDuration
            if (durationMs != nextDuration) {
                durationMs = nextDuration
                changed = true
            }
        }
        if (nextTitle != null && title != nextTitle) {
            title = nextTitle
            changed = true
        }
        if (changed) {
            overlay?.sendMetadata()
        }
    }

    fun onDirectorStage(controller: DirectorController, status: String) = onMain {
        director = controller
        val prevAd = playingAd
        val prevEnded = ended
        val prevMode = playbackMode

        playingAd = status == "INTERSTITIAL_PLAYING"
        ended = status == "ENDED"
        if (ended) playbackMode = PlaybackMode.PAUSED

        val snapshot = readDirector(hintPositionMs = mediaSessionLivePositionMs())
        if (snapshot != null) {
            anchorAt(snapshot.positionMs)
        }
        if (prevAd != playingAd) requestCaptionRedraw()
        if (prevAd != playingAd || prevEnded != ended || prevMode != playbackMode) {
            overlay?.sendPlaybackState(includePosition = true)
        }
        overlay?.syncDriftTimer()
    }

    fun onNativeSeek(positionMs: Long) = onMain {
        val target = positionMs.coerceAtLeast(0L)
        anchorAt(target)
        overlay?.sendSeek(target)
    }

    fun track(key: String, language: String, isAsr: Boolean) = onMain {
        readDirector(hintPositionMs = mediaSessionLivePositionMs())
        val next = Track(key, language, isAsr)
        if (next == track) return@onMain
        if (track != null) cues = null
        track = next
        clearTranslatedCaptions()
        overlay?.sendTimeline()
    }

    fun timeline(events: JSONArray) = onMain {
        readDirector(hintPositionMs = mediaSessionLivePositionMs())
        cues = events
        overlay?.sendTimeline()
    }

    fun measureCaption(
        view: View,
        textLists: List<MutableList<CharSequence>>,
        measure: () -> Any?,
    ): Any? {
        if (overlay?.player?.rootView !== view.rootView) return measure()
        captionWindows[view] = Unit
        if (playingAd || overlay?.cc?.isSelected == false) return measure()
        if (textLists.isEmpty() || (activeCaption == null && translatedCues.isEmpty())) return measure()

        val lineCount = textLists.minOf { it.size }
        if (lineCount <= 0) return measure()

        val lineKeys = Array(lineCount) { index ->
            var best = ""
            for (list in textLists) {
                val item: CharSequence = list[index] ?: continue
                val candidate = captionKey(item)
                if (candidate.length > best.length) best = candidate
            }
            best
        }
        val nonEmptyIndices = lineKeys.indices.filter { lineKeys[it].isNotEmpty() }
        if (nonEmptyIndices.isEmpty()) return measure()

        val nowMs = currentPositionMs()
        val replacements = resolveRowReplacements(textLists, lineKeys, nonEmptyIndices, nowMs)
            ?: return measure()

        // The host sizes and draws separate copies. Substitute matched rows once, keeping indices stable.
        val originals = textLists.map { list -> replacements.keys.map { it to list[it] } }
        return try {
            for (list in textLists) {
                for ((index, text) in replacements) {
                    list[index] = text
                }
            }
            measure()
        } finally {
            textLists.forEachIndexed { listIdx, list ->
                for ((index, original) in originals[listIdx]) {
                    list[index] = original
                }
            }
        }
    }

    fun syncOptions() = onMain {
        overlay?.sendSyncOptions()
    }

    fun snapshotAndDetachForHotReload(): HashMap<String, Any?> {
        val state = HashMap<String, Any?>()
        runOnMainBlocking {
            overlay?.let { active ->
                state["anchorView"] = WeakReference(active.anchor)
                state["anchorShorts"] = active.shorts
                active.button?.let { state["nativeButton"] = WeakReference(it) }
            }
            videoId?.let { state["videoId"] = it }
            title?.let { state["title"] = it }
            track?.let {
                state["trackKey"] = it.key
                state["trackLanguage"] = it.language
                state["trackAsr"] = it.asr
            }
            cues?.let { state["cuesJson"] = it.toString() }
            state["isBilingual"] = isBilingual
            state["displayOrder"] = displayOrder
            lastMediaPlaybackState?.let { state["mediaPlaybackState"] = it }
            lastMediaMetadata?.let { state["mediaMetadata"] = it }

            overlay?.close(keepNativeButton = true)
            overlay = null
            director = null
            activeCaption = null
            translatedCues.clear()
            captionWindows.clear()
        }
        return state
    }

    fun restoreFromHotReload(saved: Map<*, *>?) = onMain {
        if (saved == null) return@onMain
        (saved["isBilingual"] as? Boolean)?.let { isBilingual = it }
        (saved["displayOrder"] as? String)?.let { displayOrder = it }
        (saved["videoId"] as? String)?.let { videoId = it }
        (saved["title"] as? String)?.let { title = it }
        val trackKey = saved["trackKey"] as? String
        val trackLang = saved["trackLanguage"] as? String
        if (trackKey != null && trackLang != null) {
            track = Track(trackKey, trackLang, saved["trackAsr"] as? Boolean ?: false)
        }
        (saved["cuesJson"] as? String)?.let { raw ->
            cues = runCatching { JSONArray(raw) }.getOrNull()
        }
        (saved["mediaMetadata"] as? MediaMetadata)?.let { onMediaMetadata(it) }
        (saved["mediaPlaybackState"] as? PlaybackState)?.let { onMediaPlaybackState(it) }
    }

    private fun resolveRowReplacements(
        textLists: List<MutableList<CharSequence>>,
        lineKeys: Array<String>,
        nonEmptyIndices: List<Int>,
        nowMs: Long,
    ): Map<Int, CharSequence>? {
        if (nonEmptyIndices.size == 1) {
            val row = nonEmptyIndices[0]
            val tokens = extractTokens(textLists, row)
            val cue = findBestCue(lineKeys[row], tokens, nowMs) ?: return null
            return mapOf(row to cue.format(isBilingual, displayOrder))
        }

        val combinedKey = buildString {
            for (idx in nonEmptyIndices) append(lineKeys[idx])
        }
        val combinedTokens = HashSet<String>()
        for (idx in nonEmptyIndices) combinedTokens += extractTokens(textLists, idx)

        val perLine = nonEmptyIndices.map { row ->
            row to findBestCue(lineKeys[row], extractTokens(textLists, row), nowMs)
        }
        val distinctCues = perLine.mapNotNull { it.second }.distinctBy { "${it.start}:${it.end}" }

        if (distinctCues.size <= 1) {
            val singleCue = findBestCue(combinedKey, combinedTokens, nowMs) ?: distinctCues.firstOrNull() ?: return null
            val out = LinkedHashMap<Int, CharSequence>(nonEmptyIndices.size)
            val targetRows = if (perLine.all { it.second != null } || combinedKey in singleCue.source || singleCue.source in combinedKey) {
                nonEmptyIndices
            } else {
                perLine.filter { it.second != null }.map { it.first }.ifEmpty { nonEmptyIndices }
            }
            for (row in targetRows) {
                out[row] = if (row == targetRows.last()) singleCue.format(isBilingual, displayOrder) else ""
            }
            return out
        }

        // Multiple cues visible simultaneously (e.g. rolling 2-line caption): group consecutive rows per cue.
        val out = LinkedHashMap<Int, CharSequence>(nonEmptyIndices.size)
        var i = 0
        while (i < perLine.size) {
            val (row, cue) = perLine[i]
            if (cue == null) {
                i++
                continue
            }
            var j = i
            while (j + 1 < perLine.size && perLine[j + 1].second?.let { it.start == cue.start && it.end == cue.end } == true) {
                j++
            }
            for (k in i until j) out[perLine[k].first] = ""
            out[perLine[j].first] = cue.format(isBilingual, displayOrder)
            i = j + 1
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun findBestCue(key: String, tokens: Set<String>, nowMs: Long): CueEntry? {
        if (key.isEmpty()) return null
        val active = activeCaption
        var best: CueEntry? = null
        var bestScore = Long.MIN_VALUE

        fun evaluate(cue: CueEntry) {
            val timeDist = when {
                nowMs in cue.start..cue.end -> 0L
                nowMs < cue.start -> cue.start - nowMs
                else -> nowMs - cue.end
            }
            val maxWindow = if (nowMs == 0L) 15_000L else 8_000L
            if (timeDist > maxWindow) return

            val inWindow = timeDist <= 500L
            val isActive = active != null && cue.start == active.start && cue.end == active.end

            val score: Long = when {
                key == cue.source -> {
                    1_000_000L + (if (isActive && inWindow) 200_000L else if (inWindow) 100_000L else 0L) - timeDist
                }
                key in cue.source || cue.source in key -> {
                    val shorter = minOf(key.length, cue.source.length)
                    if (shorter < 4 && timeDist > 1_500L) return
                    val ratio = (shorter * 50_000L) / maxOf(key.length, cue.source.length)
                    500_000L + (if (isActive && inWindow) 200_000L else if (inWindow) 100_000L else 0L) + ratio - timeDist
                }
                timeDist <= 1_200L -> {
                    val overlapScore = computeFuzzyOverlapScore(key, tokens, cue)
                    if (overlapScore <= 0L) return
                    200_000L + (if (isActive) 80_000L else 0L) + overlapScore - timeDist
                }
                else -> return
            }

            if (score > bestScore) {
                bestScore = score
                best = cue
            }
        }

        if (active != null) evaluate(active)
        for (cue in translatedCues.values) {
            evaluate(cue)
        }
        return best
    }

    private fun computeFuzzyOverlapScore(key: String, tokens: Set<String>, cue: CueEntry): Long {
        if (tokens.isNotEmpty() && cue.tokens.isNotEmpty()) {
            var shared = 0
            for (token in tokens) {
                if (token in cue.tokens) shared++
            }
            if (shared > 0) {
                val minCount = minOf(tokens.size, cue.tokens.size)
                val ratio = (shared * 100) / minCount
                if (shared >= 2 || ratio >= 40) {
                    return ratio * 500L + shared * 2_000L
                }
            }
        }
        val edge = maxOf(commonPrefixLen(key, cue.source), commonSuffixLen(key, cue.source))
        return if (edge >= 8) edge * 1_000L else 0L
    }

    private fun commonPrefixLen(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }

    private fun commonSuffixLen(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[a.length - 1 - i] == b[b.length - 1 - i]) i++
        return i
    }

    private fun extractTokens(textLists: List<MutableList<CharSequence>>, row: Int): Set<String> {
        var best: CharSequence = ""
        for (list in textLists) {
            val item: CharSequence = list[row] ?: continue
            if (item.length > best.length) best = item
        }
        return tokenize(best)
    }

    private fun tokenize(text: CharSequence): Set<String> {
        val tokens = HashSet<String>()
        val sb = StringBuilder()
        for (ch in text) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
            } else if (sb.isNotEmpty()) {
                if (sb.length >= 2) tokens += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.length >= 2) tokens += sb.toString()
        return tokens
    }

    private fun parseCueEntry(obj: JSONObject): CueEntry? {
        val rawSource = obj.optString("source")
        val source = captionKey(rawSource)
        val translation = obj.optString("translation").trim()
        if (source.isEmpty() || translation.isEmpty()) return null
        return CueEntry(
            start = obj.getLong("start"),
            end = obj.getLong("end"),
            source = source,
            tokens = tokenize(rawSource),
            rawSource = rawSource,
            translation = translation,
        )
    }

    private fun readDirector(hintPositionMs: Long? = null): Playback? {
        val currentDirector = director ?: return null
        val snapshot = runCatching {
            currentDirector.read(hintPositionMs, mediaSessionMediaId, mediaSessionDurationMs, mediaSessionSpeed)
        }.getOrElse {
            logW("KissPlayer", "Could not read the native playback controller", it)
            director = null
            null
        } ?: return null

        if (snapshot.id != videoId) {
            onVideoChanged(snapshot.id)
        }
        if (snapshot.durationMs > 0L) durationMs = snapshot.durationMs
        if (snapshot.speed in 0.25f..4.0f && mediaSessionSpeed == null) speed = snapshot.speed
        playingAd = snapshot.ad
        ended = snapshot.ended

        if (snapshot.positionMs != lastDirectorPositionMs) {
            lastDirectorPositionMs = snapshot.positionMs
            lastDirectorMovedAtUptime = SystemClock.uptimeMillis()
        }
        return snapshot
    }

    private fun onVideoChanged(nextVideoId: String) {
        videoId = nextVideoId
        track = null
        cues = null
        captionRequested = false
        lastDirectorPositionMs = -1L
        lastDirectorMovedAtUptime = 0L
        anchorAt(0L)
        clearTranslatedCaptions()
        overlay?.sendTimeline()
    }

    private fun anchorAt(positionMs: Long) {
        anchorPositionMs = positionMs.coerceAtLeast(0L)
        anchorAtElapsed = SystemClock.elapsedRealtime()
    }

    private fun mediaSessionLivePositionMs(): Long? {
        if (mediaSessionPositionMs < 0L || mediaSessionUpdatedAtElapsed <= 0L) return null
        var pos = mediaSessionPositionMs
        if (mediaSessionState == PlaybackState.STATE_PLAYING) {
            val elapsed = (SystemClock.elapsedRealtime() - mediaSessionUpdatedAtElapsed).coerceAtLeast(0L)
            pos += (elapsed * (mediaSessionSpeed ?: 1f)).toLong()
        }
        return pos.coerceAtLeast(0L)
    }

    private fun currentPositionMs(): Long {
        var pos = anchorPositionMs
        if (playbackMode == PlaybackMode.PLAYING && !ended && anchorAtElapsed > 0L) {
            val elapsed = (SystemClock.elapsedRealtime() - anchorAtElapsed).coerceAtLeast(0L)
            pos += (elapsed * speed).toLong()
        }
        if (durationMs > 0L) pos = pos.coerceAtMost(durationMs)
        return pos.coerceAtLeast(0L)
    }

    private fun reconcileFromDirector() {
        val active = overlay ?: return
        if (!active.isVisible) return

        val prevId = videoId
        val prevMode = playbackMode
        val prevAnchor = currentPositionMs()
        val snapshot = readDirector(hintPositionMs = mediaSessionLivePositionMs()) ?: return

        // Fallback for muted inline playback / Shorts where MediaSession may not report state.
        if (mediaSessionState == PlaybackState.STATE_NONE ||
            (playbackMode != PlaybackMode.PLAYING && SystemClock.uptimeMillis() - lastDirectorMovedAtUptime < 1_200L)
        ) {
            val inferredPlaying = !snapshot.ended && SystemClock.uptimeMillis() - lastDirectorMovedAtUptime < 1_200L
            playbackMode = if (inferredPlaying) PlaybackMode.PLAYING else PlaybackMode.PAUSED
        }

        val drift = abs(snapshot.positionMs - prevAnchor)
        if (snapshot.id != prevId || prevMode != playbackMode || drift > 250L) {
            anchorAt(snapshot.positionMs)
            active.sendPlaybackState(includePosition = true)
        }
    }

    private fun captionKey(text: CharSequence) = text.filter(Char::isLetterOrDigit).toString().lowercase()

    private fun clearTranslatedCaptions() {
        val hadAny = activeCaption != null || translatedCues.isNotEmpty()
        activeCaption = null
        translatedCues.clear()
        if (hadAny) requestCaptionRedraw()
    }

    private fun requestCaptionRedraw() {
        captionWindows.keys.forEach { view ->
            if (view.isAttachedToWindow) {
                view.requestLayout()
                view.invalidate()
            }
        }
    }

    private fun receive(message: JSONObject) {
        val active = overlay ?: return
        when (message.optString("type")) {
            "ready" -> active.sendFullState()
            "controls" -> {
                active.controlsAvailable = message.optBoolean("available")
                active.syncNativeButton()
            }
            "seek" -> message.optLong("timeMs", -1).takeIf { it >= 0 }?.let { target ->
                val sought = runCatching { director?.seekTo?.invoke(target) == true }.getOrElse { error ->
                    logW("KissPlayer", "Native seek failed", error)
                    false
                }
                if (sought) {
                    director?.onSeekConfirmed?.invoke(target)
                    anchorAt(target)
                    active.sendSeek(target)
                }
            }
            "captions" -> active.cc?.performClick()
            "ensureCaptions" -> if (!captionRequested && cues == null && active.cc?.isSelected == false) {
                captionRequested = true
                active.cc?.performClick()
            }
            "displaySetting" -> {
                val nextBilingual = message.optBoolean("isBilingual", isBilingual)
                val nextOrder = message.optString("displayOrder", displayOrder)
                if (nextBilingual != isBilingual || nextOrder != displayOrder) {
                    isBilingual = nextBilingual
                    displayOrder = nextOrder
                    requestCaptionRedraw()
                }
            }
            "clearCaptions" -> {
                val msgVideoId = message.optString("videoId")
                if (msgVideoId.isEmpty() || msgVideoId == videoId) {
                    clearTranslatedCaptions()
                }
            }
            "cues" -> {
                if (message.optString("videoId") != videoId || message.optString("track") != track?.key.orEmpty()) return
                if (message.has("isBilingual")) isBilingual = message.optBoolean("isBilingual", isBilingual)
                if (message.has("displayOrder")) displayOrder = message.optString("displayOrder", displayOrder)
                val items = message.optJSONArray("items") ?: return
                val nowMs = currentPositionMs()
                var touchesCurrentWindow = false
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val entry = parseCueEntry(obj) ?: continue
                    val key = "${entry.start}:${entry.end}"
                    val previous = translatedCues.put(key, entry)
                    if (previous != entry && nowMs in (entry.start - 4_000L)..(entry.end + 4_000L)) {
                        touchesCurrentWindow = true
                    }
                }
                if (touchesCurrentWindow) requestCaptionRedraw()
            }
            "caption" -> {
                if (message.optString("videoId") != videoId || message.optString("track") != track?.key.orEmpty()) return
                val cueObj = message.optJSONObject("cue")
                val next = cueObj?.let(::parseCueEntry)
                if (next != null) {
                    translatedCues["${next.start}:${next.end}"] = next
                }
                val prev = activeCaption
                activeCaption = next
                // Only request redraw when a non-null cue changes/updates; never strip an outgoing cue
                // during gaps while YouTube is still displaying it (prevents English flash at cue end).
                if (next != null && next != prev) {
                    requestCaptionRedraw()
                }
            }
            "pause", "play" -> {
                val isPaused = playbackMode != PlaybackMode.PLAYING
                if (isPaused == (message.optString("type") == "play")) {
                    active.playPause?.performClick()
                }
            }
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private fun runOnMainBlocking(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
            return
        }
        val latch = CountDownLatch(1)
        main.post {
            try {
                action()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(2, TimeUnit.SECONDS) }
    }

    private enum class PlaybackMode { PAUSED, PLAYING, BUFFERING }
    private data class Track(val key: String, val language: String, val asr: Boolean)
    private data class CueEntry(
        val start: Long,
        val end: Long,
        val source: String,
        val tokens: Set<String>,
        val rawSource: String,
        val translation: String,
    ) {
        fun format(isBilingual: Boolean, displayOrder: String): String {
            if (!isBilingual) return translation
            return if (displayOrder == "translation-first") "$translation\n$rawSource" else "$rawSource\n$translation"
        }
    }

    data class Playback(
        val id: String,
        val positionMs: Long,
        val durationMs: Long,
        val speed: Float,
        val ad: Boolean,
        val ended: Boolean,
    )

    data class DirectorController(
        val read: (hintPositionMs: Long?, hintMediaId: String?, hintDurationMs: Long, hintSpeed: Float?) -> Playback?,
        val seekTo: (Long) -> Boolean,
        val onSeekConfirmed: (Long) -> Unit = {},
    )

    private class Overlay(
        val anchor: View,
        val player: View,
        private val parent: FrameLayout,
        private val web: KissWebView,
        val shorts: Boolean,
        val button: View?,
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val location = IntArray(2)
        private val base = IntArray(2)
        private val visible = Rect()
        private val density = parent.resources.displayMetrics.density

        private var closed = false
        private var geometryScheduled = false
        private var driftScheduled = false
        private var lastLeft = Int.MIN_VALUE
        private var lastTop = Int.MIN_VALUE
        private var lastWidth = -1
        private var lastHeight = -1
        private var lastPlayerHeight = -1f
        private var lastControlsTop = Float.NaN
        private var lastControlsBottom = Float.NaN
        private var lastControlsRight = Float.NaN
        private var lastCcSelected: Boolean? = null

        var isVisible = false
            private set
        var controlsAvailable = false

        val cc: View? get() = if (shorts) null else anchor
        val playPause: View?
            get() = player.findViewById(
                player.resources.getIdentifier(
                    if (shorts) "reel_play_pause_button" else "player_control_play_pause_replay_button",
                    "id",
                    player.context.packageName,
                ),
            )

        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scheduleGeometrySync()
        }

        private val geometrySync = Runnable {
            geometryScheduled = false
            if (!closed) applyGeometryAndVisibility()
        }

        private val driftReconcile = object : Runnable {
            override fun run() {
                driftScheduled = false
                if (closed || !isVisible) return
                reconcileFromDirector()
                syncDriftTimer()
            }
        }

        fun start() {
            player.addOnAttachStateChangeListener(this)
            if (anchor !== player) anchor.addOnAttachStateChangeListener(this)
            player.addOnLayoutChangeListener(layoutListener)
            parent.addOnLayoutChangeListener(layoutListener)
            button?.addOnLayoutChangeListener(layoutListener)
            player.viewTreeObserver.addOnPreDrawListener(this)
            scheduleGeometrySync()
        }

        fun syncNativeButton() {
            button?.let {
                it.visibility = if (controlsAvailable) anchor.visibility else View.GONE
                it.isEnabled = anchor.isEnabled
                it.alpha = anchor.alpha
            }
        }

        override fun onPreDraw(): Boolean {
            if (closed) return true
            syncNativeButton()

            val currentCc = cc?.isSelected
            if (currentCc != lastCcSelected) {
                lastCcSelected = currentCc
                if (currentCc == false) requestCaptionRedraw()
                if (isVisible && currentCc != null) {
                    web.playerState(JSONObject().put("cc", currentCc))
                }
            }

            val shownNow = computeShown()
            if (shownNow != isVisible) {
                scheduleGeometrySync()
                return true
            }
            if (shownNow) {
                parent.getLocationInWindow(base)
                player.getLocationInWindow(location)
                val left = (location[0] - base[0]).coerceAtLeast(0)
                val top = (location[1] - base[1]).coerceAtLeast(0)
                val height = (parent.height - top).coerceAtLeast(1)
                if (left != lastLeft || top != lastTop || player.width != lastWidth || height != lastHeight ||
                    player.height / density != lastPlayerHeight
                ) {
                    scheduleGeometrySync()
                }
            }
            return true
        }

        private fun computeShown(): Boolean =
            player.isAttachedToWindow &&
                player.isShown &&
                player.getGlobalVisibleRect(visible) &&
                visible.width() >= parent.width / 2

        private fun scheduleGeometrySync() {
            if (closed || geometryScheduled) return
            geometryScheduled = true
            web.post(geometrySync)
        }

        private fun applyGeometryAndVisibility() {
            if (!player.isAttachedToWindow) {
                close()
                return
            }
            val shown = computeShown()
            val visibilityChanged = shown != isVisible
            isVisible = shown
            web.visibility = if (shown) View.VISIBLE else View.GONE
            if (!shown) {
                syncDriftTimer()
                return
            }

            parent.getLocationInWindow(base)
            player.getLocationInWindow(location)
            val left = (location[0] - base[0]).coerceAtLeast(0)
            val top = (location[1] - base[1]).coerceAtLeast(0)
            val width = player.width.coerceAtLeast(1)
            val height = (parent.height - top).coerceAtLeast(1)

            if (left != lastLeft || top != lastTop || width != lastWidth || height != lastHeight) {
                lastLeft = left
                lastTop = top
                lastWidth = width
                lastHeight = height
                web.layoutParams = FrameLayout.LayoutParams(width, height).apply {
                    leftMargin = left
                    topMargin = top
                }
                web.bringToFront()
            }

            val payload = JSONObject()
            val playerHeight = player.height / density
            if (visibilityChanged || playerHeight != lastPlayerHeight) {
                lastPlayerHeight = playerHeight
                payload.put("playerHeight", playerHeight)
            }
            putControlPosition(payload, force = visibilityChanged)
            if (visibilityChanged) {
                readDirector(hintPositionMs = mediaSessionLivePositionMs())
                putPlaybackFields(payload, includePosition = true)
            }
            if (payload.length() > 0) {
                web.playerState(payload)
            }
            syncDriftTimer()
        }

        fun syncDriftTimer() {
            val shouldRun = !closed && isVisible &&
                (playbackMode == PlaybackMode.PLAYING || mediaSessionState == PlaybackState.STATE_NONE)
            if (shouldRun && !driftScheduled) {
                driftScheduled = true
                web.postDelayed(driftReconcile, DRIFT_RECONCILE_INTERVAL_MS)
            } else if (!shouldRun && driftScheduled) {
                driftScheduled = false
                web.removeCallbacks(driftReconcile)
            }
        }

        fun sendFullState() {
            readDirector(hintPositionMs = mediaSessionLivePositionMs())
            val payload = JSONObject().apply {
                putTimelineFields(this)
                putPlaybackFields(this, includePosition = true)
                title?.let { put("title", it) }
                if (player.height > 0) {
                    val h = player.height / density
                    lastPlayerHeight = h
                    put("playerHeight", h)
                }
                putControlPosition(this, force = true)
            }
            web.playerState(payload)
            syncDriftTimer()
        }

        fun sendTimeline() = web.playerState(
            JSONObject().apply {
                putTimelineFields(this)
                title?.let { put("title", it) }
            },
        )

        fun sendMetadata() = web.playerState(
            JSONObject().apply {
                title?.let { put("title", it) }
                if (durationMs > 0L) put("durationMs", durationMs)
            },
        )

        fun sendPlaybackState(includePosition: Boolean) = web.playerState(
            JSONObject().apply {
                putPlaybackFields(this, includePosition)
            },
        )

        fun sendSeek(position: Long) {
            web.playerState(JSONObject().put("positionMs", position).put("seeked", true))
        }

        fun sendSyncOptions() {
            web.playerState(JSONObject().put("syncOptions", true))
        }

        fun toggleMenu() = web.playerState(
            JSONObject().apply {
                putControlPosition(this, force = true)
                put("toggleMenu", true)
            },
        )

        private fun putTimelineFields(json: JSONObject) {
            json.put("videoId", videoId ?: JSONObject.NULL)
            json.put("shorts", shorts)
            json.put("nativeControls", button != null)
            json.put("track", track?.key ?: JSONObject.NULL)
            json.put("language", track?.language ?: "und")
            json.put("asr", track?.asr ?: false)
            json.put("cc", cc?.isSelected ?: (cues != null))
            cues?.let { json.put("cues", it) }
        }

        private fun putPlaybackFields(json: JSONObject, includePosition: Boolean) {
            json.put("cc", cc?.isSelected ?: (cues != null))
            if (includePosition) json.put("positionMs", currentPositionMs())
            json.put("durationMs", durationMs)
            json.put("speed", speed)
            json.put("ad", playingAd)
            json.put("ended", ended)
            json.put("paused", playbackMode == PlaybackMode.PAUSED)
            json.put("buffering", playbackMode == PlaybackMode.BUFFERING)
        }

        private fun putControlPosition(json: JSONObject, force: Boolean) {
            val native = button
            val top: Float
            val bottom: Float?
            val right: Float
            if (native == null) {
                top = 8f
                bottom = null
                right = 12f
            } else {
                if (!native.isShown || native.width == 0) return
                web.getLocationInWindow(base)
                native.getLocationInWindow(location)
                top = ((location[1] - base[1]) / density).coerceAtLeast(0f)
                bottom = ((location[1] + native.height - base[1]) / density).coerceAtLeast(0f)
                right = ((base[0] + web.width - location[0] - native.width) / density).coerceAtLeast(0f)
            }
            if (force || top != lastControlsTop) {
                lastControlsTop = top
                json.put("controlsTop", top)
            }
            if (bottom != null && (force || bottom != lastControlsBottom)) {
                lastControlsBottom = bottom
                json.put("controlsBottom", bottom)
            }
            if (force || right != lastControlsRight) {
                lastControlsRight = right
                json.put("controlsRight", right)
            }
        }

        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()

        fun close(keepNativeButton: Boolean = false) {
            if (closed) return
            closed = true
            isVisible = false
            geometryScheduled = false
            driftScheduled = false
            player.removeOnAttachStateChangeListener(this)
            anchor.removeOnAttachStateChangeListener(this)
            player.removeOnLayoutChangeListener(layoutListener)
            parent.removeOnLayoutChangeListener(layoutListener)
            button?.removeOnLayoutChangeListener(layoutListener)
            if (player.viewTreeObserver.isAlive) {
                player.viewTreeObserver.removeOnPreDrawListener(this)
            }
            if (keepNativeButton) {
                button?.setOnClickListener(null)
            } else {
                button?.visibility = View.GONE
            }
            web.removeCallbacks(geometrySync)
            web.removeCallbacks(driftReconcile)
            parent.removeView(web)
            web.destroy()
            if (overlay === this) {
                clearTranslatedCaptions()
                overlay = null
                captionWindows.clear()
            }
        }
    }

    private const val DRIFT_RECONCILE_INTERVAL_MS = 1_000L
}
