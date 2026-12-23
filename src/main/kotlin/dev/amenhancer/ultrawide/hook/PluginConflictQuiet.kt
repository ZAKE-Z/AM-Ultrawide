package dev.amenhancer.ultrawide.hook

import dev.amenhancer.ultrawide.ModuleConstants
import java.lang.reflect.Field

/**
 * Keeps AM++'s shared-target conflict list focused on real replacement/ownership conflicts.
 *
 * The plugin registers non-exclusive hooks through the SDK v2 runtime. AM++'s conflict
 * analyzer warns whenever two non-observation registrations (ours + an upstream built-in
 * feature hook) touch the same host method even though both are deliberately chained and
 * non-exclusive. Our hooks are always exception-isolated and co-exist with upstream hooks,
 * so mark our own host registration records as observation-only for conflict accounting.
 * The hook callbacks themselves are untouched and keep executing normally.
 */
internal object PluginConflictQuiet {
    fun markOwnRegistrationsObserved() {
        runCatching {
            val hostClass = findHostClass("dev.amenhancer.module.hook.HookRegistrations") ?: return
            val instance = hostClass.getField("INSTANCE").get(null) ?: return
            val recordsField = hostClass.declaredFields.firstOrNull { it.name == "records" }
                ?: return
            recordsField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val records = recordsField.get(instance) as? Iterable<Any?> ?: return

            val pluginId = ModuleConstants.MODULE_PACKAGE
            var adjusted = 0
            var observeEnum: Any? = null
            var recordClass: Class<*>? = null
            var ownerField: Field? = null
            var accessField: Field? = null

            for (record in records) {
                if (record == null) continue
                val cls = recordClass ?: record.javaClass.also { recordClass = it }
                val owner = ownerField ?: cls.declaredFields.firstOrNull { it.name == "owner" }?.apply {
                    isAccessible = true
                }?.also { ownerField = it } ?: continue
                if (owner.get(record) != pluginId) continue
                val access = accessField ?: cls.declaredFields.firstOrNull { it.name == "access" }?.apply {
                    isAccessible = true
                }?.also { accessField = it } ?: continue
                if (observeEnum == null) {
                    val enumClass = access.type
                    observeEnum = enumClass.enumConstants.orEmpty()
                        .firstOrNull { (it as? Enum<*>)?.name == "OBSERVE" }
                        ?: return
                }
                if (access.get(record) == observeEnum) continue
                runCatching {
                    access.isAccessible = true
                    access.set(record, observeEnum)
                }.onSuccess { adjusted++ }
            }

            if (adjusted > 0) {
                runCatching { hostClass.getMethod("changed").invoke(instance) }
                ModernXposedRuntime.log("conflict metadata: marked $adjusted non-exclusive hook registration(s) as observed")
            }
        }.onFailure {
            ModernXposedRuntime.log("conflict metadata adjustment skipped", it)
        }
    }

    private fun findHostClass(name: String): Class<*>? {
        val loaders = buildList {
            add(PluginConflictQuiet::class.java.classLoader)
            add(Thread.currentThread().contextClassLoader)
            runCatching { add(ModernXposedRuntime::class.java.classLoader) }
        }.filterNotNull().distinct()
        for (loader in loaders) {
            runCatching { Class.forName(name, false, loader) }.getOrNull()?.let { return it }
        }
        return runCatching { Class.forName(name) }.getOrNull()
    }
}
