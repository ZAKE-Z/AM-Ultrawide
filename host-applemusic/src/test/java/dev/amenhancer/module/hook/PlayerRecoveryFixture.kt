package dev.amenhancer.module.hook

import android.animation.Animator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Shader
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.amenhancer.host.applemusic.AppleMusicHostProfile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.robolectric.Robolectric
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Real Android objects with the same member shapes as the verified host contract. */
internal class PlayerRecoveryFixture {
    val activity = Robolectric.buildActivity(HostActivity::class.java).setup().get()
    val resources = activity.resources as LookupResources
    val context: Context = activity
    val root = FrameLayout(context)
    val paneRoot = FrameLayout(context)
    val slot = FrameLayout(context).apply { id = CONTAINER }
    val cover = FrameLayout(context).apply { id = CARD }
    val image = ImageView(context).apply { id = IMAGE }
    val background = Background(context).apply { id = BACKGROUND }
    val main = Main().apply { rootView = root }
    val pane = Pane().apply { rootView = paneRoot; parent = main }
    val scope = HookRegistrationScope()
    val hooks = Hooks()
    val contract = FragmentPlayerRecoveryContract(javaClass.classLoader!!, fixtureProfile())

    init {
        root.addView(background, FrameLayout.LayoutParams(400, 400))
        root.addView(paneRoot, FrameLayout.LayoutParams(400, 400))
        paneRoot.addView(slot, FrameLayout.LayoutParams(400, 400))
        slot.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        cover.addView(image, FrameLayout.LayoutParams(328, 328))
        activity.setContentView(root)
        layout()
    }

