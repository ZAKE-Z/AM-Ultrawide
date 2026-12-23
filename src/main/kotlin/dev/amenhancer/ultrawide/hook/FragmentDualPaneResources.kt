package dev.amenhancer.ultrawide.hook

import java.util.concurrent.atomic.AtomicBoolean

/** Registers Apple Music 7.0+ lyric layout typography hooks before Application.onCreate. */
internal object FragmentDualPaneResources {
    private val installed = AtomicBoolean()

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        // Native flexbox masks cache line heights during binding. Set both lyric layers before
        // that first measurement, rather than changing text metrics only at RecyclerView attach.
        listOf("lyrics_line", "lyrics_word_karaoke").forEach { layout ->
            LayoutInflationRegistry.register(layout) { root ->
                if (TabletModeQualifier.isEligible(root.context)) {
                    TabletLyricTypography.applyToInflatedLayout(root)
                }
            }
        }
    }
}
