package dev.amenhancer.ultrawide.hook

import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Version-agnostic reflector for Apple Music's obfuscated `ConstraintLayout.LayoutParams`.
 *
 * Resolution order:
 * 1. Canonical (un-obfuscated) field name on `layoutParamsClass`.
 * 2. Dynamically discovered & per-version disk-cached field map (via DexKit bytecode analysis
 *    of `ConstraintLayout$LayoutParams.<init>` field-write sequence and type landmarks).
 * 3. Type-verified fallback map (for unit tests / pre-warmup calls).
 */
internal object ConstraintLayoutPane {
    private const val PARENT_ID = 0
    private const val PREFS_NAME = "ampp_cl_lp_symbols_v1"
    private const val CL_PREFIX = "androidx.constraintlayout.widget.ConstraintLayout\$"

    private val EXPECTED_TYPES: Map<String, Class<*>> = mapOf(
        "guideBegin" to Integer.TYPE,
        "guideEnd" to Integer.TYPE,
        "guidePercent" to java.lang.Float.TYPE,
        "leftToLeft" to Integer.TYPE,
        "leftToRight" to Integer.TYPE,
        "rightToLeft" to Integer.TYPE,
        "rightToRight" to Integer.TYPE,
        "topToTop" to Integer.TYPE,
        "topToBottom" to Integer.TYPE,
        "bottomToTop" to Integer.TYPE,
        "bottomToBottom" to Integer.TYPE,
        "startToEnd" to Integer.TYPE,
        "startToStart" to Integer.TYPE,
        "endToStart" to Integer.TYPE,
        "endToEnd" to Integer.TYPE,
        "dimensionRatio" to String::class.java,
        "matchConstraintDefaultWidth" to Integer.TYPE,
        "matchConstraintMinWidth" to Integer.TYPE,
        "matchConstraintMaxWidth" to Integer.TYPE,
        "matchConstraintPercentHeight" to java.lang.Float.TYPE,
        "orientation" to Integer.TYPE,
        "constrainedWidth" to java.lang.Boolean.TYPE,
    )

    private val FALLBACK_OBFUSCATED_FIELD_NAMES = mapOf(
        "guideBegin" to "a",
        "guideEnd" to "b",
        "guidePercent" to "c",
        "leftToLeft" to "e",
        "leftToRight" to "f",
        "rightToLeft" to "g",
        "rightToRight" to "h",
        "topToTop" to "i",
        "topToBottom" to "j",
        "bottomToTop" to "k",
        "bottomToBottom" to "l",
        "orientation" to "V",
        "endToStart" to "u",
        "endToEnd" to "v",
        "startToEnd" to "s",
        "startToStart" to "t",
        "dimensionRatio" to "G",
        "matchConstraintDefaultWidth" to "L",
        "matchConstraintMinWidth" to "N",
        "matchConstraintMaxWidth" to "P",
        "matchConstraintPercentHeight" to "S",
        "constrainedWidth" to "W",
    )

    @Volatile
    private var dynamicFieldNames: Map<String, String> = emptyMap()

    private val resolvedFieldCache = ConcurrentHashMap<Pair<Class<*>, String>, Field>()

    internal data class FieldWrite(val name: String, val typeName: String)

    /**
     * Resolves obfuscated `ConstraintLayout.LayoutParams` field names once per host APK build
     * (using disk cache first, then DexKit bytecode inspection on host updates).
     */
    fun warmUp(context: Context, classLoader: ClassLoader) {
        if (dynamicFieldNames.isNotEmpty()) return
        runCatching {
            val lpClass = findLayoutParamsClass(classLoader) ?: return
            if (dualPaneField(lpClass, "startToStart") != null) return

            val versionKey = hostVersionKey(context)
            val prefs = (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString("version", null) == versionKey) {
                prefs.getString("map", null)?.let { raw ->
                    val parsed = decodeMap(raw)
                    if (validateMap(lpClass, parsed)) {
                        dynamicFieldNames = parsed
                        resolvedFieldCache.clear()
                        return
                    }
                }
            }

            val discovered = discoverViaDexKit(context, classLoader, lpClass)
            if (discovered.isNotEmpty() && validateMap(lpClass, discovered)) {
                dynamicFieldNames = discovered
                resolvedFieldCache.clear()
                prefs.edit()
                    .putString("version", versionKey)
                    .putString("map", encodeMap(discovered))
                    .apply()
                ModernXposedRuntime.log("ConstraintLayout.LayoutParams fields resolved dynamically (${discovered.size} fields on ${lpClass.name})")
            }
        }.onFailure { error ->
            ModernXposedRuntime.log("ConstraintLayout.LayoutParams dynamic warmup skipped; retaining fallback", error)
        }
    }

    fun artworkLayoutLease(artwork: View): TabletArtworkLayoutLease =
        TabletArtworkLayoutLease(artwork, ::constraintField)

    /** Mirrors the landscape lyrics-sheet top constraint without changing its parent tree. */
    fun anchorTopToParent(view: View, resourceName: String) {
        val params = constraintMarginParams(view, resourceName)
        params.setInt("topToTop", PARENT_ID)
        params.setInt("topToBottom", -1)
        view.layoutParams = params
        view.requestLayout()
    }

