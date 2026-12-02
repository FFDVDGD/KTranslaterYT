package icu.nullptr.polyglot.youtube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RelativeLayout
import icu.nullptr.polyglot.R
import icu.nullptr.polyglot.kiss.KissPlayer
import icu.nullptr.polyglot.module
import icu.nullptr.polyglot.util.findAndHookAfter
import icu.nullptr.polyglot.util.logW
import icu.nullptr.polyglot.youtube.settings.resourceEntryName
import icu.nullptr.polyglot.youtube.settings.resourceId
import org.luckypray.dexkit.DexKitBridge
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object PlayerControlsHook : BaseHook {
    override val name = "PlayerControlsHook"
    override val totalHooks = 1

    private val main = Handler(Looper.getMainLooper())
    private val trackedSubtitleButtons = WeakHashMap<View, Unit>()

    private val subtitleButtonAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.post { bindNativeButton(view) }
        }

        override fun onViewDetachedFromWindow(view: View) = Unit
    }

    override fun install(dexkit: DexKitBridge): Int {
        findAndHookAfter(
            clazz = ViewGroup::class.java,
            methodName = "addView",
            View::class.java,
            Integer.TYPE,
            ViewGroup.LayoutParams::class.java,
        ) { chain, _ ->
            val view = chain.getArg(0) as? View ?: return@findAndHookAfter
            if (view.id == View.NO_ID) return@findAndHookAfter
            when (view.context.resourceEntryName(view.id)) {
                "player_subtitle_button" -> {
                    trackSubtitleButton(view)
                    if (view.isAttachedToWindow) subtitleButtonAttachment.onViewAttachedToWindow(view)
                }
                "reel_watch_player" -> view.post { KissPlayer.attach(view, shorts = true) }
            }
        }
        return 1
    }

    fun cleanupForHotReload() {
        val cleanup = {
            for (view in trackedSubtitleButtons.keys.toList()) {
                runCatching { view.removeOnAttachStateChangeListener(subtitleButtonAttachment) }
            }
            trackedSubtitleButtons.clear()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup()
        } else {
            val latch = CountDownLatch(1)
            main.post {
                try { cleanup() } finally { latch.countDown() }
            }
            runCatching { latch.await(2, TimeUnit.SECONDS) }
        }
    }

    fun adoptLiveAnchor(anchor: View, shorts: Boolean, nativeButton: View?) {
        main.post {
            if (!anchor.isAttachedToWindow) return@post
            if (shorts) {
                KissPlayer.attach(anchor, shorts = true)
            } else {
                trackSubtitleButton(anchor)
                if (nativeButton != null && nativeButton.isAttachedToWindow) {
                    (nativeButton as? ImageView)?.setImageDrawable(
                        module.res.getDrawable(R.drawable.outline_translate_24, null),
                    )
                    nativeButton.setOnClickListener { KissPlayer.toggleMenu(it) }
                    KissPlayer.attach(anchor, button = nativeButton)
                } else {
                    bindNativeButton(anchor)
                }
            }
        }
    }

    private fun trackSubtitleButton(view: View) {
        view.removeOnAttachStateChangeListener(subtitleButtonAttachment)
        view.addOnAttachStateChangeListener(subtitleButtonAttachment)
        trackedSubtitleButtons[view] = Unit
    }

    private fun bindNativeButton(cc: View) {
        if (!cc.isAttachedToWindow) return
        val parent = cc.parent as? ViewGroup ?: return
        val tag = "${module.moduleApplicationInfo.packageName}.player_translate_button"
        val existing = (0 until parent.childCount).map(parent::getChildAt).firstOrNull { it.tag == tag }
        val button = existing as? ImageView ?: runCatching {
            val layoutId = parent.context.resourceId("youtube_controls_overlay_subtitle_button", "layout")
            val icon = if (layoutId != 0) LayoutInflater.from(parent.context).inflate(layoutId, parent, false) as ImageView
                else cc.javaClass.getConstructor(Context::class.java).newInstance(parent.context) as ImageView
            icon.apply {
                id = View.generateViewId()
                this.tag = tag
                visibility = View.GONE
                contentDescription = "KISS Translator"
                minimumWidth = cc.minimumWidth
                minimumHeight = cc.minimumHeight
                setPaddingRelative(cc.paddingStart, cc.paddingTop, cc.paddingEnd, cc.paddingBottom)
                background = cc.background?.constantState?.newDrawable()?.mutate()
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                imageTintList = (cc as? ImageView)?.imageTintList ?: ColorStateList.valueOf(Color.WHITE)
                isFocusable = true
            }
        }.getOrElse {
            logW(name, "Unable to create the native translation button", it)
            return
        }

        // Always re-bind drawable and click handler so hot-reloaded generations adopt existing buttons cleanly.
        button.setImageDrawable(module.res.getDrawable(R.drawable.outline_translate_24, null))
        button.setOnClickListener { KissPlayer.toggleMenu(it) }

        // Reuse PolyglotYT's layout: place a real sibling after CC and link the relative rules.
        val params = cc.layoutParams
        val ccRules = params as? RelativeLayout.LayoutParams
        if (parent is RelativeLayout && ccRules != null && ccRules.horizontalTarget() != button.id) {
            val target = ccRules.horizontalTarget()
                ?: (button.layoutParams as? RelativeLayout.LayoutParams)?.horizontalTarget()
                ?: listOf("player_overflow_button", "player_overflow_button_container", "new_player_overflow_button")
                    .firstNotNullOfOrNull { parent.context.resourceId(it, "id").takeIf { id -> parent.findViewById<View>(id) != null } }
                ?: return
            button.layoutParams = RelativeLayout.LayoutParams(ccRules).apply { setHorizontalTarget(target) }
            cc.layoutParams = RelativeLayout.LayoutParams(ccRules).apply { setHorizontalTarget(button.id) }
        } else if (existing == null) {
            button.layoutParams = runCatching {
                params.javaClass.getConstructor(params.javaClass).newInstance(params) as ViewGroup.LayoutParams
            }.getOrElse { ViewGroup.MarginLayoutParams(params) }
        }
        if (parent.indexOfChild(button) != parent.indexOfChild(cc) + 1) {
            if (button.parent === parent) parent.removeView(button)
            parent.addView(button, parent.indexOfChild(cc) + 1)
        }
        KissPlayer.attach(cc, button = button)
    }

    private fun RelativeLayout.LayoutParams.horizontalTarget(): Int? =
        listOf(RelativeLayout.START_OF, RelativeLayout.LEFT_OF).firstNotNullOfOrNull { getRule(it).takeIf { id -> id > 0 } }

    private fun RelativeLayout.LayoutParams.setHorizontalTarget(id: Int) {
        removeRule(RelativeLayout.START_OF)
        removeRule(RelativeLayout.LEFT_OF)
        addRule(RelativeLayout.START_OF, id)
    }
}
