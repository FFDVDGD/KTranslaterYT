package icu.nullptr.polyglot.youtube.settings

import android.app.Activity
import icu.nullptr.polyglot.BuildConfig
import icu.nullptr.polyglot.kiss.KissOptions
import icu.nullptr.polyglot.module
import icu.nullptr.polyglot.util.logD
import icu.nullptr.polyglot.util.logW
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal class SettingsPageController(
    private val adapter: HostPreferenceAdapter,
) {
    private val kissEntries = WeakHashMap<Any, WeakReference<Activity>>()

    fun injectEntry(fragment: Any, resourceId: Int) {
        val rootScreen = adapter.preferenceScreenOrNull(fragment) ?: return
        val context = adapter.contextOrNull(rootScreen) ?: return
        val resourceEntryName = context.resourceEntryName(resourceId) ?: return
        if (resourceEntryName !in MAIN_SETTINGS_RESOURCES) return

        runCatching {
            val classLoader = rootScreen.javaClass.classLoader ?: module.hostClassLoader
            val classes = adapter.classesFor(classLoader)
            val activity = context.activityOrNull() ?: return
            val existingEntry = adapter.findPreferenceWithKey(rootScreen, KISS_ENTRY_KEY, classes)
            if (existingEntry != null) {
                kissEntries[existingEntry] = WeakReference(activity)
                return
            }

            val entry = adapter.createPreference(
                context = context,
                classes = classes,
                key = KISS_ENTRY_KEY,
                title = "KISS Translator",
                summary = null,
                icon = SettingsIcon.Entry,
                useIconLayout = true,
            )
            adapter.prepareOrderForTop(entry, context, classes.preference)

            if (adapter.addPreference(rootScreen, entry, classes.preference)) {
                kissEntries[entry] = WeakReference(activity)
                logD(TAG, "Injected KISS settings entry into $resourceEntryName")
            } else {
                logW(TAG, "Unable to add native settings entry into $resourceEntryName")
            }
        }.onFailure { e ->
            logW(TAG, "Unable to inject native settings entry into $resourceEntryName", e)
        }
    }

    fun dispatchPreferenceClick(preference: Any): Boolean {
        val activity = kissEntries[preference]?.get() ?: return false
        KissOptions.show(activity)
        return true
    }

    fun snapshotEntries(): ArrayList<Array<Any>> {
        val out = ArrayList<Array<Any>>()
        for ((pref, activityRef) in kissEntries) {
            if (activityRef.get() != null) {
                out.add(arrayOf(WeakReference(pref), activityRef))
            }
        }
        return out
    }

    fun restoreEntries(raw: Any?) {
        val items = raw as? List<*> ?: return
        for (item in items) {
            val pair = item as? Array<*> ?: continue
            if (pair.size < 2) continue
            val pref = (pair[0] as? WeakReference<*>)?.get() ?: continue
            val activity = (pair[1] as? WeakReference<*>)?.get() as? Activity ?: continue
            kissEntries[pref] = WeakReference(activity)
        }
    }

    private companion object {
        const val TAG = "SettingsPageController"
        const val KISS_ENTRY_KEY = "${BuildConfig.APPLICATION_ID}.settings"
    }
}
