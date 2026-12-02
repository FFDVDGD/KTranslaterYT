package icu.nullptr.polyglot.youtube

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import icu.nullptr.polyglot.kiss.KissPlayer
import icu.nullptr.polyglot.module
import icu.nullptr.polyglot.util.findMethodExact
import icu.nullptr.polyglot.util.hookAfter
import icu.nullptr.polyglot.util.logD
import icu.nullptr.polyglot.util.logI
import icu.nullptr.polyglot.util.logW
import icu.nullptr.polyglot.util.toMethod
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.result.MethodData
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.abs

object PlaybackHook : BaseHook {
    override val name = "PlaybackHook"
    override val totalHooks = 2

    private const val SEEK_AD_ERROR = "Attempting to seek during an ad or non-seekable video"
    private const val SEEK_SOURCE_UNKNOWN = "SEEK_SOURCE_UNKNOWN"
    private const val PLAYER_RESPONSE_MODEL =
        "com.google.android.libraries.youtube.innertube.model.player.PlayerResponseModel"
    private val videoIdPattern = Regex("^[A-Za-z0-9_-]{11}$")

    @Volatile private var activeDirectorRef: WeakReference<Any>? = null
    @Volatile private var activeDirectorStatus: String? = null
    @Volatile private var activeProbe: DirectorProbe? = null
    @Volatile private var activeSeekMethod: Method? = null
    @Volatile private var activeSeekSource: Any? = null

    fun snapshotDirectorState(target: MutableMap<String, Any?>) {
        activeDirectorRef?.takeIf { it.get() != null }?.let { target["directorRef"] = it }
        activeDirectorStatus?.let { target["directorStatus"] = it }
    }

    fun restoreDirectorState(directorRefObj: Any?, status: String?) {
        val ref = directorRefObj as? WeakReference<*> ?: return
        val instance = ref.get() ?: return
        val probe = activeProbe ?: return
        val seekMethod = activeSeekMethod ?: return
        val seekSource = activeSeekSource ?: return
        val effectiveStatus = status ?: "VIDEO_PLAYING"
        val typedRef = WeakReference(instance)
        activeDirectorRef = typedRef
        activeDirectorStatus = effectiveStatus
        KissPlayer.onDirectorStage(createController(typedRef, effectiveStatus, probe, seekMethod, seekSource), effectiveStatus)
    }

    private fun createController(
        reference: WeakReference<Any>,
        status: String,
        probe: DirectorProbe,
        seekMethod: Method,
        seekSource: Any,
    ): KissPlayer.DirectorController = KissPlayer.DirectorController(
        read = { hintPositionMs, hintMediaId, hintDurationMs, hintSpeed ->
            val current = reference.get() ?: return@DirectorController null
            probe.read(current, status, hintPositionMs, hintMediaId, hintDurationMs, hintSpeed)
        },
        seekTo = { position ->
            reference.get()?.let {
                runCatching { seekMethod.invoke(it, position, seekSource) == true }.getOrDefault(false)
            } == true
        },
        onSeekConfirmed = { position ->
            reference.get()?.let { probe.calibrateTimeWithTarget(it, position) }
        },
    )

    override fun install(dexkit: DexKitBridge): Int {
        var installed = 0
        if (installMediaSessionHook()) installed++
        if (installDirectorHook(dexkit)) installed++
        logI(name, "Installed $installed/$totalHooks playback hook(s)")
        return installed
    }

    private fun installMediaSessionHook(): Boolean {
        val setPlaybackState = runCatching {
            MediaSession::class.java.findMethodExact("setPlaybackState", PlaybackState::class.java)
        }.getOrElse {
            logW(name, "Unable to resolve MediaSession.setPlaybackState", it)
            return false
        }
        val setMetadata = runCatching {
            MediaSession::class.java.findMethodExact("setMetadata", MediaMetadata::class.java)
        }.getOrNull()

        hookAfter(setPlaybackState) { chain, _ ->
            val state = chain.getArg(0) as? PlaybackState ?: return@hookAfter
            KissPlayer.onMediaPlaybackState(state)
        }
        if (setMetadata != null) {
            hookAfter(setMetadata) { chain, _ ->
                val metadata = chain.getArg(0) as? MediaMetadata ?: return@hookAfter
                KissPlayer.onMediaMetadata(metadata)
            }
        }
        logD(name, "Hooked Android MediaSession playback state and metadata")
        return true
    }

