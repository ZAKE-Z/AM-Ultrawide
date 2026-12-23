package dev.amenhancer.ultrawide.hook.splitscreen

import android.view.View
import java.util.WeakHashMap

/**
 * Shared coordinator bridging [SplitScreenSession] (owning `MusicContentFragment` and
 * `player_sheet_container` docking/transitions) and [dev.amenhancer.ultrawide.hook.FragmentTabletDualPaneSession]
 * (owning the 3-column fullscreen player layout inside `PlayerMainFragment`).
 */
internal object UltrawideSplitModeState {
    enum class Mode {
        INACTIVE,
        SPLIT,
        FULLSCREEN,
    }

    interface PlayerSessionListener {
        fun onSplitModeChanged(mode: Mode)
        fun onSheetSettledExpanded() = Unit
    }

    private val lock = Any()
    private val modes = WeakHashMap<View, Mode>()
    private val splitSessions = WeakHashMap<View, SplitScreenSession>()
    private val playerListeners = WeakHashMap<View, PlayerSessionListener>()

    @Volatile
    private var activeFullscreenCount: Int = 0

    fun registerSplitSession(sheet: View, session: SplitScreenSession) {
        synchronized(lock) {
            splitSessions[sheet] = session
        }
    }

    fun unregisterSplitSession(sheet: View, session: SplitScreenSession) {
        synchronized(lock) {
            if (splitSessions[sheet] === session) {
                splitSessions.remove(sheet)
                modes.remove(sheet)
                recomputeFullscreenCountLocked()
            }
        }
    }

    fun registerPlayerListener(sheet: View, listener: PlayerSessionListener) {
        val currentMode = synchronized(lock) {
            playerListeners[sheet] = listener
            modes[sheet] ?: Mode.INACTIVE
        }
        if (currentMode != Mode.INACTIVE) {
            listener.onSplitModeChanged(currentMode)
        }
    }

    fun unregisterPlayerListener(sheet: View, listener: PlayerSessionListener) {
        synchronized(lock) {
            if (playerListeners[sheet] === listener) {
                playerListeners.remove(sheet)
            }
        }
    }

    fun setMode(sheet: View, mode: Mode) {
        val listener = synchronized(lock) {
            val prev = modes[sheet] ?: Mode.INACTIVE
            if (prev == mode) return
            if (mode == Mode.INACTIVE) modes.remove(sheet) else modes[sheet] = mode
            recomputeFullscreenCountLocked()
            playerListeners[sheet]
        }
        listener?.onSplitModeChanged(mode)
    }

    fun notifySheetSettledExpanded(sheet: View) {
        val listener = synchronized(lock) { playerListeners[sheet] }
        listener?.onSheetSettledExpanded()
    }

    fun hasActiveFullscreen(): Boolean = activeFullscreenCount > 0

    fun activeFullscreenSession(): SplitScreenSession? {
        if (activeFullscreenCount <= 0) return null
        return synchronized(lock) {
            splitSessions.entries.firstOrNull { (sheet, _) -> modes[sheet] == Mode.FULLSCREEN }?.value
        }
    }

    private fun recomputeFullscreenCountLocked() {
        var count = 0
        for (mode in modes.values) {
            if (mode == Mode.FULLSCREEN) count++
        }
        activeFullscreenCount = count
    }

    fun modeForSheet(sheet: View?): Mode {
        if (sheet == null) return Mode.INACTIVE
        return synchronized(lock) { modes[sheet] ?: Mode.INACTIVE }
    }

    fun sheetForPlayerRoot(playerRoot: View?): View? = playerRoot?.parent as? View

    fun isManagedBySplit(playerRoot: View?): Boolean =
        modeForSheet(sheetForPlayerRoot(playerRoot)) != Mode.INACTIVE

    fun isSplitDocked(playerRoot: View?): Boolean =
        modeForSheet(sheetForPlayerRoot(playerRoot)) == Mode.SPLIT

    fun isFullscreenFromSplit(playerRoot: View?): Boolean =
        modeForSheet(sheetForPlayerRoot(playerRoot)) == Mode.FULLSCREEN

    fun requestEnterFullscreen(sheet: View?): Boolean {
        if (sheet == null) return false
        val session = synchronized(lock) { splitSessions[sheet] } ?: return false
        return session.enterFullscreen()
    }

    fun requestExitFullscreen(playerRoot: View?): Boolean {
        val sheet = sheetForPlayerRoot(playerRoot) ?: return false
        val session = synchronized(lock) { splitSessions[sheet] } ?: return false
        return session.exitFullscreen()
    }

    fun handleBackPressed(): Boolean {
        val sessions = synchronized(lock) { splitSessions.values.toList() }
        for (session in sessions) {
            if (session.exitFullscreenIfActive()) return true
        }
        return false
    }

    fun clearAll() {
        synchronized(lock) {
            modes.clear()
            splitSessions.clear()
            playerListeners.clear()
            activeFullscreenCount = 0
        }
    }
}
