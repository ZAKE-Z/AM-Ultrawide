package dev.amenhancer.ultrawide.hook
enum class AppleMusicDpiOverrideState {
    DISABLED,
    ACTIVE,
    DEGRADED,
}

data class AppleMusicDpiOverrideStatus(
    val state: AppleMusicDpiOverrideState,
    val targetDpi: Int,
    val message: String,
) {
}