    fun layout(size: Int = 400) {
        root.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, size, size)
        slot.layout(0, 0, size, size)
        background.layout(0, 0, size, size)
    }

    fun installArtwork() {
        FragmentPlayerArtworkRecovery(contract, scope, hooks::register).install()
        scope.activate()
        hooks.after(contract.createView, main, result = root)
        hooks.after(contract.paneViewCreated, pane, arrayOf(paneRoot))
    }

    fun installBackground() {
        FragmentPlayerBackgroundRecovery(contract, scope, hooks::register).install()
        scope.activate()
    }

    fun draw() { root.viewTreeObserver.dispatchOnPreDraw() }
    fun resume() { hooks.after(contract.resume, main) }
    fun destroyPane() { hooks.before(contract.fragmentDestroyView, pane) }
    fun destroyMain() { hooks.before(contract.destroyView, main) }
    fun detachBackground() { hooks.after(contract.backgroundDetach, background) }
    fun attachBackground() {
        hooks.after(View::class.java.getDeclaredMethod("onAttachedToWindow"), background)
    }

    class HostActivity : Activity() {
        private var hostResources: LookupResources? = null
        override fun getResources(): Resources = hostResources
            ?: LookupResources(super.getResources()).also { hostResources = it }
    }

    class LookupResources(base: Resources) : Resources(base.assets, base.displayMetrics, base.configuration) {
        var identifiers = 0
        override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int {
            identifiers++
            return when (name) {
                "artwork_container" -> CONTAINER
                "fullplayerSongImage" -> CARD
                "artwork_image" -> IMAGE
                "background_layers" -> BACKGROUND
                else -> super.getIdentifier(name, defType, defPackage)
            }
        }
    }

    open class Fragment {
        var rootView: View? = null
        var parent: Fragment? = null
        var viewReads = 0
        var parentReads = 0
        fun view(): View? { viewReads++; return rootView }
        fun parentFragment(): Fragment? { parentReads++; return parent }
        fun viewCreated(view: View) = Unit
        fun destroyFragmentView() = Unit
    }

    class Behavior { @JvmField var state = 3 }
    class Main : Fragment() {
        @JvmField var entering = false
        @JvmField var sharedElement = false
        @JvmField var behavior = Behavior()
        fun create(): View? = rootView
        fun resume() = Unit
        fun destroyView() = Unit
    }

    class Pane : Fragment() {
        @JvmField var videoMode = false
        @JvmField var sizeAnimation: Animator? = null
        @JvmField var baseline: Size? = null
        @JvmField var target: Size? = null
        var resizes = 0
        var lastSize: Size? = null
        var targetAtResize: Size? = null
        fun resize(video: Boolean, size: Size) {
            assertFalse(video)
            resizes++
            lastSize = size
            targetAtResize = target
            target = size
            rootView!!.findViewById<View>(IMAGE).let {
                it.layoutParams = it.layoutParams.apply { width = size.width; height = size.height }
            }
        }
    }

    class Background(context: Context) : View(context) {
        @JvmField var source: Bitmap? = null
        @JvmField var queued: Bitmap? = null
        @JvmField var derived: Bitmap? = null
        @JvmField var shader: Shader? = null
        @JvmField var previousShader: Shader? = null
        @JvmField var paint = Paint()
        @JvmField var previousPaint = Paint()
        @JvmField var fade = ValueAnimator.ofFloat(0f, 1f)
        val events = mutableListOf<String>()
        var restores = 0
        var restored: Bitmap? = null
        var failArtwork = false
        fun detach() = Unit
        fun artwork(bitmap: Bitmap) {
            events += "artwork"
            assertNull(shader)
            assertNull(previousShader)
            assertNull(derived)
            assertNull(paint.shader)
            assertNull(previousPaint.shader)
            restores++
            if (failArtwork) error("fixture artwork failure")
            restored = bitmap
            source = bitmap
            queued = null
            derived = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        }
    }

    /** Inject only registration; production before/after callbacks run unchanged. */
    class Hooks {
        private val callbacks = linkedMapOf<Method, MutableList<ModernMethodHook>>()
        fun register(method: Method, hook: ModernMethodHook, scope: HookRegistrationScope): Boolean {
            callbacks.getOrPut(method) { mutableListOf() } += hook
            return true
        }
        fun before(method: Method, receiver: Any, args: Array<Any?> = emptyArray()) {
            val param = param(method, receiver, args, null)
            callbacks.getValue(method).forEach { it.beforeHookedMethod(param) }
        }
        fun after(method: Method, receiver: Any, args: Array<Any?> = emptyArray(), result: Any? = null) {
            val param = param(method, receiver, args, result)
            callbacks.getValue(method).forEach { it.afterHookedMethod(param) }
        }
        private fun param(method: Method, receiver: Any, args: Array<Any?>, result: Any?) =
            ModernMethodHook.MethodHookParam::class.java.declaredConstructors.single()
                .apply { isAccessible = true }.newInstance(method, receiver, args)
                .let { it as ModernMethodHook.MethodHookParam }.apply { this.result = result }
    }

    companion object {
        const val CONTAINER = 0x123001
        const val CARD = 0x123002
        const val IMAGE = 0x123003
        const val BACKGROUND = 0x123004

        fun fixtureProfile(missingField: String? = null, includeRecoverySection: Boolean = true): AppleMusicHostProfile {
            fun m(type: Class<*>, name: String, vararg args: Class<*>): JSONObject {
                val method = type.getDeclaredMethod(name, *args)
                return JSONObject().apply {
                    put("owner", method.declaringClass.name)
                    put("name", method.name)
                    put("parameters", JSONArray(method.parameterTypes.map { it.name }))
                    put("returns", method.returnType.name)
                    put("static", Modifier.isStatic(method.modifiers))
                }
            }
            fun f(type: Class<*>, name: String): JSONObject {
                val field: Field = type.getDeclaredField(name)
                return JSONObject().apply {
                    put("owner", field.declaringClass.name)
                    put("name", field.name)
                    put("type", field.type.name)
                }
            }
            val methods = JSONObject().apply {
                put("player-controller-create-view", m(Main::class.java, "create"))
                put("player-fragment-view", m(Fragment::class.java, "view"))
                put("player-controller-resume", m(Main::class.java, "resume"))
                put("player-controller-destroy-view", m(Main::class.java, "destroyView"))
                put("player-fragment-destroy-view", m(Fragment::class.java, "destroyFragmentView"))
                put("player-pane-view-created", m(Fragment::class.java, "viewCreated", View::class.java))
                put("player-artwork-resize", m(Pane::class.java, "resize", Boolean::class.javaPrimitiveType!!, Size::class.java))
                put("player-fragment-parent", m(Fragment::class.java, "parentFragment"))
                put("player-background-detach", m(Background::class.java, "detach"))
                put("player-background-artwork", m(Background::class.java, "artwork", Bitmap::class.java))
            }
            val fields = JSONObject().apply {
                put("player-artwork-video-mode", f(Pane::class.java, "videoMode"))
                put("player-artwork-size-animation", f(Pane::class.java, "sizeAnimation"))
                put("player-artwork-static-baseline", f(Pane::class.java, "baseline"))
                put("player-artwork-target-size", f(Pane::class.java, "target"))
                put("player-pane-enter-running", f(Main::class.java, "entering"))
                put("player-pane-shared-running", f(Main::class.java, "sharedElement"))
                put("player-page-behavior", f(Main::class.java, "behavior"))
                put("player-page-behavior-state", f(Behavior::class.java, "state"))
                put("player-background-source", f(Background::class.java, "source"))
                put("player-background-queued", f(Background::class.java, "queued"))
                put("player-background-derived", f(Background::class.java, "derived"))
                put("player-background-shader", f(Background::class.java, "shader"))
                put("player-background-previous-shader", f(Background::class.java, "previousShader"))
                put("player-background-paint", f(Background::class.java, "paint"))
                put("player-background-previous-paint", f(Background::class.java, "previousPaint"))
                put("player-background-fade", f(Background::class.java, "fade"))
            }
            if (missingField != null) fields.remove(missingField)
            val doc = JSONObject().apply {
                put("schemaVersion", 1)
                put("id", "fixture-7.0.x")
                put("packageName", "com.apple.android.music")
                put("versionName", "7.0.99")
                put("versionCode", 1999L)
                put("family", "fragment-content")
                put("productionEnabled", true)
                if (includeRecoverySection) {
                    put("playerRecovery", JSONObject().apply {
                        put("containerId", "artwork_container")
                        put("cardId", "fullplayerSongImage")
                        put("imageId", "artwork_image")
                        put("backgroundId", "background_layers")
                    })
                }
                put("indexed", JSONObject().apply {
                    put("methodContracts", methods)
                    put("fieldContracts", fields)
                })
            }
            return AppleMusicHostProfile(doc)
        }
    }
}
