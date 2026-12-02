package icu.nullptr.polyglot

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import icu.nullptr.polyglot.kiss.KissOptions
import icu.nullptr.polyglot.kiss.KissPlayer
import icu.nullptr.polyglot.util.DexKitRuntime
import icu.nullptr.polyglot.util.beginHotReloadHooks
import icu.nullptr.polyglot.util.findAndHookAfter
import icu.nullptr.polyglot.util.findClass
import icu.nullptr.polyglot.util.findConstructorExact
import icu.nullptr.polyglot.util.findMethodExact
import icu.nullptr.polyglot.util.finishHotReloadHooks
import icu.nullptr.polyglot.util.logE
import icu.nullptr.polyglot.util.logI
import icu.nullptr.polyglot.util.logW
import icu.nullptr.polyglot.youtube.CaptionHook
import icu.nullptr.polyglot.youtube.PlaybackHook
import icu.nullptr.polyglot.youtube.PlayerControlsHook
import icu.nullptr.polyglot.youtube.SettingsHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

lateinit var module: ModuleEntry

private const val TARGET_PACKAGE = "com.google.android.youtube"
private const val TAG = "ModuleEntry"

class ModuleEntry : XposedModule() {
    lateinit var hostVersionName: String
    lateinit var hostClassLoader: ClassLoader
    lateinit var res: Resources

    private val hookInstalled = AtomicBoolean(false)
    @Volatile
    private var hostApplication: WeakReference<Application>? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        if (param.processName != TARGET_PACKAGE) {
            if (apiVersion >= API_102) detach()
            return
        }

        module = this
        logI(TAG, "Loaded in framework $frameworkName API $apiVersion")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != TARGET_PACKAGE || !param.isFirstPackage) {
            if (apiVersion >= API_102) detach()
            return
        }
        hostClassLoader = param.classLoader
        installApplicationAttachHook()
        logI(TAG, "Application.attach hook installed")
    }

    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        logI(TAG, "Preparing hot reload in $TARGET_PACKAGE")
        val saved = HashMap<String, Any?>()
        hostApplication?.takeIf { it.get() != null }?.let { saved["application"] = it }
        if (::hostClassLoader.isInitialized) saved["hostClassLoader"] = hostClassLoader
        if (::hostVersionName.isInitialized) saved["hostVersionName"] = hostVersionName

        if (hookInstalled.get()) {
            runCatching { KissOptions.dismissForHotReload() }
                .onFailure { logW(TAG, "Failed to dismiss options dialog during hot reload", it) }
            runCatching { saved.putAll(KissPlayer.snapshotAndDetachForHotReload()) }
                .onFailure { logW(TAG, "Failed to snapshot KissPlayer during hot reload", it) }
            runCatching { PlayerControlsHook.cleanupForHotReload() }
                .onFailure { logW(TAG, "Failed to clean up PlayerControlsHook during hot reload", it) }
            runCatching { saved["settingsEntries"] = SettingsHook.snapshotEntries() }
                .onFailure { logW(TAG, "Failed to snapshot SettingsHook during hot reload", it) }
            runCatching { PlaybackHook.snapshotDirectorState(saved) }
                .onFailure { logW(TAG, "Failed to snapshot PlaybackHook during hot reload", it) }
        }

        param.setSavedInstanceState(saved)
        return true
    }

    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        if (param.processName != TARGET_PACKAGE) {
            if (apiVersion >= API_102) detach()
            return
        }

        module = this
        logI(TAG, "Hot reloaded in framework $frameworkName API $apiVersion (${param.oldHookHandles.size} prior hook(s))")
        beginHotReloadHooks(param.oldHookHandles)
        try {
            val saved = param.savedInstanceState as? Map<*, *>
            val application = (saved?.get("application") as? WeakReference<*>)?.get() as? Application
                ?: currentApplicationOrNull()
            val classLoader = saved?.get("hostClassLoader") as? ClassLoader
                ?: application?.classLoader

            if (application == null || classLoader == null) {
                logW(TAG, "Host Application not ready yet during hot reload; waiting for Application.attach")
                if (classLoader != null) hostClassLoader = classLoader
                installApplicationAttachHook()
                return
            }

            hostApplication = WeakReference(application)
            hostClassLoader = classLoader
            hookInstalled.set(true)

            installModuleRuntime(application, application, isHotReload = true)

            SettingsHook.restoreEntries(saved?.get("settingsEntries"))
            KissPlayer.restoreFromHotReload(saved)
            PlaybackHook.restoreDirectorState(saved?.get("directorRef"), saved?.get("directorStatus") as? String)

            val anchor = (saved?.get("anchorView") as? WeakReference<*>)?.get() as? View
            if (anchor != null && anchor.isAttachedToWindow) {
                val shorts = saved["anchorShorts"] as? Boolean ?: false
                val button = (saved["nativeButton"] as? WeakReference<*>)?.get() as? View
                PlayerControlsHook.adoptLiveAnchor(anchor, shorts, button)
            }
        } finally {
            val removed = finishHotReloadHooks()
            logI(TAG, "Hot reload finished ($removed obsolete hook(s) removed)")
        }
    }

    private fun installApplicationAttachHook() {
        findAndHookAfter(
            clazz = Application::class.java,
            methodName = "attach",
            Context::class.java,
        ) { chain, _ ->
            if (!hookInstalled.compareAndSet(false, true)) {
                return@findAndHookAfter
            }
            val application = chain.thisObject as Application
            val context = chain.getArg(0) as Context
            hostApplication = WeakReference(application)
            installModuleRuntime(application, context, isHotReload = false)
        }
    }

    private fun installModuleRuntime(application: Application, context: Context, isHotReload: Boolean) {
        val amClass = findClass("android.content.res.AssetManager", javaClass.classLoader!!)
        val am = amClass.findConstructorExact().newInstance() as AssetManager
        amClass.findMethodExact("addAssetPath", String::class.java)
            .invoke(am, moduleApplicationInfo.sourceDir)
        @Suppress("DEPRECATION")
        res = Resources(am, context.resources.displayMetrics, context.resources.configuration)

        val packageInfo = application.packageManager.getPackageInfo(TARGET_PACKAGE, 0)
        hostVersionName = packageInfo.versionName ?: ""
        val tag = "$TARGET_PACKAGE:${packageInfo.longVersionCode}"
        DexKitRuntime.use(application.packageCodePath) {
            logI(TAG, "DexKit bridge ready for $tag (hotReload=$isHotReload)")

            val hooks = listOf(
                SettingsHook,
                PlaybackHook,
                CaptionHook,
                PlayerControlsHook,
            )

            var successful = 0
            var total = 0
            for (hook in hooks) {
                total += hook.totalHooks
                runCatching {
                    successful += hook.install(it)
                }.onFailure { e ->
                    logE(TAG, "Error while installing hook ${hook.name}: ${e.message}")
                }
            }

            logI(TAG, "$successful/$total hooks installed successfully (hotReload=$isHotReload)")

            if (successful < total) {
                val text = res.getQuantityString(
                    R.plurals.hook_failed, total - successful, total - successful,
                )
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun currentApplicationOrNull(): Application? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()
}