    internal fun constraintField(layoutParamsClass: Class<*>, canonicalName: String): Field? {
        resolvedFieldCache[layoutParamsClass to canonicalName]?.let { return it }
        dualPaneField(layoutParamsClass, canonicalName)?.let { field ->
            resolvedFieldCache[layoutParamsClass to canonicalName] = field
            return field
        }
        if (!layoutParamsClass.name.startsWith(CL_PREFIX)) {
            return null
        }
        val expectedType = EXPECTED_TYPES[canonicalName]
        val dynamicName = dynamicFieldNames[canonicalName]
        if (dynamicName != null) {
            dualPaneField(layoutParamsClass, dynamicName)
                ?.takeIf { expectedType == null || it.type == expectedType }
                ?.let { field ->
                    resolvedFieldCache[layoutParamsClass to canonicalName] = field
                    return field
                }
        }
        val fallbackName = FALLBACK_OBFUSCATED_FIELD_NAMES[canonicalName] ?: return null
        return dualPaneField(layoutParamsClass, fallbackName)
            ?.takeIf { expectedType == null || it.type == expectedType }
            ?.also { field -> resolvedFieldCache[layoutParamsClass to canonicalName] = field }
    }

    /**
     * Pure, testable parser mapping ordered constructor field writes of AndroidX
     * `ConstraintLayout.LayoutParams` to canonical names using unambiguous type landmarks.
     */
    internal fun parseFieldMapFromOrderedWrites(writes: List<FieldWrite>): Map<String, String> {
        // Deduplicate preserving first write order.
        val ordered = ArrayList<FieldWrite>(writes.size)
        val seen = HashSet<String>()
        for (w in writes) {
            if (seen.add(w.name)) ordered.add(w)
        }
        if (ordered.size < 30) return emptyMap()

        val result = LinkedHashMap<String, String>()

        // Landmark 1: guideBegin(int), guideEnd(int), guidePercent(float) at the start of <init>
        val guidePercentIdx = (2 until minOf(ordered.size, 8)).firstOrNull { i ->
            ordered[i].typeName == "float" &&
                ordered[i - 1].typeName == "int" &&
                ordered[i - 2].typeName == "int"
        } ?: return emptyMap()
        result["guideBegin"] = ordered[guidePercentIdx - 2].name
        result["guideEnd"] = ordered[guidePercentIdx - 1].name
        result["guidePercent"] = ordered[guidePercentIdx].name

        // Skip optional guidelineUseRtl (boolean in ConstraintLayout 2.1+)
        var cursor = guidePercentIdx + 1
        if (cursor < ordered.size && ordered[cursor].typeName == "boolean") {
            cursor++
        }

        // Block 2: leftToLeft .. bottomToBottom (8 ints), followed by baseline/circle ints + circleAngle(float)
        val circleAngleIdx = (cursor + 9 until minOf(ordered.size, cursor + 20)).firstOrNull { i ->
            ordered[i].typeName == "float" && ordered[i - 1].typeName == "int"
        } ?: return emptyMap()
        val anchorNames = listOf(
            "leftToLeft", "leftToRight", "rightToLeft", "rightToRight",
            "topToTop", "topToBottom", "bottomToTop", "bottomToBottom",
        )
        for (offset in anchorNames.indices) {
            val fw = ordered.getOrNull(cursor + offset) ?: return emptyMap()
            if (fw.typeName != "int") return emptyMap()
            result[anchorNames[offset]] = fw.name
        }

        // Landmark 2: 4 RTL anchors immediately after circleAngle(float)
        val rtlStart = circleAngleIdx + 1
        val rtlNames = listOf("startToEnd", "startToStart", "endToStart", "endToEnd")
        for (offset in rtlNames.indices) {
            val fw = ordered.getOrNull(rtlStart + offset) ?: return emptyMap()
            if (fw.typeName != "int") return emptyMap()
            result[rtlNames[offset]] = fw.name
        }

        // Landmark 3: First String field after RTL anchors is `dimensionRatio`
        val dimRatioIdx = (rtlStart + 4 until ordered.size).firstOrNull { i ->
            ordered[i].typeName == "java.lang.String"
        } ?: return emptyMap()
        result["dimensionRatio"] = ordered[dimRatioIdx].name

        // After dimensionRatio(String): horizontalWeight(F), verticalWeight(F), then 8 ints:
        // [0]horizontalChainStyle [1]verticalChainStyle [2]matchConstraintDefaultWidth
        // [3]matchConstraintDefaultHeight [4]matchConstraintMinWidth [5]matchConstraintMinHeight
        // [6]matchConstraintMaxWidth [7]matchConstraintMaxHeight
        // followed by 2 floats: [0]matchConstraintPercentWidth [1]matchConstraintPercentHeight
        // followed by 3 ints: [0]editorAbsoluteX [1]editorAbsoluteY [2]orientation
        // followed by 2 booleans: [0]constrainedWidth [1]constrainedHeight
        val intsStart = (dimRatioIdx + 1 until minOf(ordered.size, dimRatioIdx + 8)).firstOrNull { i ->
            ordered[i].typeName == "int"
        } ?: return emptyMap()
        val intBlockEnd = (intsStart until ordered.size).firstOrNull { i ->
            ordered[i].typeName != "int"
        } ?: return emptyMap()
        val intCount = intBlockEnd - intsStart
        if (intCount >= 8) {
            result["matchConstraintDefaultWidth"] = ordered[intsStart + 2].name
            result["matchConstraintMinWidth"] = ordered[intsStart + 4].name
            result["matchConstraintMaxWidth"] = ordered[intsStart + 6].name
        }

        if (intBlockEnd + 1 < ordered.size &&
            ordered[intBlockEnd].typeName == "float" &&
            ordered[intBlockEnd + 1].typeName == "float"
        ) {
            result["matchConstraintPercentHeight"] = ordered[intBlockEnd + 1].name
            val postFloatStart = intBlockEnd + 2
            if (postFloatStart + 2 < ordered.size &&
                ordered[postFloatStart].typeName == "int" &&
                ordered[postFloatStart + 1].typeName == "int" &&
                ordered[postFloatStart + 2].typeName == "int"
            ) {
                result["orientation"] = ordered[postFloatStart + 2].name
                val boolIdx = postFloatStart + 3
                if (boolIdx < ordered.size && ordered[boolIdx].typeName == "boolean") {
                    result["constrainedWidth"] = ordered[boolIdx].name
                }
            }
        }

        return result
    }