    private fun installDirectorHook(dexkit: DexKitBridge): Boolean {
        val seekData = dexkit.findMethod {
            matcher {
                returnType("boolean")
                usingEqStrings(SEEK_AD_ERROR)
            }
        }.singleOrNull { it.isMethod && it.paramCount >= 2 && it.paramTypeNames[0] == "long" }
            ?: run {
                logW(name, "LocalDirector seek method not found")
                return false
            }

        val seekMethod = seekData.toMethod()
        val seekSource = seekMethod.parameterTypes[1].enumConstants
            ?.singleOrNull { (it as Enum<*>).name == SEEK_SOURCE_UNKNOWN }
            ?: run {
                logW(name, "SeekSource.$SEEK_SOURCE_UNKNOWN enum constant not found")
                return false
            }

        val directorData = seekData.declaredClass ?: return false
        val loader = module.hostClassLoader
        val directorClass = directorData.getInstance(loader)
        val stageMethods = resolveStageMethods(directorData, loader)
        if (stageMethods.isEmpty()) {
            logW(name, "LocalDirector VideoStage setter not found on ${directorClass.name}")
            return false
        }

        val probe = DirectorProbe.create(directorData, directorClass, seekData)
        activeProbe = probe
        activeSeekMethod = seekMethod
        activeSeekSource = seekSource

        for (stageMethod in stageMethods) {
            hookAfter(stageMethod) { chain, _ ->
                val receiver = chain.thisObject ?: return@hookAfter
                val status = (chain.getArg(0) as? Enum<*>)?.name ?: return@hookAfter
                if (status == "NEW") return@hookAfter
                val reference = WeakReference(receiver)
                activeDirectorRef = reference
                activeDirectorStatus = status
                val controller = createController(reference, status, probe, seekMethod, seekSource)
                KissPlayer.onDirectorStage(controller, status)
            }
        }

        hookAfter(seekMethod) { chain, result ->
            if (result != true) return@hookAfter
            val position = chain.getArg(0) as? Long ?: return@hookAfter
            val receiver = chain.thisObject
            if (receiver != null) probe.calibrateTimeWithTarget(receiver, position)
            KissPlayer.onNativeSeek(position.coerceAtLeast(0L))
        }

        logD(
            name,
            "Hooked ${directorClass.name} (stage=${stageMethods.joinToString { it.name }}, " +
                "seek=${seekMethod.name}, idCandidates=${probe.idCandidates.size}, " +
                "timeCandidates=${probe.timeCandidates.size}, rateCandidates=${probe.rateCandidates.size}, " +
                "response=${probe.responseMethod?.name})",
        )
        return true
    }

    private fun resolveStageMethods(directorData: ClassData, loader: ClassLoader): List<Method> {
        val candidates = directorData.methods.filter { method ->
            method.isMethod &&
                !Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
                method.returnTypeName == "void" &&
                method.paramCount == 1
        }

        val byStageEnum = candidates.filter { method ->
            val paramClass = runCatching { method.paramTypes.firstOrNull()?.getInstance(loader) }.getOrNull()
                ?: return@filter false
            if (!paramClass.isEnum) return@filter false
            val names = paramClass.enumConstants?.map { (it as Enum<*>).name }?.toSet() ?: return@filter false
            "NEW" in names && "INTERSTITIAL_PLAYING" in names && "ENDED" in names
        }
        if (byStageEnum.isEmpty()) return emptyList()

        val writers = byStageEnum.filter { method ->
            val stageTypeName = method.paramTypeNames[0]
            method.usingFields.any { usage ->
                usage.usingType == FieldUsingType.Write &&
                    usage.field.declaredClassName == directorData.name &&
                    usage.field.typeName == stageTypeName
            }
        }
        val selected = writers.ifEmpty { byStageEnum }
        return selected.map { it.toMethod() }.distinctBy { it.name }
    }

