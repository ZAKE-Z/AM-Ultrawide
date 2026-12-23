package dev.amenhancer.ultrawide.hook

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically resolved accessors for Apple Music's unobfuscated
 * `com.apple.android.music.common.views.AlphaGradientFrameLayout`.
 *
 * Uses unobfuscated public getters + field/method shape matching so fade masks
 * continue working across Apple Music R8 obfuscation updates without hardcoded
 * field or method names.
 */
internal data class AlphaGradientContract(
    val verticalEdges: List<Field>,
    val horizontalEdges: List<Field>,
    val topFadeColors: Field,
    val bottomFadeColors: Field,
    val topFadePositions: Field,
    val bottomFadePositions: Field,
    val getFadeSizes: Method,
    val getBottomFadeColors: Method,
    val getBottomFadePositions: Method,
    val setFadeSizes: Method,
    val setBottomFade: Method,
) {
    companion object {
        const val CLASS_NAME = "com.apple.android.music.common.views.AlphaGradientFrameLayout"

        private val cache = ConcurrentHashMap<Class<*>, AlphaGradientContract?>()

        /**
         * Optional edge field names discovered via profile or DexKit (e.g. vertical=["U","V"],
         * horizontal=["W","a0"]). If absent, falls back to inspecting known field shapes.
         */
        @Volatile
        var discoveredVerticalEdgeNames: List<String>? = null

        @Volatile
        var discoveredHorizontalEdgeNames: List<String>? = null

        fun resolve(type: Class<*>): AlphaGradientContract? {
            if (type.name != CLASS_NAME) return null
            cache[type]?.let { return it }
            val resolved = runCatching { build(type) }.getOrNull()
            if (resolved != null) cache[type] = resolved
            return resolved
        }

        private fun build(type: Class<*>): AlphaGradientContract {
            val instanceFields = type.declaredFields
                .filterNot { Modifier.isStatic(it.modifiers) }
                .onEach { it.isAccessible = true }

            val getFadeSizes = type.getMethod("getFadeSizes")
            val getBottomFadeColors = type.getMethod("getBottomFadeColors")
            val getBottomFadePositions = type.getMethod("getBottomFadePositions")

            val setFadeSizes = type.declaredMethods.singleOrNull { m ->
                !Modifier.isStatic(m.modifiers) &&
                    !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
            }?.apply { isAccessible = true }
                ?: type.getDeclaredMethod("d", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }

            val setBottomFade = type.declaredMethods.singleOrNull { m ->
                !Modifier.isStatic(m.modifiers) &&
                    !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(IntArray::class.java, FloatArray::class.java))
            }?.apply { isAccessible = true }
                ?: type.getDeclaredMethod("b", IntArray::class.java, FloatArray::class.java).apply { isAccessible = true }

            val intArrayFields = instanceFields.filter { it.type == IntArray::class.java }
            val floatArrayFields = instanceFields.filter { it.type == FloatArray::class.java }
            check(intArrayFields.size >= 2 && floatArrayFields.size >= 2) {
                "AlphaGradientFrameLayout array fields missing: ints=${intArrayFields.size} floats=${floatArrayFields.size}"
            }
            // Known stable ordering: a=topColors, b=bottomColors, e=topPositions, f=bottomPositions
            // Fallback to sorted declaration order if renamed.
            val topColors = intArrayFields.firstOrNull { it.name == "a" } ?: intArrayFields[0]
            val bottomColors = intArrayFields.firstOrNull { it.name == "b" && it !== topColors }
                ?: intArrayFields.first { it !== topColors }
            val topPositions = floatArrayFields.firstOrNull { it.name == "e" } ?: floatArrayFields[0]
            val bottomPositions = floatArrayFields.firstOrNull { it.name == "f" && it !== topPositions }
                ?: floatArrayFields.first { it !== topPositions }

            val boolFieldsByName = instanceFields.filter { it.type == Boolean::class.javaPrimitiveType }.associateBy { it.name }
            val (verticalNames, horizontalNames) = resolveEdgeNames(boolFieldsByName.keys)
            val vertical = verticalNames.map { checkNotNull(boolFieldsByName[it]) { "Missing vertical edge field $it" } }
            val horizontal = horizontalNames.map { checkNotNull(boolFieldsByName[it]) { "Missing horizontal edge field $it" } }

            return AlphaGradientContract(
                verticalEdges = vertical,
                horizontalEdges = horizontal,
                topFadeColors = topColors,
                bottomFadeColors = bottomColors,
                topFadePositions = topPositions,
                bottomFadePositions = bottomPositions,
                getFadeSizes = getFadeSizes,
                getBottomFadeColors = getBottomFadeColors,
                getBottomFadePositions = getBottomFadePositions,
                setFadeSizes = setFadeSizes,
                setBottomFade = setBottomFade,
            )
        }

        private fun resolveEdgeNames(availableBooleans: Set<String>): Pair<List<String>, List<String>> {
            val dv = discoveredVerticalEdgeNames
            val dh = discoveredHorizontalEdgeNames
            if (!dv.isNullOrEmpty() && !dh.isNullOrEmpty() &&
                dv.all { it in availableBooleans } && dh.all { it in availableBooleans }
            ) {
                return dv to dh
            }
            val knownPairs = listOf(
                listOf("U", "V") to listOf("W", "a0"),
                listOf("V", "W") to listOf("a0", "b0"),
                listOf("T", "U") to listOf("V", "W"),
            )
            knownPairs.firstOrNull { (v, h) ->
                v.all { it in availableBooleans } && h.all { it in availableBooleans }
            }?.let { return it }
            // Fallback: AlphaGradientFrameLayout declares 4 consecutive edge booleans (top, bottom, left, right)
            val sorted = availableBooleans.toList()
            check(sorted.size >= 4) { "AlphaGradientFrameLayout boolean edge fields unavailable: $sorted" }
            return sorted.subList(0, 2) to sorted.subList(2, 4)
        }
    }
}
