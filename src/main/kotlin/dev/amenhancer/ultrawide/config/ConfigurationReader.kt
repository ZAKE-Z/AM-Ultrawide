package dev.amenhancer.ultrawide.config

/** Read-only configuration surface consumed by target-process features. */
interface ConfigurationReader {
    fun values(): Map<String, *>
}
