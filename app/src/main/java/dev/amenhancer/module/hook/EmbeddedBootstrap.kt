package dev.amenhancer.module.hook

import dev.amenhancer.module.config.ConfigurationReader
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Version-agnostic bootstrap for Apple Music 7.0+ Fragment hosts. */
internal class EmbeddedBootstrap {
    private val prepared = AtomicBoolean(false)
    private val deferredReader = DeferredConfigurationReader()

    val reader: ConfigurationReader get() = deferredReader

    fun prepare(
        packageName: String,
        processName: String,
        isFirstPackage: Boolean,
        mainProcessName: String = packageName,
    ): Boolean {
        if (packageName.isBlank()) return false
        if (processName.isNotBlank() && processName != mainProcessName) return false
        if (!isFirstPackage) return false
        return prepared.compareAndSet(false, true)
    }

    fun bind(reader: ConfigurationReader): Boolean {
        if (!prepared.get()) return false
        return deferredReader.bind(reader)
    }

    fun supports(classLoader: ClassLoader): Boolean =
        AppleMusicHostFactory.isSupportedHost(classLoader)

    private class DeferredConfigurationReader : ConfigurationReader {
        private val delegate = AtomicReference<ConfigurationReader?>(null)

        fun bind(reader: ConfigurationReader): Boolean = delegate.compareAndSet(null, reader)

        override fun values(): Map<String, *> = delegate.get()?.values().orEmpty()
    }
}
