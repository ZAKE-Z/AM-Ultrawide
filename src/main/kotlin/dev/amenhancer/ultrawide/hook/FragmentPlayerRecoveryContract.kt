package dev.amenhancer.ultrawide.hook

import dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfile
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Resolves all native player artwork & background recovery members from the active profile. */
internal class FragmentPlayerRecoveryContract(
    loader: ClassLoader,
    profile: AppleMusicHostProfile,
) {
    val names: JSONObject = checkNotNull(profile.document.optJSONObject("playerRecovery")) {
        "Missing playerRecovery section in profile ${profile.id}"
    }
    private val indexed = profile.document.getJSONObject("indexed")
    private val methodContracts = indexed.getJSONObject("methodContracts")
    private val fieldContracts = indexed.getJSONObject("fieldContracts")

    private fun type(loader: ClassLoader, name: String): Class<*> = when (name) {
        "void" -> Void.TYPE
        "boolean" -> java.lang.Boolean.TYPE
        "int" -> Integer.TYPE
        "float" -> java.lang.Float.TYPE
        "long" -> java.lang.Long.TYPE
        else -> if (name.startsWith("[")) Class.forName(name, false, loader) else loader.loadClass(name)
    }

    private fun method(loader: ClassLoader, id: String): Method {
        val c = methodContracts.optJSONObject(id)
            ?: error("Missing player recovery method: $id")
        val params = c.getJSONArray("parameters")
        return type(loader, c.getString("owner")).getDeclaredMethod(
            c.getString("name"),
            *Array(params.length()) { type(loader, params.getString(it)) },
        ).apply {
            check(returnType == type(loader, c.getString("returns")) && Modifier.isStatic(modifiers) == c.getBoolean("static")) {
                "Descriptor mismatch for player recovery method $id: $this"
            }
            isAccessible = true
        }
    }

    private fun field(loader: ClassLoader, id: String): Field {
        val c = fieldContracts.optJSONObject(id)
            ?: error("Missing player recovery field: $id")
        return type(loader, c.getString("owner")).getDeclaredField(c.getString("name")).apply {
            check(type == type(loader, c.getString("type"))) {
                "Descriptor mismatch for player recovery field $id: $this"
            }
            isAccessible = true
        }
    }

    val createView = method(loader, "player-controller-create-view")
    val getView = method(loader, "player-fragment-view")
    val resume = method(loader, "player-controller-resume")
    val destroyView = method(loader, "player-controller-destroy-view")
    val fragmentDestroyView = method(loader, "player-fragment-destroy-view")
    val paneViewCreated = method(loader, "player-pane-view-created")
    val resizeArtwork = method(loader, "player-artwork-resize")
    val parentFragment = method(loader, "player-fragment-parent")
    val backgroundDetach = method(loader, "player-background-detach")
    val backgroundArtwork = method(loader, "player-background-artwork")

    val videoMode = field(loader, "player-artwork-video-mode")
    val sizeAnimation = field(loader, "player-artwork-size-animation")
    val baselineSize = field(loader, "player-artwork-static-baseline")
    val targetSize = field(loader, "player-artwork-target-size")
    val entering = field(loader, "player-pane-enter-running")
    val sharedElement = field(loader, "player-pane-shared-running")
    val behavior = field(loader, "player-page-behavior")
    val behaviorState = field(loader, "player-page-behavior-state")
    val backgroundSource = field(loader, "player-background-source")
    val backgroundQueued = field(loader, "player-background-queued")
    val backgroundDerived = field(loader, "player-background-derived")
    val backgroundShader = field(loader, "player-background-shader")
    val backgroundPreviousShader = field(loader, "player-background-previous-shader")
    val backgroundPaint = field(loader, "player-background-paint")
    val backgroundPreviousPaint = field(loader, "player-background-previous-paint")
    val backgroundFade = field(loader, "player-background-fade")
}
