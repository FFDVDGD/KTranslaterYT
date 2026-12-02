package icu.nullptr.polyglot.youtube

import android.view.View
import android.view.ViewGroup
import icu.nullptr.polyglot.kiss.KissPlayer
import icu.nullptr.polyglot.module
import icu.nullptr.polyglot.util.hook
import icu.nullptr.polyglot.util.hookAfter
import icu.nullptr.polyglot.util.logD
import icu.nullptr.polyglot.util.logI
import icu.nullptr.polyglot.util.logW
import icu.nullptr.polyglot.util.toConstructor
import icu.nullptr.polyglot.util.toMethod
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

object CaptionHook : BaseHook {
    override val name = "CaptionHook"
    override val totalHooks = 3

    private const val NON_DECREASING_SUBTITLE_TIME_ERROR =
        "subtitles are not given in non-decreasing start time order"
    private const val DISABLE_CAPTIONS_OPTION = "DISABLE_CAPTIONS_OPTION"
    private const val AUTO_TRANSLATE_CAPTIONS_OPTION = "AUTO_TRANSLATE_CAPTIONS_OPTION"
    private const val MENU_ITEM_CAPTIONS_KEY = "menu_item_captions"
    private const val EDITABLE_TYPE = "android.text.Editable"
    private const val SUBTITLE_WINDOW_VIEW_CLASS =
        "com.google.android.libraries.youtube.player.subtitles.ui.SubtitleWindowView"

    private val languageCodePattern = Regex("^[A-Za-z]{2,3}([_-][A-Za-z0-9]{2,8}){0,3}$")

    override fun install(dexkit: DexKitBridge): Int {
        var installed = 0
        if (installTimelineHook(dexkit)) installed++
        if (installCaptionMeasureHook(dexkit)) installed++
        if (installTrackSelectionHook(dexkit)) installed++
        logI(name, "Installed $installed/$totalHooks caption hook(s)")
        return installed
    }

    private fun installTimelineHook(dexkit: DexKitBridge): Boolean {
        val addLine = dexkit.findMethod {
            matcher {
                returnType("void")
                paramTypes("java.lang.CharSequence", "long", "long")
                usingEqStrings(NON_DECREASING_SUBTITLE_TIME_ERROR)
            }
        }.singleOrNull() ?: run {
            logW(name, "Caption timeline builder addLine method not found")
            return false
        }

        val builderClass = addLine.declaredClass ?: return false
        val buildMethodData = builderClass.methods.filter { method ->
            method.isMethod &&
                method.paramCount == 0 &&
                method.returnTypeName != "void" &&
                method.returnType?.hasAtLeastListFields(3) == true
        }.let { it.singleOrNull() ?: it.firstOrNull() } ?: run {
            logW(name, "Caption timeline build method not found on ${builderClass.name}")
            return false
        }

        val timelineClassData = buildMethodData.returnType ?: return false
        val loader = module.hostClassLoader
        val timelineClass = timelineClassData.getInstance(loader)
        val timelineListFields = timelineClass.nonStaticListFields()
        val decodeMethod = timelineClass.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                !method.isSynthetic &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == CharSequence::class.java &&
                CharSequence::class.java.isAssignableFrom(method.returnType)
        }?.apply { isAccessible = true }

        val documentBinding = resolveDocumentBinding(dexkit, timelineClassData, loader)
        if (documentBinding != null) {
            hookAfter(documentBinding.constructor) { chain, _ ->
                val windows = chain.getArg(0) as? List<*> ?: return@hookAfter
                val events = ArrayList<JSONObject>()
                windows.forEachIndexed { idx, item ->
                    if (item == null || !documentBinding.windowClass.isInstance(item)) return@forEachIndexed
                    val timeline = runCatching { documentBinding.timelineField.get(item) }.getOrNull()
                        ?: return@forEachIndexed
                    val windowId = documentBinding.windowIdField?.let {
                        runCatching { it.getInt(item) }.getOrNull()
                    } ?: idx
                    extractTimelineEvents(timeline, timelineListFields, decodeMethod, windowId, events)
                }
                if (events.isNotEmpty()) {
                    events.sortBy { it.getLong("tStartMs") }
                    KissPlayer.timeline(JSONArray(events))
                }
            }
            logD(
                name,
                "Hooked caption document ${documentBinding.constructor.declaringClass.name} " +
                    "(window=${documentBinding.windowClass.name}, timeline=${timelineClass.name})",
            )
            return true
        }

