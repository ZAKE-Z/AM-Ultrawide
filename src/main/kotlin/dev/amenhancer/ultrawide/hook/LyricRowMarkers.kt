package dev.amenhancer.ultrawide.hook

import android.view.View
import java.util.Collections
import java.util.WeakHashMap

/**
 * 视图「已处理」标记。
 *
 * 独立模块版用模块资源表的 `R.id.am_enhancer_lyric_spacing_applied` 作为
 * `View.setTag(key)` 的键；插件 ZIP 不携带资源表，改用弱引用集合，语义等价：
 * 视图被回收后标记自动消失，不会泄漏宿主 View。
 */
internal object LyricRowMarkers {
    private val applied: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    fun isApplied(view: View): Boolean = applied.contains(view)

    fun markApplied(view: View) {
        applied.add(view)
    }
}
