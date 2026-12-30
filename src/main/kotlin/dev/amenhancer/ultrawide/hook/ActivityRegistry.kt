package dev.amenhancer.ultrawide.hook

import android.app.Activity
import java.lang.ref.WeakReference

/** Tracks live Activities so late-loaded feature hooks can catch up with existing fragments/views. */
internal object ActivityRegistry {
    private val activities = ArrayList<WeakReference<Activity>>()

    @Synchronized
    fun record(activity: Activity) {
        if (activity.isDestroyed) return
        val iterator = activities.iterator()
        while (iterator.hasNext()) {
            val existing = iterator.next().get()
            if (existing == null || existing.isDestroyed) {
                iterator.remove()
            } else if (existing === activity) {
                return
            }
        }
        activities.add(WeakReference(activity))
    }

    @Synchronized
    fun snapshot(): List<Activity> {
        val result = ArrayList<Activity>(activities.size)
        val iterator = activities.iterator()
        while (iterator.hasNext()) {
            val activity = iterator.next().get()
            if (activity == null || activity.isDestroyed) {
                iterator.remove()
            } else {
                result.add(activity)
            }
        }
        return result
    }

    /** Includes Activities created before the plugin's early hooks were registered, if accessible. */
    fun all(): List<Activity> {
        val result = snapshot().toMutableList()
        activitiesFromActivityThread().forEach { activity ->
            if (result.none { it === activity }) {
                record(activity)
                result.add(activity)
            }
        }
        return result
    }

    private fun activitiesFromActivityThread(): List<Activity> = runCatching {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getMethod("currentActivityThread").invoke(null) ?: return emptyList()
        val field = threadClass.getDeclaredField("mActivities").apply { isAccessible = true }
        val records = field.get(thread) as? Map<*, *> ?: return emptyList()
        records.values.mapNotNull { record ->
            if (record == null) return@mapNotNull null
            runCatching {
                val activityField = record.javaClass.getDeclaredField("activity").apply { isAccessible = true }
                activityField.get(record) as? Activity
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
