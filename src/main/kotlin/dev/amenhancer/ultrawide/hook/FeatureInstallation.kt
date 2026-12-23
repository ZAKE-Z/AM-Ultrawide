package dev.amenhancer.ultrawide.hook

import android.app.Application
import dev.amenhancer.ultrawide.config.TargetConfigClient
import dev.amenhancer.ultrawide.model.FeatureHealth
import dev.amenhancer.ultrawide.model.FeatureState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Minimal feature-installation pipeline: PlayerRecovery, DualPane (landscape/ultrawide), and DPI Override.
 */
internal object FeatureInstallation {
    private val module by lazy { productionFeatureInstallationModule() }

    fun registerResources(config: TargetConfigClient) {
        module.registerResources(config)
    }

    fun installEmbedded(
        config: TargetConfigClient,
        application: Application,
        targetClassLoader: ClassLoader,
    ) {
        module.installNow(config) {
            HookContext(
                config = config,
                target = AppleMusicHostFactory.appleMusic(
                    application = application,
                    classLoader = targetClassLoader,
                ),
            )
        }
    }
}

internal class FeatureInstallationModule(
    private val plans: List<FeatureInstallationPlan>,
    private val installLayoutInflationHooks: () -> Unit,
    private val reportHealth: (HookContext, FeatureHealth) -> Unit,
    private val reportError: (String, Throwable) -> Unit,
) {
    @Volatile
    private var activeSession: FeatureInstallationSession? = null
    private var resourceRegistrationAttempted = false
    private var resourceRegistrationFailure: Throwable? = null

    fun registerResources(config: TargetConfigClient) = synchronized(this) {
        registerResourcesIfNeeded(config)
    }

    fun installNow(
        config: TargetConfigClient,
        contextFactory: () -> HookContext,
    ): FeatureInstallationSession = synchronized(this) {
        activeSession?.let { return@synchronized it }

        registerResourcesIfNeeded(config)
        val session = newSession()
        session.install(contextFactory)
        activeSession = session
        session
    }

    private fun registerResourcesIfNeeded(config: TargetConfigClient) {
        resourceRegistrationFailure?.let { throw it }
        if (resourceRegistrationAttempted) return
        resourceRegistrationAttempted = true
        try {
            plans.forEach { plan -> plan.registerResources(config) }
            installLayoutInflationHooks()
        } catch (error: Throwable) {
            resourceRegistrationFailure = error
            throw error
        }
    }

    private fun newSession(): FeatureInstallationSession = FeatureInstallationSession(
        features = plans.map(FeatureInstallationPlan::feature),
        reportHealth = reportHealth,
        reportError = reportError,
    )
}

internal data class FeatureInstallationPlan(
    val feature: FeatureHook,
    val registerResources: (TargetConfigClient) -> Unit = {},
)

internal enum class FeatureInstallationPhase {
    RESOURCES_REGISTERED,
    FEATURES_INSTALLING,
    COMPLETE,
}

internal data class FeatureInstallationSnapshot(
    val phase: FeatureInstallationPhase,
    val health: List<FeatureHealth>,
)

internal class FeatureInstallationSession(
    private val features: List<FeatureHook>,
    private val reportHealth: (HookContext, FeatureHealth) -> Unit,
    private val reportError: (String, Throwable) -> Unit,
) {
    private val installed = AtomicBoolean(false)
    private val snapshot = AtomicReference(
        FeatureInstallationSnapshot(
            phase = FeatureInstallationPhase.RESOURCES_REGISTERED,
            health = emptyList(),
        ),
    )

    fun snapshot(): FeatureInstallationSnapshot = snapshot.get()

    fun install(contextFactory: () -> HookContext) {
        if (installed.get()) return
        val context = contextFactory()
        if (!installed.compareAndSet(false, true)) return
        val installedHealth = mutableListOf<FeatureHealth>()
        snapshot.set(
            FeatureInstallationSnapshot(
                phase = FeatureInstallationPhase.FEATURES_INSTALLING,
                health = emptyList(),
            ),
        )

        features.forEach { feature ->
            val result = feature.installSafely(context, reportError)
            val health = FeatureHealth(
                feature = feature.key,
                state = result.state,
                message = result.message,
                targetVersion = context.target.identity,
            )
            reportHealth(context, health)
            installedHealth += health
            snapshot.set(
                FeatureInstallationSnapshot(
                    phase = FeatureInstallationPhase.FEATURES_INSTALLING,
                    health = installedHealth.toList(),
                ),
            )
        }

        snapshot.set(
            FeatureInstallationSnapshot(
                phase = FeatureInstallationPhase.COMPLETE,
                health = installedHealth.toList(),
            ),
        )
    }
}

internal data class HookContext(
    val config: TargetConfigClient,
    val target: TargetAdaptation,
)

internal interface FeatureHook {
    val key: String
    fun install(context: HookContext): FeatureInstallResult
}

internal fun FeatureHook.installSafely(
    context: HookContext,
    reportError: (String, Throwable) -> Unit = ModernXposedRuntime::log,
): FeatureInstallResult = runCatching { install(context) }
    .getOrElse { error ->
        reportError("$key failed", error)
        FeatureInstallResult.failed(error.shortMessage())
    }

internal class FeatureInstallResult private constructor(
    val state: FeatureState,
    val message: String,
) {
    init {
        require(message.isNotBlank()) { "Feature install diagnostic must not be blank" }
    }

    companion object {
        fun active(message: String): FeatureInstallResult =
            FeatureInstallResult(FeatureState.ACTIVE, message)

        fun disabled(message: String = "Disabled in module settings"): FeatureInstallResult =
            FeatureInstallResult(FeatureState.DISABLED, message)

        fun unsupported(message: String): FeatureInstallResult =
            FeatureInstallResult(FeatureState.UNSUPPORTED, message)

        fun degraded(message: String): FeatureInstallResult =
            FeatureInstallResult(FeatureState.DEGRADED, message)

        fun failed(message: String): FeatureInstallResult =
            FeatureInstallResult(FeatureState.FAILED, message)
    }
}

private fun productionFeatureInstallationModule(): FeatureInstallationModule =
    FeatureInstallationModule(
        plans = listOf(
            FeatureInstallationPlan(feature = PlayerRecoveryFeature()),
            FeatureInstallationPlan(
                feature = DualPaneFeature(),
                registerResources = { AppleMusicHostFactory.registerDualPaneResources() },
            ),
            FeatureInstallationPlan(feature = AppleMusicDpiOverrideFeature()),
        ),
        installLayoutInflationHooks = AppleMusicHostFactory::installLayoutCallbacks,
        reportHealth = { context, health -> context.config.reportHealth(health) },
        reportError = ModernXposedRuntime::log,
    )

private fun Throwable.shortMessage(): String = buildString {
    append(javaClass.simpleName.ifBlank { javaClass.name })
    message?.takeIf(String::isNotBlank)?.let { append(": ").append(it.take(180)) }
}