    private fun discoverViaDexKit(
        context: Context,
        classLoader: ClassLoader,
        lpClass: Class<*>,
    ): Map<String, String> = runCatching {
        DexKitSupport.withBridge(context, classLoader) { bridge ->
            val clsData = bridge.getClassData(lpClass.name) ?: return@withBridge emptyMap()
            // Prefer simple constructors (<init>(int) or <init>(int, int)) that initialize every field in declaration order.
            val ctors = clsData.methods
                .filter { it.isConstructor && (it.paramCount == 1 || it.paramCount == 2) }
                .sortedBy { ctor ->
                    when {
                        ctor.paramTypeNames == listOf("int", "int") -> 0
                        ctor.paramTypeNames == listOf("int") -> 1
                        else -> 2
                    }
                }
            for (ctor in ctors) {
                val writes = ctor.usingFields
                    .filter { usage ->
                        usage.usingType.isWrite() && usage.field.declaredClassName == lpClass.name
                    }
                    .map { usage -> FieldWrite(usage.field.name, usage.field.typeName) }
                val parsed = parseFieldMapFromOrderedWrites(writes)
                if (parsed.size >= 15) return@withBridge parsed
            }
            emptyMap()
        }
    }.getOrDefault(emptyMap())

    private fun findLayoutParamsClass(classLoader: ClassLoader): Class<*>? {
        runCatching {
            classLoader.loadClass("androidx.constraintlayout.widget.ConstraintLayout\$LayoutParams")
        }.getOrNull()?.let { return it }
        val cl = runCatching {
            classLoader.loadClass("androidx.constraintlayout.widget.ConstraintLayout")
        }.getOrNull() ?: return null
        return cl.declaredClasses.firstOrNull { inner ->
            !Modifier.isAbstract(inner.modifiers) &&
                ViewGroup.MarginLayoutParams::class.java.isAssignableFrom(inner)
        }
    }

    private fun validateMap(lpClass: Class<*>, map: Map<String, String>): Boolean {
        val required = listOf("leftToLeft", "topToTop", "startToStart", "endToEnd", "dimensionRatio")
        if (!required.all { map.containsKey(it) }) return false
        for ((canonical, fieldName) in map) {
            val expectedType = EXPECTED_TYPES[canonical] ?: continue
            val field = dualPaneField(lpClass, fieldName) ?: return false
            if (field.type != expectedType) return false
        }
        return true
    }

    private fun encodeMap(map: Map<String, String>): String {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        return obj.toString()
    }

    private fun decodeMap(raw: String): Map<String, String> = runCatching {
        val obj = JSONObject(raw)
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.getString(k)
        }
        out
    }.getOrDefault(emptyMap())

    @Suppress("DEPRECATION")
    private fun hostVersionKey(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        "${info.versionName.orEmpty()}:$code:${info.lastUpdateTime}"
    }.getOrDefault("unknown")

    private fun constraintMarginParams(view: View, resourceName: String): ViewGroup.MarginLayoutParams {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams
            ?: error("$resourceName does not use MarginLayoutParams")
        check(constraintField(params.javaClass, "startToStart") != null) {
            "$resourceName does not use ConstraintLayout params: " + params.javaClass.name
        }
        return params
    }

    private fun ViewGroup.MarginLayoutParams.setInt(fieldName: String, value: Int) {
        val field = constraintField(javaClass, fieldName)
            ?: error("ConstraintLayout.LayoutParams.$fieldName was unavailable on ${javaClass.name}")
        field.setInt(this, value)
    }
}
