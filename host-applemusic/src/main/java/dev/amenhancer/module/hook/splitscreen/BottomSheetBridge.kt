package dev.amenhancer.module.hook.splitscreen

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import dev.amenhancer.module.hook.DexKitSupport
import dev.amenhancer.module.hook.HookRegistrationScope
import dev.amenhancer.module.hook.ModernMethodHook
import dev.amenhancer.module.hook.ModernXposedRuntime
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Version-agnostic bridge to Apple Music's Material [BottomSheetBehavior]
 * (`com.google.android.material.bottomsheet.BottomSheetBehavior`), integrated with
 * [ModernXposedRuntime] and [DexKitSupport].
 */
internal class BottomSheetBridge private constructor(
    private val behaviorClass: Class<*>,
    private val setStateMethod: Method?,
    private val startSettlingMethod: Method?,
    private val stateField: Field?,
    private val maxWidthMethod: Method?,
    private val touchMethods: List<Method>,
    private val nestedScrollMethods: List<Method>,
    private val layoutParamsBehaviorField: Field?,
) {
    companion object {
        private const val PREFS_NAME = "ampp_split_sheet_symbols_v1"
        private const val BOTTOM_SHEET_CLASS = "com.google.android.material.bottomsheet.BottomSheetBehavior"
        private const val COORDINATOR_LAYOUT_CLASS = "androidx.coordinatorlayout.widget.CoordinatorLayout"
        private const val COORDINATOR_LP_CLASS = "androidx.coordinatorlayout.widget.CoordinatorLayout\$LayoutParams"
        const val STATE_DRAGGING = 1
        const val STATE_SETTLING = 2
        const val STATE_EXPANDED = 3
        const val STATE_COLLAPSED = 4
        const val STATE_HIDDEN = 5

        fun resolve(
            context: Context,
            classLoader: ClassLoader,
            knownStateField: Field? = null,
        ): BottomSheetBridge? {
            val behaviorClass = runCatching { classLoader.loadClass(BOTTOM_SHEET_CLASS) }.getOrNull() ?: return null
            val coordinatorClass = runCatching { classLoader.loadClass(COORDINATOR_LAYOUT_CLASS) }.getOrNull()
            val coordinatorLpClass = runCatching { classLoader.loadClass(COORDINATOR_LP_CLASS) }.getOrNull()

            val layoutParamsBehaviorField = coordinatorLpClass?.declaredFields?.firstOrNull { field ->
                !Modifier.isStatic(field.modifiers) &&
                    field.type.name.startsWith("androidx.coordinatorlayout.widget.CoordinatorLayout\$Behavior")
            }?.apply { isAccessible = true }

            val startSettlingMethod = behaviorClass.declaredMethods.firstOrNull { method ->
                !Modifier.isStatic(method.modifiers) &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.size == 3 &&
                    method.parameterTypes[0] == View::class.java &&
                    method.parameterTypes[1] == Integer.TYPE &&
                    method.parameterTypes[2] == java.lang.Boolean.TYPE
            }?.apply { isAccessible = true }

            val touchMethods = if (coordinatorClass != null) {
                behaviorClass.declaredMethods.filter { method ->
                    !Modifier.isStatic(method.modifiers) &&
                        method.returnType == java.lang.Boolean.TYPE &&
                        method.parameterTypes.size == 3 &&
                        method.parameterTypes[0] == coordinatorClass &&
                        method.parameterTypes[1] == View::class.java &&
                        method.parameterTypes[2] == MotionEvent::class.java
                }.onEach { it.isAccessible = true }
            } else {
                emptyList()
            }

            val nestedScrollMethods = if (coordinatorClass != null) {
                behaviorClass.declaredMethods.filter { method ->
                    !Modifier.isStatic(method.modifiers) &&
                        method.returnType == java.lang.Boolean.TYPE &&
                        method.parameterTypes.size == 6 &&
                        method.parameterTypes[0] == coordinatorClass &&
                        method.parameterTypes[1] == View::class.java &&
                        method.parameterTypes[2] == View::class.java &&
                        method.parameterTypes[3] == View::class.java &&
                        method.parameterTypes[4] == Integer.TYPE &&
                        method.parameterTypes[5] == Integer.TYPE
                }.onEach { it.isAccessible = true }
            } else {
                emptyList()
            }

            var setStateMethod = runCatching {
                behaviorClass.getDeclaredMethod("setState", Integer.TYPE).apply { isAccessible = true }
            }.getOrNull()
            var stateField = knownStateField?.apply { isAccessible = true } ?: runCatching {
                behaviorClass.getDeclaredField("state").apply { isAccessible = true }
            }.getOrNull()
            val maxWidthMethod = runCatching {
                behaviorClass.getDeclaredMethod("setMaxWidth", Integer.TYPE).apply { isAccessible = true }
            }.getOrNull()

            if (setStateMethod == null || stateField == null) {
                val versionKey = hostVersionKey(context)
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val cachedVersion = prefs.getString("version", null)
                var setStateName = if (cachedVersion == versionKey) prefs.getString("setState", null) else null
                var stateFieldName = if (cachedVersion == versionKey) prefs.getString("stateField", null) else null

                if (setStateName.isNullOrEmpty() || (stateField == null && stateFieldName.isNullOrEmpty())) {
                    val scanned = scanWithDexKit(context, classLoader)
                    if (scanned != null) {
                        setStateName = scanned.first ?: setStateName
                        stateFieldName = scanned.second ?: stateFieldName
                        prefs.edit()
                            .putString("version", versionKey)
                            .putString("setState", setStateName.orEmpty())
                            .putString("stateField", stateFieldName.orEmpty())
                            .apply()
                    }
                }

                if (setStateMethod == null && !setStateName.isNullOrEmpty()) {
                    setStateMethod = runCatching {
                        behaviorClass.getDeclaredMethod(setStateName, Integer.TYPE).apply { isAccessible = true }
                    }.getOrNull()
                }
                if (stateField == null && !stateFieldName.isNullOrEmpty()) {
                    stateField = runCatching {
                        behaviorClass.getDeclaredField(stateFieldName).apply { isAccessible = true }
                    }.getOrNull()
                }
            }

            ModernXposedRuntime.log(
                "Split BottomSheetBridge resolved: setState=${setStateMethod?.name}, " +
                    "startSettling=${startSettlingMethod?.name}, stateField=${stateField?.name}",
            )

            return BottomSheetBridge(
                behaviorClass = behaviorClass,
                setStateMethod = setStateMethod,
                startSettlingMethod = startSettlingMethod,
                stateField = stateField,
                maxWidthMethod = maxWidthMethod,
                touchMethods = touchMethods,
                nestedScrollMethods = nestedScrollMethods,
                layoutParamsBehaviorField = layoutParamsBehaviorField,
            )
        }

        private fun scanWithDexKit(
            context: Context,
            classLoader: ClassLoader,
        ): Pair<String?, String?>? = runCatching {
            DexKitSupport.withBridge(context, classLoader) { bridge ->
                val sheetClass = bridge.getClassData(BOTTOM_SHEET_CLASS) ?: return@withBridge null
                val setStateData = sheetClass.methods.firstOrNull { m ->
                    !Modifier.isStatic(m.modifiers) &&
                        m.paramCount == 1 &&
                        m.paramTypeNames.firstOrNull() == "int" &&
                        m.returnTypeName == "void" &&
                        m.usingStrings.any { s ->
                            s.contains("should not be set externally") || s.contains("STATE_")
                        }
                }
                val startSettlingData = sheetClass.methods.firstOrNull { m ->
                    !Modifier.isStatic(m.modifiers) &&
                        m.paramCount == 3 &&
                        m.paramTypeNames == listOf("android.view.View", "int", "boolean") &&
                        m.returnTypeName == "void"
                }
                val setStateInternalData = sheetClass.methods.firstOrNull { m ->
                    !Modifier.isStatic(m.modifiers) &&
                        m.paramCount == 1 &&
                        m.paramTypeNames.firstOrNull() == "int" &&
                        m.returnTypeName == "void" &&
                        m.name != setStateData?.name &&
                        (startSettlingData == null || m.callers.any { it.name == startSettlingData.name })
                }
                val stateFieldData = setStateInternalData?.usingFields
                    ?.firstOrNull { usage ->
                        usage.usingType.isWrite() &&
                            usage.field.declaredClassName == BOTTOM_SHEET_CLASS &&
                            usage.field.typeName == "int"
                    }?.field
                    ?: setStateData?.usingFields?.firstOrNull { usage ->
                        usage.usingType.isRead() &&
                            usage.field.declaredClassName == BOTTOM_SHEET_CLASS &&
                            usage.field.typeName == "int"
                    }?.field

                setStateData?.name to stateFieldData?.name
            }
        }.onFailure { error ->
            ModernXposedRuntime.log("DexKit scan for BottomSheetBehavior failed", error)
        }.getOrNull()

        @Suppress("DEPRECATION")
        private fun hostVersionKey(context: Context): String = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName.orEmpty()}:$code:${info.lastUpdateTime}"
        }.getOrDefault("unknown")
    }

    fun behaviorOf(sheet: View): Any? {
        val lp = sheet.layoutParams ?: return null
        layoutParamsBehaviorField?.let { field ->
            val value = runCatching { field.get(lp) }.getOrNull()
            if (value != null && behaviorClass.isInstance(value)) return value
        }
        var cursor: Class<*>? = lp.javaClass
        while (cursor != null && cursor != Any::class.java) {
            for (field in cursor.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                val value = runCatching {
                    field.isAccessible = true
                    field.get(lp)
                }.getOrNull()
                if (value != null && behaviorClass.isInstance(value)) return value
            }
            cursor = cursor.superclass
        }
        return null
    }

    fun currentState(behavior: Any): Int? {
        val field = stateField ?: return null
        return runCatching { field.getInt(behavior) }.getOrNull()
    }

    fun forceExpanded(behavior: Any, sheet: View) {
        runCatching { maxWidthMethod?.invoke(behavior, -1) }
        val state = currentState(behavior)
        if (state == STATE_EXPANDED) {
            if (sheet.top != 0) {
                sheet.offsetTopAndBottom(-sheet.top)
            }
            return
        }
        // Do not restart startSettling while the sheet is already settling to EXPANDED,
        // otherwise BottomSheetBehavior stays pinned in STATE_SETTLING (2), which causes
        // PlayerMainFragment.r1() to return early and skip binding song/lyrics fragments.
        if (state == STATE_SETTLING) return
        val setter = setStateMethod
        val invokedSetState = if (setter != null) {
            runCatching { setter.invoke(behavior, STATE_EXPANDED) }.isSuccess
        } else {
            false
        }
        if (!invokedSetState) {
            startSettlingMethod?.let { settle ->
                runCatching { settle.invoke(behavior, sheet, STATE_EXPANDED, false) }
            }
        }
    }

    fun installLocks(
        scope: HookRegistrationScope,
        isLockedBehavior: (behavior: Any, sheet: View?) -> Boolean,
        onCollapseRequested: (behavior: Any, sheet: View?) -> Unit = { _, _ -> },
    ) {
        setStateMethod?.let { method ->
            ModernXposedRuntime.hookMethod(method, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val behavior = param.thisObject ?: return
                    if (!isLockedBehavior(behavior, null)) return
                    val requested = param.args.getOrNull(0) as? Int ?: return
                    if (requested == STATE_COLLAPSED || requested == STATE_HIDDEN) {
                        onCollapseRequested(behavior, null)
                    }
                    if (requested != STATE_EXPANDED) {
                        param.args[0] = STATE_EXPANDED
                    }
                }
            }, scope)
        }

        startSettlingMethod?.let { method ->
            ModernXposedRuntime.hookMethod(method, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val behavior = param.thisObject ?: return
                    val sheet = param.args.getOrNull(0) as? View
                    if (!isLockedBehavior(behavior, sheet)) return
                    val requested = param.args.getOrNull(1) as? Int ?: return
                    if (requested == STATE_COLLAPSED || requested == STATE_HIDDEN) {
                        onCollapseRequested(behavior, sheet)
                    }
                    if (requested != STATE_EXPANDED) {
                        param.args[1] = STATE_EXPANDED
                        param.args[2] = false
                    }
                }
            }, scope)
        }

        for (touchMethod in touchMethods) {
            ModernXposedRuntime.hookMethod(touchMethod, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val behavior = param.thisObject ?: return
                    val sheet = param.args.getOrNull(1) as? View
                    if (isLockedBehavior(behavior, sheet)) {
                        param.result = false
                    }
                }
            }, scope)
        }

        for (scrollMethod in nestedScrollMethods) {
            ModernXposedRuntime.hookMethod(scrollMethod, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val behavior = param.thisObject ?: return
                    val sheet = param.args.getOrNull(1) as? View
                    if (isLockedBehavior(behavior, sheet)) {
                        param.result = false
                    }
                }
            }, scope)
        }
    }
}