        // Fallback when YouTube omits or restructures the multi-window document wrapper.
        val buildMethod = buildMethodData.toMethod()
        hookAfter(buildMethod) { _, result ->
            if (result == null || !timelineClass.isInstance(result)) return@hookAfter
            val events = ArrayList<JSONObject>()
            extractTimelineEvents(result, timelineListFields, decodeMethod, 0, events)
            if (events.isNotEmpty()) {
                events.sortBy { it.getLong("tStartMs") }
                KissPlayer.timeline(JSONArray(events))
            }
        }
        logD(name, "Hooked caption timeline builder fallback ${buildMethod.declaringClass.name}#${buildMethod.name}")
        return true
    }

    private fun resolveDocumentBinding(
        dexkit: DexKitBridge,
        timelineClassData: ClassData,
        loader: ClassLoader,
    ): DocumentBinding? {
        val windowCandidates = dexkit.findClass {
            matcher {
                fields {
                    add { type = timelineClassData.name }
                }
            }
        }.filter { cls ->
            cls.name != timelineClassData.name &&
                cls.fields.any { !Modifier.isStatic(it.modifiers) && it.typeName == timelineClassData.name }
        }

        for (windowCandidate in windowCandidates) {
            val referencingClasses = LinkedHashMap<String, ClassData>()
            for (field in windowCandidate.fields) {
                for (reader in field.readers) {
                    reader.declaredClass?.let { referencingClasses[it.name] = it }
                }
            }
            for (method in windowCandidate.methods) {
                for (caller in method.callers) {
                    caller.declaredClass?.let { referencingClasses[it.name] = it }
                }
            }

            for (docCandidate in referencingClasses.values) {
                if (docCandidate.name == windowCandidate.name || docCandidate.name == timelineClassData.name) {
                    continue
                }
                if (!docCandidate.hasAtLeastListFields(1)) continue
                val ctorData = docCandidate.methods.firstOrNull { method ->
                    method.isConstructor && method.paramTypeNames == listOf("java.util.List")
                } ?: continue

                val windowClass = runCatching { windowCandidate.getInstance(loader) }.getOrNull() ?: continue
                val timelineClass = runCatching { timelineClassData.getInstance(loader) }.getOrNull() ?: continue
                val timelineField = windowClass.declaredFields.firstOrNull { field ->
                    !Modifier.isStatic(field.modifiers) && field.type == timelineClass
                }?.apply { isAccessible = true } ?: continue
                val windowIdField = windowClass.declaredFields.firstOrNull { field ->
                    !Modifier.isStatic(field.modifiers) && field.type == Integer.TYPE
                }?.apply { isAccessible = true }
                val ctor = runCatching { ctorData.toConstructor() }.getOrNull() ?: continue

                return DocumentBinding(
                    constructor = ctor,
                    windowClass = windowClass,
                    timelineField = timelineField,
                    windowIdField = windowIdField,
                )
            }
        }
        return null
    }

    private fun extractTimelineEvents(
        timeline: Any,
        listFields: List<Field>,
        decodeMethod: Method?,
        windowId: Int,
        out: MutableList<JSONObject>,
    ) {
        val lists = listFields.mapNotNull { field ->
            runCatching { field.get(timeline) as? List<*> }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        if (lists.size < 3) return

        val lines = lists.firstOrNull { list -> list.all { it is CharSequence } }
            ?: lists.firstOrNull { list -> list.any { it is CharSequence } }
            ?: return

        val matchingLongLists = lists.filter { list ->
            list !== lines && list.size == lines.size && list.all { it is Number }
        }
        val (starts, ends) = selectStartAndEndLists(matchingLongLists) ?: return

        val size = minOf(starts.size, ends.size, lines.size)
        for (index in 0 until size) {
            val start = (starts[index] as? Number)?.toLong() ?: continue
            val end = (ends[index] as? Number)?.toLong() ?: continue
            val raw = lines[index] ?: continue
            val decoded = if (decodeMethod != null && raw is CharSequence) {
                runCatching { decodeMethod.invoke(timeline, raw) }.getOrNull() ?: raw
            } else {
                raw
            }
            val line = (decoded as? CharSequence)?.toString()?.trim().orEmpty()
            if (line.isEmpty() || start < 0 || end <= start) continue
            out += JSONObject()
                .put("tStartMs", start)
                .put("dDurationMs", end - start)
                .put("wWinId", windowId)
                .put("segs", JSONArray().put(JSONObject().put("utf8", line)))
        }
    }

    private fun selectStartAndEndLists(candidates: List<List<*>>): Pair<List<*>, List<*>>? {
        if (candidates.size < 2) return null
        if (candidates.size == 2) return orderTimePair(candidates[0], candidates[1])

        var bestPair: Pair<List<*>, List<*>>? = null
        var bestScore = -1
        for (i in candidates.indices) {
            for (j in i + 1 until candidates.size) {
                val (s, e) = orderTimePair(candidates[i], candidates[j])
                var valid = 0
                var nonDecreasing = 0
                var prevStart = Long.MIN_VALUE
                for (k in s.indices) {
                    val start = (s[k] as? Number)?.toLong() ?: continue
                    val end = (e[k] as? Number)?.toLong() ?: continue
                    if (start >= 0 && end > start) valid++
                    if (start >= prevStart) nonDecreasing++
                    prevStart = start
                }
                val score = valid * 2 + nonDecreasing
                if (score > bestScore) {
                    bestScore = score
                    bestPair = s to e
                }
            }
        }
        return bestPair
    }

    private fun orderTimePair(first: List<*>, second: List<*>): Pair<List<*>, List<*>> {
        var firstBeforeSecond = 0
        var secondBeforeFirst = 0
        val count = minOf(first.size, second.size)
        for (i in 0 until count) {
            val a = (first[i] as? Number)?.toLong() ?: continue
            val b = (second[i] as? Number)?.toLong() ?: continue
            if (a <= b) firstBeforeSecond++ else secondBeforeFirst++
        }
        return if (firstBeforeSecond >= secondBeforeFirst) first to second else second to first
    }

    private fun installCaptionMeasureHook(dexkit: DexKitBridge): Boolean {
        val loader = module.hostClassLoader
        val renderTextMethods = dexkit.findMethod {
            matcher {
                returnType("void")
                paramTypes("java.lang.CharSequence")
            }
        }.filter { method ->
            method.isMethod &&
                !method.isConstructor &&
                method.declaredClass?.hasInstanceFieldTypeInHierarchy(EDITABLE_TYPE) == true
        }

        val candidates = LinkedHashMap<String, ClassData>()
        dexkit.getClassData(SUBTITLE_WINDOW_VIEW_CLASS)?.let { candidates[it.name] = it }
        for (renderMethod in renderTextMethods) {
            for (caller in renderMethod.callers) {
                caller.declaredClass?.let { candidates[it.name] = it }
            }
        }

        var hooked = 0
        val hookedNames = mutableListOf<String>()
        for (candidate in candidates.values) {
            val clazz = runCatching { candidate.getInstance(loader) }.getOrNull() ?: continue
            if (!View::class.java.isAssignableFrom(clazz)) continue
            val listFields = clazz.nonStaticListFieldsUpTo(ViewGroup::class.java)
            if (listFields.size < 2) continue
            val onMeasure = runCatching {
                clazz.getDeclaredMethod("onMeasure", Integer.TYPE, Integer.TYPE).apply { isAccessible = true }
            }.getOrNull() ?: continue

            hook(onMeasure) { chain ->
                val view = chain.thisObject as View
                val textLists = ArrayList<MutableList<CharSequence>>(2)
                for (field in listFields) {
                    val list = runCatching { field.get(view) as? MutableList<*> }.getOrNull() ?: continue
                    if (list.isNotEmpty() && list.any { it is CharSequence } && list.all { it == null || it is CharSequence }) {
                        @Suppress("UNCHECKED_CAST")
                        textLists += list as MutableList<CharSequence>
                    }
                }
                KissPlayer.measureCaption(view, textLists) { chain.proceed() }
            }
            hooked++
            hookedNames += clazz.name
        }

        if (hooked == 0) {
            logW(name, "No native caption window onMeasure target found")
            return false
        }
        logD(name, "Hooked native caption window measurement: ${hookedNames.joinToString()}")
        return true
    }

    private fun installTrackSelectionHook(dexkit: DexKitBridge): Boolean {
        val trackOptionMethod = dexkit.findMethod {
            matcher {
                returnType("boolean")
                usingEqStrings(AUTO_TRANSLATE_CAPTIONS_OPTION)
            }
        }.singleOrNull { it.isMethod && it.paramCount == 0 }
            ?: dexkit.findMethod {
                matcher {
                    returnType("boolean")
                    usingEqStrings(DISABLE_CAPTIONS_OPTION)
                }
            }.singleOrNull { it.isMethod && it.paramCount == 0 }
            ?: run {
                logW(name, "Caption track class not found")
                return false
            }

        val trackClassData = trackOptionMethod.declaredClass ?: return false
        val loader = module.hostClassLoader
        val trackClass = trackClassData.getInstance(loader)

        val sourceField = trackOptionMethod.usingFields
            .map { it.field }
            .firstOrNull {
                !Modifier.isStatic(it.modifiers) &&
                    it.declaredClassName == trackClassData.name &&
                    it.typeName == "java.lang.String"
            }?.let { runCatching { it.getFieldInstance(loader).apply { isAccessible = true } }.getOrNull() }

        val vssField = trackClassData.methods
            .filter { method -> method.usingStrings.any { it == "a." } }
            .flatMap { it.usingFields }
            .map { it.field }
            .firstOrNull {
                !Modifier.isStatic(it.modifiers) &&
                    it.declaredClassName == trackClassData.name &&
                    it.typeName == "java.lang.String" &&
                    it.fieldName != sourceField?.name
            }?.let { runCatching { it.getFieldInstance(loader).apply { isAccessible = true } }.getOrNull() }

        val targetField = trackClassData.methods
            .filter { method -> method.usingStrings.any { it == "tlang" } }
            .flatMap { it.usingFields }
            .map { it.field }
            .firstOrNull {
                !Modifier.isStatic(it.modifiers) &&
                    it.declaredClassName == trackClassData.name &&
                    it.typeName == "java.lang.String" &&
                    it.fieldName != sourceField?.name &&
                    it.fieldName != vssField?.name
            }?.let { runCatching { it.getFieldInstance(loader).apply { isAccessible = true } }.getOrNull() }

        val allStringFields = trackClass.nonStaticStringFields()
        var selectMethods = dexkit.findMethod {
            matcher {
                returnType("void")
                paramTypes(trackClassData.name)
                usingEqStrings(MENU_ITEM_CAPTIONS_KEY)
            }
        }.filter { it.isMethod && !Modifier.isAbstract(it.modifiers) }
            .map { it.toMethod() }
            .distinctBy { "${it.declaringClass.name}#${it.name}" }

        if (selectMethods.isEmpty()) {
            // Fallback: locate methods taking SubtitleTrack that call a helper referencing menu_item_captions.
            val captionMenuHelpers = dexkit.findMethod {
                matcher { usingEqStrings(MENU_ITEM_CAPTIONS_KEY) }
            }
            selectMethods = captionMenuHelpers
                .flatMap { it.callers }
                .filter {
                    it.isMethod &&
                        !Modifier.isAbstract(it.modifiers) &&
                        it.returnTypeName == "void" &&
                        it.paramTypeNames == listOf(trackClassData.name)
                }
                .map { it.toMethod() }
                .distinctBy { "${it.declaringClass.name}#${it.name}" }
        }

        if (selectMethods.isEmpty()) {
            logW(name, "Caption track selection method not found for ${trackClass.name}")
            return false
        }

        for (selected in selectMethods) {
            hookAfter(selected) { chain, _ ->
                val track = chain.getArg(0) ?: return@hookAfter
                val info = extractTrackInfo(track, sourceField, targetField, vssField, allStringFields)
                    ?: return@hookAfter
                KissPlayer.track(info.vssId, info.language, info.isAsr)
            }
        }
        logD(
            name,
            "Hooked caption track selection (${selectMethods.joinToString { "${it.declaringClass.name}#${it.name}" }}, " +
                "track=${trackClass.name}, src=${sourceField?.name}, dst=${targetField?.name}, vss=${vssField?.name})",
        )
        return true
    }

    private fun extractTrackInfo(
        track: Any,
        sourceField: Field?,
        targetField: Field?,
        vssField: Field?,
        allStringFields: List<Field>,
    ): TrackInfo? {
        val values = allStringFields.mapNotNull { field ->
            runCatching { field.get(track) as? String }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (values.any { it == DISABLE_CAPTIONS_OPTION || it == AUTO_TRANSLATE_CAPTIONS_OPTION }) {
            return null
        }

        val from = sourceField?.let { runCatching { it.get(track) as? String }.getOrNull()?.trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: values.firstOrNull { isLanguageCode(it) }

        val vss = vssField?.let { runCatching { it.get(track) as? String }.getOrNull()?.trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: values.firstOrNull { isVssId(it) }
            ?: from?.let { ".$it" }
            ?: return null

        val target = targetField?.let { runCatching { it.get(track) as? String }.getOrNull()?.trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: if (vss.startsWith("t.")) vss.substringAfterLast(".").takeIf { isLanguageCode(it) } else null

        val language = target
            ?: from
            ?: languageFromVssId(vss)
            ?: return null

        return TrackInfo(vssId = vss, language = language, isAsr = vss.startsWith("a."))
    }

    private fun isVssId(value: String): Boolean =
        (value.startsWith("a.") || value.startsWith(".") || value.startsWith("t.")) &&
            value.length in 3..48 &&
            !value.contains("://") &&
            !value.contains(' ')

    private fun isLanguageCode(value: String): Boolean =
        value.length <= 24 &&
            value != DISABLE_CAPTIONS_OPTION &&
            value != AUTO_TRANSLATE_CAPTIONS_OPTION &&
            languageCodePattern.matches(value) &&
            !value.equals("und", ignoreCase = true) &&
            !value.equals("asr", ignoreCase = true)

    private fun languageFromVssId(vss: String): String? {
        val candidate = when {
            vss.startsWith("a.") -> vss.substringAfter("a.")
            vss.startsWith(".") -> vss.substringAfter(".")
            vss.startsWith("t.") -> vss.substringAfterLast(".")
            else -> return null
        }.substringBefore('.')
        return candidate.takeIf { isLanguageCode(it) }
    }

    private fun ClassData.hasAtLeastListFields(count: Int): Boolean =
        fields.count { !Modifier.isStatic(it.modifiers) && it.typeName == "java.util.List" } >= count

    private fun ClassData.hasInstanceFieldTypeInHierarchy(typeName: String): Boolean {
        var current: ClassData? = this
        while (current != null) {
            if (current.fields.any { !Modifier.isStatic(it.modifiers) && it.typeName == typeName }) {
                return true
            }
            current = current.superClass
        }
        return false
    }

    private fun Class<*>.nonStaticListFields(): List<Field> =
        declaredFields.filter { !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type) }
            .onEach { it.isAccessible = true }

    private fun Class<*>.nonStaticListFieldsUpTo(stopClass: Class<*>): List<Field> {
        val fields = ArrayList<Field>()
        var current: Class<*>? = this
        while (current != null && current != stopClass && current != View::class.java && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (!Modifier.isStatic(field.modifiers) && List::class.java.isAssignableFrom(field.type)) {
                    field.isAccessible = true
                    fields += field
                }
            }
            current = current.superclass
        }
        return fields
    }

    private fun Class<*>.nonStaticStringFields(): List<Field> {
        val fields = ArrayList<Field>()
        var current: Class<*>? = this
        while (current != null && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (!Modifier.isStatic(field.modifiers) && field.type == String::class.java) {
                    field.isAccessible = true
                    fields += field
                }
            }
            current = current.superclass
        }
        return fields
    }

    private data class DocumentBinding(
        val constructor: java.lang.reflect.Constructor<*>,
        val windowClass: Class<*>,
        val timelineField: Field,
        val windowIdField: Field?,
    )

    private data class TrackInfo(
        val vssId: String,
        val language: String,
        val isAsr: Boolean,
    )
}
