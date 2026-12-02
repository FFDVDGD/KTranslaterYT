package icu.nullptr.polyglot.kiss

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import android.widget.Toolbar
import icu.nullptr.polyglot.R
import icu.nullptr.polyglot.module
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object KissOptions {
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var activeDialog: WeakReference<Dialog>? = null
    @Volatile
    private var suppressingSync = false

    fun dismissForHotReload() {
        val dialog = activeDialog?.get() ?: return
        val dismiss = {
            suppressingSync = true
            try {
                if (dialog.isShowing) runCatching { dialog.dismiss() }
            } finally {
                suppressingSync = false
                activeDialog = null
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismiss()
        } else {
            val latch = CountDownLatch(1)
            main.post {
                try { dismiss() } finally { latch.countDown() }
            }
            runCatching { latch.await(2, TimeUnit.SECONDS) }
        }
    }

    @Suppress("DEPRECATION")
    fun show(activity: Activity, fragment: String? = null) {
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val window = dialog.window ?: return
        val toolbar = Toolbar(dialog.context).apply {
            val icon = TypedValue()
            context.theme.resolveAttribute(android.R.attr.homeAsUpIndicator, icon, true)
            setNavigationIcon(icon.resourceId)
            navigationContentDescription = module.res.getText(R.string.close_kiss_settings)
            setNavigationOnClickListener { dialog.dismiss() }
        }
        val content = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar, LinearLayout.LayoutParams(-1, (48 * resources.displayMetrics.density).toInt()))
        }
        fun applyTheme(dark: Boolean, background: Int, foreground: Int) {
            content.setBackgroundColor(background)
            toolbar.navigationIcon?.mutate()?.setTint(foreground)
            if (Build.VERSION.SDK_INT >= 30) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
            } else {
                window.statusBarColor = background
                window.navigationBarColor = background
                val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                val decor = window.decorView
                decor.systemUiVisibility = (decor.systemUiVisibility and mask.inv()) or (if (dark) 0 else mask)
            }
        }
        var dirty = false
        val web = runCatching {
            KissWebView(
                activity,
                onOptionsTheme = { theme ->
                    applyTheme(
                        theme.getBoolean("dark"),
                        Color.parseColor(theme.getString("background")),
                        Color.parseColor(theme.getString("foreground")),
                    )
                },
                onOptionsDirty = { dirty = true },
            )
        }.getOrElse {
            Toast.makeText(activity, "KISS Translator requires a current Android System WebView", Toast.LENGTH_LONG).show()
            return
        }
        web.setBackgroundColor(Color.TRANSPARENT)
        content.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(content)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
            content.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        dialog.setOnDismissListener {
            if (activeDialog?.get() === dialog) activeDialog = null
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
            if (dirty && !suppressingSync) KissPlayer.syncOptions()
        }
        activeDialog = WeakReference(dialog)
        dialog.show()
        val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        applyTheme(dark, if (dark) Color.BLACK else Color.WHITE, if (dark) Color.WHITE else Color.BLACK)
        content.requestApplyInsets()
        web.load("options.html${fragment?.let { "#$it" }.orEmpty()}")
    }
}