    private class DirectorProbe(
        val idCandidates: List<Method>,
        val timeCandidates: List<Method>,
        val rateCandidates: List<Method>,
        val responseMethod: Method?,
        private val durationCandidates: List<Method>,
    ) {
        @Volatile private var pinnedId: Method? = null
        @Volatile private var pinnedTime: Method? = null
        @Volatile private var pinnedRate: Method? = rateCandidates.singleOrNull()
        @Volatile private var pinnedDuration: Method? = durationCandidates.singleOrNull()
        private var lastTimeSamples: Map<Method, Long> = emptyMap()
        private var lastSampleAtMs = 0L

        fun calibrateTimeWithTarget(instance: Any, targetMs: Long) {
            if (targetMs < 500L || timeCandidates.size <= 1) return
            val match = timeCandidates
                .mapNotNull { method ->
                    val value = invokeLong(method, instance) ?: return@mapNotNull null
                    if (value < 0) return@mapNotNull null
                    method to abs(value - targetMs)
                }
                .filter { it.second <= 2_500L }
                .minByOrNull { it.second }
                ?.first
            if (match != null) pinnedTime = match
        }

        fun read(
            instance: Any,
            status: String,
            hintPositionMs: Long?,
            hintMediaId: String?,
            hintDurationMs: Long,
            hintSpeed: Float?,
        ): KissPlayer.Playback? {
            val videoId = resolveVideoId(instance, hintMediaId) ?: return null
            val durationMs = resolveDurationMs(instance, hintDurationMs)
            val positionMs = resolvePositionMs(instance, hintPositionMs, durationMs, status == "ENDED")
            val speed = resolveRate(instance, hintSpeed)
            return KissPlayer.Playback(
                id = videoId,
                positionMs = positionMs,
                durationMs = durationMs,
                speed = speed,
                ad = status == "INTERSTITIAL_PLAYING",
                ended = status == "ENDED",
            )
        }

        private fun resolveVideoId(instance: Any, hintMediaId: String?): String? {
            pinnedId?.let { pinned ->
                val value = invokeString(pinned, instance)
                if (value != null && videoIdPattern.matches(value)) {
                    if (hintMediaId == null || value == hintMediaId) return value
                }
            }
            var fallback: String? = null
            var fallbackMethod: Method? = null
            for (method in idCandidates) {
                val value = invokeString(method, instance) ?: continue
                if (!videoIdPattern.matches(value)) continue
                if (hintMediaId != null && value == hintMediaId) {
                    pinnedId = method
                    return value
                }
                if (fallback == null) {
                    fallback = value
                    fallbackMethod = method
                }
            }
            if (fallbackMethod != null && pinnedId == null) {
                pinnedId = fallbackMethod
            }
            return fallback ?: hintMediaId?.takeIf { videoIdPattern.matches(it) }
        }

        private fun resolveDurationMs(instance: Any, hintDurationMs: Long): Long {
            val response = responseMethod?.let { runCatching { it.invoke(instance) }.getOrNull() }
            if (response != null) {
                pinnedDuration?.let { method ->
                    val value = invokeLong(method, response)
                    if (value != null && value > 0L) return value
                }
                var best: Long? = null
                var bestMethod: Method? = null
                for (method in durationCandidates) {
                    val value = invokeLong(method, response) ?: continue
                    if (value !in 1_000L..86_400_000L) continue
                    if (hintDurationMs > 0L && abs(value - hintDurationMs) <= 2_000L) {
                        pinnedDuration = method
                        return value
                    }
                    if (best == null) {
                        best = value
                        bestMethod = method
                    }
                }
                if (best != null) {
                    if (pinnedDuration == null) pinnedDuration = bestMethod
                    return best
                }
            }
            return hintDurationMs.coerceAtLeast(0L)
        }

        private fun resolvePositionMs(
            instance: Any,
            hintPositionMs: Long?,
            durationMs: Long,
            ended: Boolean,
        ): Long {
            pinnedTime?.let { method ->
                val value = invokeLong(method, instance)
                if (value != null && value >= 0L) return value
            }

            if (timeCandidates.size == 1) {
                pinnedTime = timeCandidates[0]
                return invokeLong(timeCandidates[0], instance)?.coerceAtLeast(0L)
                    ?: hintPositionMs?.coerceAtLeast(0L)
                    ?: 0L
            }

            val samples = LinkedHashMap<Method, Long>(timeCandidates.size)
            for (method in timeCandidates) {
                val value = invokeLong(method, instance) ?: continue
                if (value >= 0L) samples[method] = value
            }

            if (hintPositionMs != null && hintPositionMs >= 500L) {
                val matched = samples.entries
                    .filter { (_, value) ->
                        (ended || durationMs <= 0L || abs(value - durationMs) > 500L || abs(hintPositionMs - durationMs) <= 1_000L) &&
                            abs(value - hintPositionMs) <= 2_500L
                    }
                    .minByOrNull { abs(it.value - hintPositionMs) }
                if (matched != null) {
                    pinnedTime = matched.key
                    return matched.value
                }
            }

            val now = android.os.SystemClock.uptimeMillis()
            if (lastTimeSamples.isNotEmpty() && now - lastSampleAtMs in 300L..4_000L) {
                val elapsed = now - lastSampleAtMs
                val advancing = samples.entries.filter { (method, value) ->
                    val prev = lastTimeSamples[method] ?: return@filter false
                    val delta = value - prev
                    delta in (elapsed / 5)..(elapsed * 5) &&
                        (durationMs <= 0L || value <= durationMs + 1_000L)
                }.minByOrNull { it.value }
                if (advancing != null) {
                    pinnedTime = advancing.key
                    return advancing.value
                }
            }
            if (samples.isNotEmpty()) {
                lastTimeSamples = samples
                lastSampleAtMs = now
            }

            return hintPositionMs?.coerceAtLeast(0L)
                ?: samples.values.firstOrNull { durationMs <= 0L || it <= durationMs }
                ?: 0L
        }

        private fun resolveRate(instance: Any, hintSpeed: Float?): Float {
            if (hintSpeed != null && hintSpeed in 0.25f..4.0f) {
                if (pinnedRate == null && rateCandidates.size > 1) {
                    pinnedRate = rateCandidates.firstOrNull { method ->
                        val value = invokeFloat(method, instance)
                        value != null && abs(value - hintSpeed) < 0.01f
                    }
                }
                return hintSpeed
            }
            pinnedRate?.let { method ->
                val value = invokeFloat(method, instance)
                if (value != null && value in 0.25f..4.0f) return value
            }
            for (method in rateCandidates) {
                val value = invokeFloat(method, instance) ?: continue
                if (value in 0.25f..4.0f) return value
            }
            return 1f
        }

        private fun invokeString(method: Method, instance: Any): String? =
            runCatching { method.invoke(instance) as? String }.getOrNull()

        private fun invokeLong(method: Method, instance: Any): Long? =
            runCatching { method.invoke(instance) as? Long }.getOrNull()

        private fun invokeFloat(method: Method, instance: Any): Float? =
            runCatching { method.invoke(instance) as? Float }.getOrNull()

        companion object {
            fun create(
                directorData: ClassData,
                directorClass: Class<*>,
                seekData: MethodData,
            ): DirectorProbe {
                val seekInvokeNames = seekData.invokes.map { "${it.declaredClassName}#${it.methodName}" }.toSet()

                val responseData = directorData.methods.firstOrNull { method ->
                    method.isMethod &&
                        !Modifier.isStatic(method.modifiers) &&
                        method.paramCount == 0 &&
                        method.returnTypeName == PLAYER_RESPONSE_MODEL
                } ?: directorData.methods.firstOrNull { method ->
                    method.isMethod &&
                        !Modifier.isStatic(method.modifiers) &&
                        method.paramCount == 0 &&
                        "${method.declaredClassName}#${method.methodName}" in seekInvokeNames &&
                        method.returnType?.methods?.any {
                            it.isMethod && !Modifier.isStatic(it.modifiers) && it.paramCount == 0 && it.returnTypeName == "long"
                        } == true
                }
                val responseMethod = responseData?.let { runCatching { it.toMethod() }.getOrNull() }
                val responseTypeName = responseData?.returnTypeName

                val durationCandidates = responseMethod?.returnType?.let { returnType ->
                    (if (returnType.isInterface) returnType.methods else returnType.declaredMethods)
                        .filter { method ->
                            !Modifier.isStatic(method.modifiers) &&
                                !method.isSynthetic &&
                                method.parameterCount == 0 &&
                                method.returnType == java.lang.Long.TYPE
                        }
                        .onEach { it.isAccessible = true }
                        .sortedByDescending { "${it.declaringClass.name}#${it.name}" in seekInvokeNames }
                } ?: emptyList()

                val directorMethodDataByName = directorData.methods
                    .filter { it.isMethod && it.paramCount == 0 }
                    .associateBy { it.methodName }

                val idCandidates = directorClass.declaredMethods
                    .filter { method ->
                        !Modifier.isStatic(method.modifiers) &&
                            !method.isSynthetic &&
                            method.parameterCount == 0 &&
                            method.returnType == String::class.java &&
                            method.name != "toString"
                    }
                    .onEach { it.isAccessible = true }
                    .sortedByDescending { method ->
                        val data = directorMethodDataByName[method.name]
                        when {
                            responseTypeName != null && data?.invokes?.any { it.declaredClassName == responseTypeName } == true -> 2
                            data?.invokes?.any { it.returnTypeName == "java.lang.String" } == true -> 1
                            else -> 0
                        }
                    }

                val timeCandidates = directorClass.declaredMethods
                    .filter { method ->
                        !Modifier.isStatic(method.modifiers) &&
                            !method.isSynthetic &&
                            method.parameterCount == 0 &&
                            method.returnType == java.lang.Long.TYPE
                    }
                    .onEach { it.isAccessible = true }
                    .sortedByDescending { "${it.declaringClass.name}#${it.name}" in seekInvokeNames }

                val rateCandidates = directorClass.declaredMethods
                    .filter { method ->
                        !Modifier.isStatic(method.modifiers) &&
                            !method.isSynthetic &&
                            method.parameterCount == 0 &&
                            method.returnType == java.lang.Float.TYPE
                    }
                    .onEach { it.isAccessible = true }

                return DirectorProbe(
                    idCandidates = idCandidates,
                    timeCandidates = timeCandidates,
                    rateCandidates = rateCandidates,
                    responseMethod = responseMethod,
                    durationCandidates = durationCandidates,
                )
            }
        }
    }
}
