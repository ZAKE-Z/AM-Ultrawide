package dev.amenhancer.ultrawide.hook

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.ImageView
import dev.amenhancer.ultrawide.ModuleConstants
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap

/** Native detachment recycles the blur bitmap while leaving shaders bound to that bitmap. */
internal class FragmentPlayerBackgroundRecovery(
    private val contract: FragmentPlayerRecoveryContract,
    private val scope: HookRegistrationScope,
    private val register: (Method, ModernMethodHook, HookRegistrationScope) -> Boolean = { method, callback, registration ->
        ModernXposedRuntime.hookMethod(method, callback, registration)
    },
) {
    companion object {
        @Volatile
        private var activeInstance: FragmentPlayerBackgroundRecovery? = null

        /** Triggered on cold landscape / Carlink expansion when onResume already ran while collapsed. */
        fun requestRestore(root: View) {
            activeInstance?.restoreInRoot(root)
        }
    }
    private val pending = WeakHashMap<View, Boolean>()
    private val layoutRetries = IdentityHashMap<View, LayoutRetry>()
    private var reportedFailure = false

    private fun clear(view: View) {
        contract.backgroundShader.set(view, null)
        contract.backgroundPreviousShader.set(view, null)
        contract.backgroundDerived.set(view, null)
        (contract.backgroundPaint.get(view) as Paint).shader = null
        (contract.backgroundPreviousPaint.get(view) as Paint).shader = null
    }

    private fun extractBitmap(drawable: Drawable?, depth: Int = 0): Bitmap? {
        if (drawable == null || depth > 4) return null
        if (drawable is BitmapDrawable) {
            return drawable.bitmap?.takeIf { !it.isRecycled && it.width > 1 && it.height > 1 }
        }
        if (drawable is DrawableWrapper) {
            return extractBitmap(drawable.drawable, depth + 1)
        }
        if (drawable is LayerDrawable) {
            for (i in drawable.numberOfLayers - 1 downTo 0) {
                extractBitmap(drawable.getDrawable(i), depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findArtworkBitmap(root: View?): Bitmap? {
        if (root == null) return null
        val imageId = root.resources.getIdentifier(
            contract.names.getString("imageId"), "id", ModuleConstants.TARGET_PACKAGE,
        )
        if (imageId != 0) {
            extractBitmap(root.findViewById<ImageView>(imageId)?.drawable)?.let { return it }
            extractBitmap(root.rootView?.findViewById<ImageView>(imageId)?.drawable)?.let { return it }
        }
        for (fallbackName in listOf("mini_player_artwork", "artwork", "album_artwork")) {
            val id = root.resources.getIdentifier(fallbackName, "id", ModuleConstants.TARGET_PACKAGE)
            if (id != 0) {
                extractBitmap(root.rootView?.findViewById<ImageView>(id)?.drawable)?.let { return it }
            }
        }
        return null
    }

    fun restoreInRoot(root: View) {
        if (!scope.isActive) return
        safely {
            val bgId = root.resources.getIdentifier(
                contract.names.getString("backgroundId"), "id", ModuleConstants.TARGET_PACKAGE,
            )
            if (bgId == 0) return@safely
            val view = root.findViewById<View>(bgId) ?: return@safely
            if (contract.backgroundDetach.declaringClass.isInstance(view)) {
                restore(view, root, checkMissingShader = true)
            }
        }
    }

    private fun restore(view: View, root: View?, checkMissingShader: Boolean = false) {
        if (!scope.isActive || !view.isAttachedToWindow) return
        if (view.width <= 0 || view.height <= 0) {
            layoutRetries.getOrPut(view) { LayoutRetry(view) }
            return
        }
        layoutRetries[view]?.close()
        fun usable(bitmap: Bitmap?): Bitmap? = bitmap?.takeUnless { it.isRecycled }
        fun picture(bitmap: Bitmap?): Bitmap? = usable(bitmap)?.takeIf { it.width > 1 && it.height > 1 }
        val current = usable(contract.backgroundSource.get(view) as? Bitmap)
        val foreground = findArtworkBitmap(root)
        val bitmap = picture(contract.backgroundQueued.get(view) as? Bitmap)
            ?: picture(current) ?: picture(foreground) ?: return
        val invalidSource = current == null || current.width <= 1 || current.height <= 1
        val derived = contract.backgroundDerived.get(view) as? Bitmap
        val recycled = derived?.isRecycled == true
        val shaderMissing = checkMissingShader && (
            derived == null ||
                contract.backgroundShader.get(view) == null ||
                (contract.backgroundPaint.get(view) as? Paint)?.shader == null
            )
        if (pending[view] != true && !invalidSource && !recycled && !shaderMissing) return
        (contract.backgroundFade.get(view) as ValueAnimator).cancel()
        clear(view)
        contract.backgroundArtwork.invoke(view, bitmap)
        view.invalidate()
        pending.remove(view)
    }

    /** Retry once when the attached background acquires usable layout dimensions. */
    private inner class LayoutRetry(private val view: View) : View.OnLayoutChangeListener,
        View.OnAttachStateChangeListener, AutoCloseable {
        private var closed = false

        init {
            view.addOnLayoutChangeListener(this)
            view.addOnAttachStateChangeListener(this)
        }

        override fun onLayoutChange(
            view: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) {
            if (closed || layoutRetries[view] !== this) return
            if (!scope.isActive || !view.isAttachedToWindow) {
                close()
                return
            }
            if (view.width <= 0 || view.height <= 0) return
            close()
            safely { restore(view, view.rootView) }
        }

        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()

        override fun close() {
            if (closed) return
            closed = true
            if (layoutRetries[view] === this) layoutRetries.remove(view)
            view.removeOnLayoutChangeListener(this)
            view.removeOnAttachStateChangeListener(this)
        }
    }

    private fun safely(action: () -> Unit) {
        if (!scope.isActive) return
        runCatching(action).onFailure { error ->
            if (!reportedFailure) {
                reportedFailure = true
                ModernXposedRuntime.log("Native player background recovery skipped: ${error.javaClass.simpleName}")
            }
        }
    }

    private fun observe(method: Method, after: (ModernMethodHook.MethodHookParam) -> Unit) {
        check(register(method, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable == null) safely { after(param) }
            }
        }, scope))
    }

    fun install() {
        activeInstance = this
        scope.onClose {
            if (activeInstance === this) activeInstance = null
            layoutRetries.values.toList().forEach { it.close() }
            pending.clear()
        }
        observe(contract.backgroundDetach) { param ->
            val view = param.thisObject as? View ?: return@observe
            layoutRetries[view]?.close()
            clear(view)
            pending[view] = true
        }
        observe(View::class.java.getDeclaredMethod("onAttachedToWindow").apply { isAccessible = true }) { param ->
            val view = param.thisObject as? View ?: return@observe
            if (contract.backgroundDetach.declaringClass.isInstance(view) && pending[view] == true) {
                view.post { safely { restore(view, view.rootView) } }
            }
        }
        observe(contract.resume) { param ->
            val root = contract.getView.invoke(param.thisObject) as? View ?: return@observe
            val view = root.findViewById<View>(root.resources.getIdentifier(
                contract.names.getString("backgroundId"), "id", ModuleConstants.TARGET_PACKAGE,
            )) ?: return@observe
            if (contract.backgroundDetach.declaringClass.isInstance(view)) {
                root.post { safely { restore(view, root) } }
            }
        }
        observe(ImageView::class.java.getDeclaredMethod("setImageDrawable", android.graphics.drawable.Drawable::class.java)) { param ->
            val image = param.thisObject as? ImageView ?: return@observe
            if (image.id != image.resources.getIdentifier(contract.names.getString("imageId"), "id", ModuleConstants.TARGET_PACKAGE)) return@observe
            val root = image.rootView
            val view = root.findViewById<View>(root.resources.getIdentifier(
                contract.names.getString("backgroundId"), "id", ModuleConstants.TARGET_PACKAGE,
            )) ?: return@observe
            if (contract.backgroundDetach.declaringClass.isInstance(view)) {
                image.post { safely { restore(view, root) } }
            }
        }
    }
}
