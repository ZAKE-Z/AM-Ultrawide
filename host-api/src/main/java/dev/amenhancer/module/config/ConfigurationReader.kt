package dev.amenhancer.module.config

/** Read-only configuration surface consumed by target-process features. */
interface ConfigurationReader {
    fun values(): Map<String, *>
}
