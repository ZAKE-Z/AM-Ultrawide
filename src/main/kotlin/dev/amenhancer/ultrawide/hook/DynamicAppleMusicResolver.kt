package dev.amenhancer.ultrawide.hook

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.os.Bundle
import android.os.Looper
import android.util.Size
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfile
import dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfiles
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Version-agnostic symbol resolver for Apple Music 7.0+ (Fragment architecture).
 *
 * Resolution order:
 * 1. Fast-path bundled verified profile (e.g. 7.0.0..7.0.3), validated via reflection.
 * 2. Per-version disk cache (`SharedPreferences`), keyed by `(packageName, versionCode, lastUpdateTime)`.
 * 3. Live semantic discovery via Reflection + DexKit 2.2.0 bytecode inspection, then cached to disk.
 *
 * When Apple Music ships a new 7.x update that shifts R8/ProGuard names, Tier 3 automatically
 * adapts without requiring a module update.
 */
internal object DynamicAppleMusicResolver {
    private const val PREFS_NAME = "ampp-dynamic-symbols-v1"
    private const val RESOLVER_SCHEMA_VERSION = 3

    const val PLAYER_MAIN_FRAGMENT = "com.apple.android.music.player.fragment.PlayerMainFragment"
    const val PLAYER_SONG_FRAGMENT = "com.apple.android.music.player.fragment.PlayerSongViewFragment"
    const val PLAYER_SONG_LISTENER = "com.apple.android.music.player.fragment.PlayerSongViewFragment\$PlayerListener"
    const val PLAYER_LYRICS_FRAGMENT = "com.apple.android.music.player.fragment.PlayerLyricsViewFragment"
    const val LYRICS_BACKGROUND_VIEW = "com.apple.android.music.player.LyricsBackgroundLayerView"
    const val FLEXBOX_LAYOUT = "com.apple.android.music.common.views.FullWidthAlphaGradientFlexboxLayout"
    const val PLAYBACK_ITEM = "com.apple.android.music.model.PlaybackItem"
    const val BASE_CONTENT_ITEM = "com.apple.android.music.model.BaseContentItem"
    const val BAG_CONFIG = "com.apple.android.music.storeapi.model.BagConfig"
    const val BOTTOM_SHEET_BEHAVIOR = "com.google.android.material.bottomsheet.BottomSheetBehavior"
    const val VIEW_DATA_BINDING = "androidx.databinding.ViewDataBinding"
    const val MUTABLE_LIVE_DATA = "androidx.lifecycle.MutableLiveData"
    const val CONSTRAINT_LAYOUT = "androidx.constraintlayout.widget.ConstraintLayout"
    const val BARRIER = "androidx.constraintlayout.widget.Barrier"
    const val GUIDELINE = "androidx.constraintlayout.widget.Guideline"
    const val RECYCLER_VIEW = "androidx.recyclerview.widget.RecyclerView"

    private val memoryCache = ConcurrentHashMap<String, AppleMusicHostProfile>()

    /** True on any Apple Music 7.0+ build that uses the Fragment-based player architecture. */
    fun isSupportedHost(classLoader: ClassLoader): Boolean =
        loadClassOrNull(classLoader, PLAYER_MAIN_FRAGMENT) != null &&
            loadClassOrNull(classLoader, PLAYER_SONG_FRAGMENT) != null &&
            loadClassOrNull(classLoader, PLAYER_LYRICS_FRAGMENT) != null

    fun resolveProfile(
        context: Context,
        classLoader: ClassLoader,
        build: TargetBuild,
    ): AppleMusicHostProfile {
        val cacheKey = buildCacheKey(context, build)
        memoryCache[cacheKey]?.let { return it }

        // Tier 1: Bundled fast-path verified profile (validated via reflection)
        AppleMusicHostProfiles.find(build.packageName, build.versionName, build.versionCode)?.let { bundled ->
            val valid = runCatching {
                FragmentDualPanePreflight.resolve(classLoader, bundled)
                applyDiscoveredGradientEdges(bundled)
                bundled
            }.getOrNull()
            if (valid != null) {
                memoryCache[cacheKey] = valid
                ModernXposedRuntime.log("AM++ symbols: matched bundled fast-path profile ${bundled.id}")
                return valid
            }
        }

        // Tier 2: Disk cache for this exact APK build + update time
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(cacheKey, null)?.let { cachedJson ->
            val cachedProfile = runCatching {
                val profile = AppleMusicHostProfile(JSONObject(cachedJson))
                FragmentDualPanePreflight.resolve(classLoader, profile)
                applyDiscoveredGradientEdges(profile)
                profile
            }.onFailure {
                ModernXposedRuntime.log("AM++ symbols: cached profile invalid, re-discovering: ${it.message}")
                prefs.edit().remove(cacheKey).apply()
            }.getOrNull()
            if (cachedProfile != null) {
                memoryCache[cacheKey] = cachedProfile
                ModernXposedRuntime.log("AM++ symbols: loaded verified disk cache for ${build.displayName}")
                return cachedProfile
            }
        }

        // Tier 3: Live Reflection + DexKit discovery
        ModernXposedRuntime.log("AM++ symbols: running dynamic discovery for ${build.displayName}")
        val discovered = DexKitSupport.withBridge(context, classLoader) { bridge ->
            discover(classLoader, build, bridge)
        }
        // Validate required dual-pane contracts before caching
        FragmentDualPanePreflight.resolve(classLoader, discovered)
        applyDiscoveredGradientEdges(discovered)

        prefs.edit()
            .clear()
            .putString(cacheKey, discovered.document.toString())
            .apply()
        memoryCache[cacheKey] = discovered
        ModernXposedRuntime.log("AM++ symbols: dynamically resolved and cached ${build.displayName}")
        return discovered
    }

    /** Returns the already-resolved profile for this process, if available. */
    fun activeProfile(): AppleMusicHostProfile? = memoryCache.values.firstOrNull()

    private fun applyDiscoveredGradientEdges(profile: AppleMusicHostProfile) {
        val edges = profile.document.optJSONObject("layoutVariants")
            ?.optJSONArray("gradientEdges")
            ?.optJSONObject(0) ?: return
        val vertical = edges.optJSONArray("vertical")?.let { a -> List(a.length()) { a.getString(it) } }
        val horizontal = edges.optJSONArray("horizontal")?.let { a -> List(a.length()) { a.getString(it) } }
        if (!vertical.isNullOrEmpty() && !horizontal.isNullOrEmpty()) {
            AlphaGradientContract.discoveredVerticalEdgeNames = vertical
            AlphaGradientContract.discoveredHorizontalEdgeNames = horizontal
        }
    }

    private fun buildCacheKey(context: Context, build: TargetBuild): String {
        val lastUpdateTime = runCatching {
            context.packageManager.getPackageInfo(build.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return "${build.packageName}|${build.versionCode}|$lastUpdateTime|s=$RESOLVER_SCHEMA_VERSION"
    }

    /**
     * Core semantic discovery pass. Uses unobfuscated Apple Music 7.0+ anchor classes + Java
     * reflection + DexKit bytecode analysis (callers, invokes, string constants, field reads/writes).
     */
    internal fun discover(
        loader: ClassLoader,
        build: TargetBuild,
        bridge: DexKitBridge,
    ): AppleMusicHostProfile {
        val controller = loader.loadClass(PLAYER_MAIN_FRAGMENT)
        val song = loader.loadClass(PLAYER_SONG_FRAGMENT)
        val songListener = loader.loadClass(PLAYER_SONG_LISTENER)
        val lyrics = loader.loadClass(PLAYER_LYRICS_FRAGMENT)
        val bagConfig = loader.loadClass(BAG_CONFIG)
        val baseContentItem = loader.loadClass(BASE_CONTENT_ITEM)
        val playbackItem = loader.loadClass(PLAYBACK_ITEM)
        val behaviorClass = loader.loadClass(BOTTOM_SHEET_BEHAVIOR)
        val viewDataBinding = loader.loadClass(VIEW_DATA_BINDING)
        val mutableLiveData = loader.loadClass(MUTABLE_LIVE_DATA)
        val constraintLayout = loader.loadClass(CONSTRAINT_LAYOUT)
        val barrier = loader.loadClass(BARRIER)
        val guideline = loader.loadClass(GUIDELINE)
        val recyclerView = loader.loadClass(RECYCLER_VIEW)
        val alphaGradient = loader.loadClass(AlphaGradientContract.CLASS_NAME)
        val flexboxClass = loader.loadClass(FLEXBOX_LAYOUT)

        fun <T> step(name: String, block: () -> T): T = try {
            block()
        } catch (error: Throwable) {
            throw IllegalStateException("$name failed: ${error.message ?: error.javaClass.simpleName}", error)
        }

        // --- 1. AndroidX Fragment base, FragmentManager, FragmentTransaction ---
        val fragmentBase = walkSuperclasses(controller).first { cls ->
            cls.name.startsWith("androidx.fragment.app.") &&
                cls.declaredMethods.any { it.name == "getChildFragmentManager" && it.parameterCount == 0 }
        }
        val getContextMethod = fragmentBase.getDeclaredMethod("getContext")
        val getParentMethod = fragmentBase.getDeclaredMethod("getParentFragment")
        val getIdMethod = fragmentBase.getDeclaredMethod("getId")
        val getViewMethod = fragmentBase.getDeclaredMethod("getView")
        val getChildManagerMethod = fragmentBase.getDeclaredMethod("getChildFragmentManager")
        val fragmentDestroyViewMethod = fragmentBase.getDeclaredMethod("onDestroyView")
        val managerClass = getChildManagerMethod.returnType

        val transactionClass = step("transaction class") { findBackStackRecordClass(loader, bridge, managerClass) }
        val transactionBase = checkNotNull(transactionClass.superclass) { "Transaction superclass missing" }
        val transactionCtor = step("transaction constructor") { transactionClass.getDeclaredConstructor(managerClass) }

        val stateSavedMethod = step("fragment manager state saved") { findFragmentManagerStateSaved(loader, bridge, managerClass) }
        val findFragmentMethod = step("fragment manager find by tag") { findFragmentManagerFindByTag(loader, bridge, managerClass, fragmentBase, controller) }
        val replaceMethod = step("transaction replace") { findTransactionReplace(loader, bridge, transactionBase, fragmentBase, controller) }
        val onCommitMethod = step("transaction onCommit") { findTransactionOnCommit(loader, bridge, transactionBase) }
        val showMethod = step("transaction show") { findTransactionOp(loader, bridge, transactionClass, fragmentBase, "Cannot show Fragment", controller) }
        val removeMethod = step("transaction remove") { findTransactionOp(loader, bridge, transactionClass, fragmentBase, "Cannot remove Fragment", controller) }
        val commitMethod = step("transaction commit") { findTransactionCommit(loader, bridge, transactionClass) }

        // --- 2. PlayerMainFragment members ---
        val paneField = step("pane field") {
            controller.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type.isEnum &&
                    f.type.enumConstants.orEmpty().map { (it as Enum<*>).name }
                        .containsAll(listOf("SONG", "LYRICS", "QUEUE"))
            }
        }
        val stateEnum = paneField.type
        val fragmentAccessor = step("pane fragment accessor") {
            stateEnum.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.parameterCount == 0 && fragmentBase.isAssignableFrom(m.returnType)
            }
        }
        val tagAccessor = step("pane tag accessor") {
            stateEnum.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.parameterCount == 0 && m.returnType == String::class.java &&
                    m.name !in setOf("name", "toString")
            }
        }

        val initMethod = step("controller initialize") {
            controller.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(bagConfig))
            }
        }
        val createViewMethod = controller.getDeclaredMethod(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val selectPaneMethod = step("controller selectPane") {
            controller.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(stateEnum, Bundle::class.java))
            }
        }
        val resumeMethod = controller.getDeclaredMethod("onResume")
        val destroyViewMethod = controller.getDeclaredMethod("onDestroyView")
        val paneBaseClass = checkNotNull(song.superclass) { "PlayerSongViewFragment superclass missing" }
        val paneViewCreatedMethod = findDeclaredInHierarchy(paneBaseClass, "onViewCreated", View::class.java, Bundle::class.java)

        val behaviorField = step("behavior field") {
            controller.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == behaviorClass
            }
        }
        val currentItemField = step("current item field") {
            val candidates = controller.declaredFields.filter { f ->
                !Modifier.isStatic(f.modifiers) && (f.type == playbackItem || f.type == baseContentItem)
            }
            candidates.firstOrNull { it.type == playbackItem }
                ?: candidates.singleOrNull { it.type == baseContentItem }
                ?: error("PlayerMainFragment current playback item field not found")
        }
        val nativeCoverMethod = step("native cover accessor") {
            controller.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) && !m.isBridge &&
                    m.returnType == View::class.java && m.parameterTypes.contentEquals(arrayOf(controller))
            } ?: run {
                val instanceCandidates = controller.declaredMethods.filter { m ->
                    !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                        m.returnType == View::class.java && m.parameterCount == 0
                }
                instanceCandidates.singleOrNull() ?: run {
                    val referenced = instanceCandidates.filter { candidate ->
                        controller.declaredClasses.any { inner ->
                            inner.declaredMethods.any { innerMethod ->
                                !Modifier.isStatic(innerMethod.modifiers) && !innerMethod.isSynthetic && !innerMethod.isBridge &&
                                    innerMethod.returnType == Void.TYPE &&
                                    innerMethod.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType)) &&
                                    bridge.getMethodData(innerMethod)?.invokes?.any {
                                        it.declaredClassName == controller.name && it.methodName == candidate.name
                                    } == true
                            }
                        }
                    }
                    referenced.firstOrNull() ?: instanceCandidates.firstOrNull()
                } ?: error("PlayerMainFragment cover accessor not found (instance candidates=${instanceCandidates.size})")
            }
        }

        val (callbackField, callbackOwnerField, coverFrameMethod, resetCoverMethod) =
            step("cover callback") { findCoverCallback(loader, bridge, controller, nativeCoverMethod) }

        val paneLiveDataField = step("pane live data") { findPaneLiveDataField(loader, bridge, controller, mutableLiveData, selectPaneMethod) }
        val setPaneMethod = mutableLiveData.getDeclaredMethod("setValue", Any::class.java)
        val (enteringField, transitioningField) = step("transition bools") { findTransitionBooleans(loader, bridge, controller, selectPaneMethod) }
        val lyricsVisibilityMethod = step("lyrics visibility") { findLyricsVisibilityMethod(loader, bridge, controller, selectPaneMethod, currentItemField) }
        val refreshMethod = step("refresh") { findRefreshMethod(loader, bridge, controller, paneField, behaviorField, selectPaneMethod, lyricsVisibilityMethod) }

        val behaviorStateField = step("behavior state field") { findBottomSheetStateField(loader, bridge, behaviorClass) }
        val expandedSheetTopMethod = step("expanded sheet top") { findBottomSheetExpandedOffset(loader, bridge, behaviorClass, coverFrameMethod) }

        val bindingRootField = step("binding root field") {
            viewDataBinding.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == View::class.java
            }
        }
        val executeBindingMethod = step("execute binding method") { findExecuteBindingMethod(loader, bridge, viewDataBinding) }
        val supportsLyricsMethod = step("supports lyrics") { findSupportsLyricsMethod(loader, bridge, playbackItem, controller, lyrics) }
        val offlineLyricsMethod = step("offline lyrics") { playbackItem.getDeclaredMethod("hasOfflineLyrics") }

        // --- 3. PlayerLyricsViewFragment & RecyclerView ---
        val lyricsCreateView = lyrics.getDeclaredMethod(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val lyricsResume = lyrics.getDeclaredMethod("onResume")
        val lyricsDestroyView = lyrics.getDeclaredMethod("onDestroyView")
        val lyricsBindingField = step("lyrics binding field") {
            lyrics.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && viewDataBinding.isAssignableFrom(f.type)
            }
        }
        val lyricsBindingClass = lyricsBindingField.type
        val lyricsContainerField = step("lyrics container field") {
            lyricsBindingClass.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == constraintLayout
            }
        }
        val lyricsRecyclerField = step("lyrics recycler field") {
            lyricsBindingClass.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == recyclerView
            }
        }
        val lyricsGradientsField = step("lyrics gradients field") {
            lyricsBindingClass.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == alphaGradient
            }
        }
        val lyricsBindingContainerField = step("lyrics binding container field") {
            lyricsBindingClass.declaredFields.first { f ->
                !Modifier.isStatic(f.modifiers) && f.type == FrameLayout::class.java
            }
        }
        val lyricsBindingControlsField = step("lyrics binding controls field") {
            val candidates = lyricsBindingClass.declaredFields.filter { f ->
                !Modifier.isStatic(f.modifiers) && viewDataBinding.isAssignableFrom(f.type)
            }
            when {
                candidates.size == 1 -> candidates.single()
                candidates.isEmpty() -> error("No ViewDataBinding field on ${lyricsBindingClass.name}")
                else -> {
                    val viewMethods = lyrics.declaredMethods.filter { m ->
                        !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                            m.returnType == View::class.java && m.parameterCount == 0 && m.name != "getView"
                    }
                    val candidateTypes = candidates.associateBy { it.type.name }
                    val referenced = viewMethods.flatMap { m ->
                        bridge.getMethodData(m)?.usingFields.orEmpty()
                    }.filter { usage ->
                        usage.field.declaredClassName == lyricsBindingClass.name &&
                            usage.field.typeName in candidateTypes
                    }.map { it.field.fieldName }.toSet()
                    // Controls binding owns nested ViewDataBinding(s) (expanded/mini controls), unlike
                    // auxiliary card sub-bindings; and is read by the View-returning controls methods.
                    val ownsNestedBinding = { f: Field ->
                        f.type.declaredFields.any { !Modifier.isStatic(it.modifiers) && viewDataBinding.isAssignableFrom(it.type) }
                    }
                    candidates.firstOrNull { it.name in referenced && ownsNestedBinding(it) }
                        ?: candidates.firstOrNull { it.name in referenced }
                        ?: candidates.firstOrNull(ownsNestedBinding)
                        ?: candidates.firstOrNull { it.name == "c0" }
                        ?: candidates.first()
                }
            }
        }
        val installedPointerField = lyrics.declaredFields.firstOrNull { f ->
            !Modifier.isStatic(f.modifiers) && !Modifier.isFinal(f.modifiers) &&
                f.type.name.endsWith("SongInfo\$SongInfoPtr")
        }

        val (syncFirstField, syncSecondField, metricOffsetField, metricStartField, metricEndField) =
            step("lyrics sync metrics") { findLyricsSyncMetrics(lyrics) }
        val lyricsMetricsMethod = step("lyrics metrics method") { findLyricsMetricsMethod(loader, bridge, lyrics, syncFirstField, syncSecondField) }
        val lyricsChromeMethod = step("lyrics chrome method") {
            walkSuperclasses(lyrics).firstNotNullOf { cls ->
                cls.declaredMethods.singleOrNull { m ->
                    !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                        m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, IntArray::class.java))
                }
            }
        }
        val lyricsControlsMethod = step("lyrics controls method") { findLyricsControlsMethod(loader, bridge, lyrics, lyricsBindingControlsField) }

        val (rvListenerClass, rvRegisterListener, rvListenerList, rvAttachMethod, rvDetachMethod, rvRefreshMethod) =
            step("recycler members") { findRecyclerViewMembers(loader, bridge, recyclerView) }

        // --- 4. Karaoke Width ---
        val (karaokeAdapterField, karaokeAdapterClass, rvHolderClass, rvItemField, karaokeBindMethod,
            karaokeWidthField, karaokeHolderBindingClass, karaokeBindingField, karaokeBindingClass, karaokeFlexboxField) =
            step("karaoke width") { findKaraokeWidthMembers(loader, bridge, lyrics, recyclerView, viewDataBinding, flexboxClass) }

        // --- 5. Tablet Video Handoff ---
        val videoListenerOwner = step("video listener owner") {
            songListener.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == song
            }
        }
        val videoMetadataMethod = step("video metadata method") {
            songListener.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.name == "onMediaMetadataChanged" && m.parameterCount == 1
            }
        }
        val videoMetadataClass = videoMetadataMethod.parameterTypes[0]
        val videoSurfaceMethod = step("video surface getter") {
            findSingleMethodInHierarchy(song, paneBaseClass) { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.parameterCount == 0 && m.returnType == TextureView::class.java
            }
        }
        val videoUpdateSizeMethod = step("video update size") {
            paneBaseClass.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
            }
        }
        val videoResizeMethod = step("video resize") {
            paneBaseClass.declaredMethods.single { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType, Size::class.java))
            }
        }
        val videoSizeAnimationField = step("video size animation field") {
            paneBaseClass.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && Animator::class.java.isAssignableFrom(f.type)
            }
        }
        val videoStaticBaselineField = step("video static baseline field") {
            song.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == Size::class.java
            }
        }
        val videoTargetSizeField = step("video target size field") {
            paneBaseClass.declaredFields.single { f ->
                !Modifier.isStatic(f.modifiers) && f.type == Size::class.java
            }
        }
        val videoModeField = step("video mode field") { findVideoModeField(loader, bridge, paneBaseClass, videoResizeMethod, videoUpdateSizeMethod) }
        val browserMethod = step("media browser getter") { findNamedMethodInHierarchyOrInterfaces(song, "getMediaBrowser") }
        val (videoSizeMethod, videoWidthField, videoHeightField) =
            step("media browser video size") { findMediaBrowserVideoSize(loader, bridge, browserMethod.returnType) }

        // --- 6. Optional Song Layout (1606-column) ---
        val songLayoutJson = runCatching {
            discoverSongLayoutJson(
                loader, bridge, constraintLayout, barrier, guideline,
                viewDataBinding, bindingRootField, lyricsBindingControlsField.type,
            )
        }.onFailure {
            ModernXposedRuntime.log("AM++ symbols: optional songLayout degraded to native: ${it.message}")
        }.getOrNull()

        // --- 7. Optional PlayerRecovery (LyricsBackgroundLayerView) ---
        val backgroundRecovery = runCatching {
            discoverBackgroundRecovery(loader, bridge)
        }.onFailure {
            ModernXposedRuntime.log("AM++ symbols: optional background recovery unavailable: ${it.message}")
        }.getOrNull()

        // --- 8. Optional Tablet Playback Modes (Shuffle/Repeat) ---
        val playbackModes = runCatching {
            discoverTabletPlaybackModes(loader, bridge, controller, browserMethod)
        }.onFailure {
            ModernXposedRuntime.log("AM++ symbols: optional playback modes unavailable: ${it.message}")
        }.getOrNull()

        // --- 9. Optional AlphaGradient edges ---
        val gradientEdges = runCatching {
            discoverAlphaGradientEdges(loader, bridge, alphaGradient)
        }.getOrNull()

        // --- Assemble unified AppleMusicHostProfile JSON ---
        val fragmentDualPaneJson = JSONObject().apply {
            put("resources", JSONObject().put("hostBottomDivider", "nav_bar_divider"))
            put("classes", JSONObject().apply {
                put("controller", controller.name)
                put("lyrics", lyrics.name)
                put("state", stateEnum.name)
                put("manager", managerClass.name)
                put("transaction", transactionClass.name)
            })
            put("methods", JSONObject().apply {
                put("initialize", methodJson(initMethod))
                put("createView", methodJson(createViewMethod))
                put("selectPane", methodJson(selectPaneMethod))
                put("resume", methodJson(resumeMethod))
                put("destroyView", methodJson(destroyViewMethod))
                put("paneViewCreated", methodJson(paneViewCreatedMethod))
                put("context", methodJson(getContextMethod))
                put("parent", methodJson(getParentMethod))
                put("fragmentId", methodJson(getIdMethod))
                put("childManager", methodJson(getChildManagerMethod))
                put("fragmentAccessor", methodJson(fragmentAccessor))
                put("tagAccessor", methodJson(tagAccessor))
                put("stateSaved", methodJson(stateSavedMethod))
                put("findFragment", methodJson(findFragmentMethod))
                put("replace", methodJson(replaceMethod))
                put("show", methodJson(showMethod))
                put("remove", methodJson(removeMethod))
                put("onCommit", methodJson(onCommitMethod))
                put("commit", methodJson(commitMethod))
                put("refresh", methodJson(refreshMethod))
                put("lyricsVisibility", methodJson(lyricsVisibilityMethod))
                put("setPane", methodJson(setPaneMethod))
                put("coverFrame", methodJson(coverFrameMethod))
                put("resetCover", methodJson(resetCoverMethod))
                put("nativeCover", methodJson(nativeCoverMethod))
                put("expandedSheetTop", methodJson(expandedSheetTopMethod))
                put("supportsLyrics", methodJson(supportsLyricsMethod))
                put("offlineLyrics", methodJson(offlineLyricsMethod, invocationOnly = true))
                put("executeBinding", methodJson(executeBindingMethod))
            })
            put("fields", JSONObject().apply {
                put("callbackOwner", fieldJson(callbackOwnerField))
                put("pane", fieldJson(paneField))
                put("entering", fieldJson(enteringField))
                put("transitioning", fieldJson(transitioningField))
                put("paneLiveData", fieldJson(paneLiveDataField))
                put("callback", fieldJson(callbackField))
                put("behavior", fieldJson(behaviorField))
                put("behaviorState", fieldJson(behaviorStateField))
                put("currentItem", fieldJson(currentItemField))
                put("bindingRoot", fieldJson(bindingRootField))
            })
            put("constructors", JSONObject().apply {
                put("transaction", constructorJson(transactionCtor))
            })
            if (songLayoutJson != null) {
                put("songLayoutPolicy", "1606-column")
                put("songLayout", songLayoutJson)
            } else {
                put("songLayoutPolicy", "native")
            }
        }

        val fragmentLyricsRuntimeJson = JSONObject().apply {
            put("bindingClass", lyricsBindingClass.name)
            put("auxiliaryFields", JSONArray(listOf("bindingContainer", "bindingControls")))
            put("listenerClass", rvListenerClass.name)
            put("attachMethod", rvAttachMethod.name)
            put("detachMethod", rvDetachMethod.name)
            put("methods", JSONObject().apply {
                put("registerListener", methodJson(rvRegisterListener))
                put("refresh", methodJson(rvRefreshMethod))
                put("metrics", methodJson(lyricsMetricsMethod))
                put("chrome", methodJson(lyricsChromeMethod))
                put("controls", methodJson(lyricsControlsMethod))
                put("createView", methodJson(lyricsCreateView))
                put("resume", methodJson(lyricsResume))
                put("destroyView", methodJson(lyricsDestroyView))
                put("getView", methodJson(getViewMethod))
                put("fragmentId", methodJson(getIdMethod))
                put("listenerAttach", methodJson(rvAttachMethod, invocationOnly = true))
                put("listenerDetach", methodJson(rvDetachMethod, invocationOnly = true))
            })
            put("fields", JSONObject().apply {
                put("bindingContainer", fieldJson(lyricsBindingContainerField))
                put("bindingControls", fieldJson(lyricsBindingControlsField))
                put("listenerList", fieldJson(rvListenerList))
                put("binding", fieldJson(lyricsBindingField))
                put("container", fieldJson(lyricsContainerField))
                put("recycler", fieldJson(lyricsRecyclerField))
                put("gradients", fieldJson(lyricsGradientsField))
                put("syncFirst", fieldJson(syncFirstField))
                put("syncSecond", fieldJson(syncSecondField))
                put("metricOffset", fieldJson(metricOffsetField))
                put("metricStart", fieldJson(metricStartField))
                put("metricEnd", fieldJson(metricEndField))
                if (installedPointerField != null) {
                    put("installedPointer", fieldJson(installedPointerField))
                }
            })
        }

        val fragmentKaraokeWidthJson = JSONObject().apply {
            put("adapterClass", karaokeAdapterClass.name)
            put("adapterField", karaokeAdapterField.name)
            put("widthField", karaokeWidthField.name)
            put("holderClass", rvHolderClass.name)
            put("bindMethod", karaokeBindMethod.name)
            put("holderBindingClass", karaokeHolderBindingClass.name)
            put("bindingField", karaokeBindingField.name)
            put("itemField", rvItemField.name)
            put("bindingClass", karaokeBindingClass.name)
            put("flexboxField", karaokeFlexboxField.name)
            put("flexboxClass", flexboxClass.name)
            put("methods", JSONObject().apply {
                put("bind", methodJson(karaokeBindMethod))
            })
            put("fields", JSONObject().apply {
                put("adapter", fieldJson(karaokeAdapterField))
                put("width", fieldJson(karaokeWidthField))
                put("binding", fieldJson(karaokeBindingField))
                put("item", fieldJson(rvItemField))
                put("flexbox", fieldJson(karaokeFlexboxField))
            })
        }

        val fragmentTabletVideoHandoffJson = JSONObject().apply {
            put("metadataClass", videoMetadataClass.name)
            put("songClass", song.name)
            put("baseClass", paneBaseClass.name)
            put("listenerClass", songListener.name)
            put("listenerOwner", videoListenerOwner.name)
            put("surfaceGetter", videoSurfaceMethod.name)
            put("videoSizeMethod", videoUpdateSizeMethod.name)
            put("videoModeField", videoModeField.name)
            put("surfaceResource", "video_surface")
            put("imageResource", "artwork_image")
            put("methods", JSONObject().apply {
                put("metadata", methodJson(videoMetadataMethod))
                put("updateSize", methodJson(videoUpdateSizeMethod))
                put("surface", methodJson(videoSurfaceMethod))
                put("getView", methodJson(getViewMethod))
                put("parent", methodJson(getParentMethod))
                put("browser", methodJson(browserMethod, invocationOnly = true))
                put("videoSize", methodJson(videoSizeMethod, invocationOnly = true))
                put("resize", methodJson(videoResizeMethod))
            })
            put("fields", JSONObject().apply {
                put("owner", fieldJson(videoListenerOwner))
                put("videoMode", fieldJson(videoModeField))
                put("sizeAnimation", fieldJson(videoSizeAnimationField))
                put("videoWidth", fieldJson(videoWidthField))
                put("videoHeight", fieldJson(videoHeightField))
                put("staticBaseline", fieldJson(videoStaticBaselineField))
                put("targetSize", fieldJson(videoTargetSizeField))
            })
        }

        val indexedClasses = JSONObject()
        installedPointerField?.let { indexedClasses.put("SONG_INFO_PTR", it.type.name) }

        val indexedMethods = JSONObject().apply {
            put("player-controller-create-view", methodJson(createViewMethod))
            put("player-fragment-view", methodJson(getViewMethod))
            put("player-controller-resume", methodJson(resumeMethod))
            put("player-controller-destroy-view", methodJson(destroyViewMethod))
            put("player-fragment-destroy-view", methodJson(fragmentDestroyViewMethod))
            put("player-pane-view-created", methodJson(paneViewCreatedMethod))
            put("player-artwork-resize", methodJson(videoResizeMethod))
            put("player-fragment-parent", methodJson(getParentMethod))
            backgroundRecovery?.let { bg ->
                put("player-background-detach", methodJson(bg.detach))
                put("player-background-artwork", methodJson(bg.setArtwork))
            }
            playbackModes?.methods?.forEach { (k, m) -> put(k, methodJson(m, invocationOnly = true)) }
        }
        val indexedFields = JSONObject().apply {
            put("player-artwork-video-mode", fieldJson(videoModeField))
            put("player-artwork-size-animation", fieldJson(videoSizeAnimationField))
            put("player-artwork-static-baseline", fieldJson(videoStaticBaselineField))
            put("player-artwork-target-size", fieldJson(videoTargetSizeField))
            put("player-pane-enter-running", fieldJson(enteringField))
            put("player-pane-shared-running", fieldJson(transitioningField))
            put("player-page-behavior", fieldJson(behaviorField))
            put("player-page-behavior-state", fieldJson(behaviorStateField))
            backgroundRecovery?.let { bg ->
                put("player-background-source", fieldJson(bg.source))
                put("player-background-queued", fieldJson(bg.queued))
                put("player-background-derived", fieldJson(bg.derived))
                put("player-background-shader", fieldJson(bg.shader))
                put("player-background-previous-shader", fieldJson(bg.previousShader))
                put("player-background-paint", fieldJson(bg.paint))
                put("player-background-previous-paint", fieldJson(bg.previousPaint))
                put("player-background-fade", fieldJson(bg.fade))
            }
            playbackModes?.fields?.forEach { (k, f) -> put(k, fieldJson(f)) }
        }

        val doc = JSONObject().apply {
            put("schemaVersion", 1)
            put("id", "dynamic-${build.versionName}-${build.versionCode}")
            put("packageName", "com.apple.android.music")
            put("versionName", build.versionName)
            put("versionCode", build.versionCode)
            put("family", "fragment-content")
            put("productionEnabled", true)
            put("fragmentDualPane", fragmentDualPaneJson)
            put("fragmentLyricsRuntime", fragmentLyricsRuntimeJson)
            put("fragmentKaraokeWidth", fragmentKaraokeWidthJson)
            put("fragmentTabletVideoHandoff", fragmentTabletVideoHandoffJson)
            if (backgroundRecovery != null) {
                put("playerRecovery", JSONObject().apply {
                    put("containerId", "artwork_container")
                    put("cardId", "fullplayerSongImage")
                    put("imageId", "artwork_image")
                    put("backgroundId", "background_layers")
                })
            }
            if (gradientEdges != null) {
                put("layoutVariants", JSONObject().put("gradientEdges", JSONArray().put(gradientEdges)))
            }
            put("indexed", JSONObject().apply {
                put("classes", indexedClasses)
                put("methodContracts", indexedMethods)
                put("fieldContracts", indexedFields)
            })
        }
        return AppleMusicHostProfile(doc)
    }

    // =========================================================================
    // Semantic Discovery Helpers (Reflection + DexKit)
    // =========================================================================

    private fun findBackStackRecordClass(loader: ClassLoader, bridge: DexKitBridge, managerClass: Class<*>): Class<*> {
        val candidates = bridge.findClass {
            searchPackages("androidx.fragment.app")
            matcher {
                addMethod {
                    name = "<init>"
                    paramTypes(managerClass.name)
                }
            }
        }
        val match = candidates.singleOrNull()
            ?: candidates.firstOrNull { it.superClass?.name?.startsWith("androidx.fragment.app.") == true }
            ?: error("BackStackRecord class with <init>(${managerClass.name}) not found")
        return match.getInstance(loader)
    }

    private fun findFragmentManagerStateSaved(loader: ClassLoader, bridge: DexKitBridge, managerClass: Class<*>): Method {
        val managerData = bridge.getClassData(managerClass)
        if (managerData != null) {
            val checkStateLoss = managerData.methods.firstOrNull { m ->
                m.usingStrings.any { it.contains("onSaveInstanceState") }
            }
            val invoked = checkStateLoss?.invokes?.firstOrNull { inv ->
                inv.declaredClassName == managerClass.name &&
                    inv.paramCount == 0 && inv.returnTypeName == "boolean"
            }
            if (invoked != null) return invoked.getMethodInstance(loader)
        }
        // Fallback: method on manager returning boolean that reads >= 2 boolean fields and invokes nothing
        val fallback = managerData?.methods?.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) && m.paramCount == 0 && m.returnTypeName == "boolean" &&
                m.invokes.isEmpty() &&
                m.usingFields.count { it.usingType.isRead() && it.field.typeName == "boolean" } >= 2
        }
        return fallback?.getMethodInstance(loader)
            ?: error("FragmentManager.isStateSaved() not found on ${managerClass.name}")
    }

    private fun findFragmentManagerFindByTag(
        loader: ClassLoader,
        bridge: DexKitBridge,
        managerClass: Class<*>,
        fragmentBase: Class<*>,
        controller: Class<*>,
    ): Method {
        val candidates = managerClass.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == fragmentBase && m.parameterTypes.contentEquals(arrayOf(String::class.java))
        }
        if (candidates.size == 1) return candidates.single()
        val controllerData = bridge.getClassData(controller)
        val invokedNames = controllerData?.methods?.flatMap { it.invokes }
            ?.filter { it.declaredClassName == managerClass.name }
            ?.map { it.methodName }
            ?.toSet().orEmpty()
        return candidates.firstOrNull { it.name in invokedNames }
            ?: candidates.firstOrNull()
            ?: error("FragmentManager.findFragmentByTag(String) not found")
    }

    private fun findTransactionReplace(
        loader: ClassLoader,
        bridge: DexKitBridge,
        transactionBase: Class<*>,
        fragmentBase: Class<*>,
        controller: Class<*>,
    ): Method {
        val candidates = transactionBase.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, fragmentBase, String::class.java))
        }
        if (candidates.size == 1) return candidates.single()
        val baseData = bridge.getClassData(transactionBase)
        baseData?.methods?.firstOrNull { m ->
            m.paramCount == 3 && m.usingStrings.any { it.contains("Must use non-zero containerViewId") }
        }?.let { return it.getMethodInstance(loader) }
        val controllerInvokes = bridge.getClassData(controller)?.methods?.flatMap { it.invokes }
            ?.filter { it.declaredClassName == transactionBase.name }
            ?.map { it.methodName }?.toSet().orEmpty()
        return candidates.firstOrNull { it.name in controllerInvokes }
            ?: candidates.firstOrNull { it.returnType == Void.TYPE }
            ?: candidates.firstOrNull()
            ?: error("FragmentTransaction.replace(int, Fragment, String) not found")
    }

    private fun findTransactionOnCommit(loader: ClassLoader, bridge: DexKitBridge, transactionBase: Class<*>): Method {
        val candidates = transactionBase.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.parameterTypes.contentEquals(arrayOf(Runnable::class.java))
        }
        if (candidates.size == 1) return candidates.single()
        return candidates.firstOrNull { m ->
            bridge.getMethodData(m)?.invokes?.any { inv ->
                inv.usingStrings.any { it.contains("back stack") }
            } == true
        } ?: candidates.firstOrNull()
            ?: error("FragmentTransaction.runOnCommit(Runnable) not found")
    }

    private fun findTransactionOp(
        loader: ClassLoader,
        bridge: DexKitBridge,
        transactionClass: Class<*>,
        fragmentBase: Class<*>,
        expectedString: String,
        controller: Class<*>,
    ): Method {
        val txData = bridge.getClassData(transactionClass)
        val byString = txData?.methods?.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.paramTypeNames == listOf(fragmentBase.name) &&
                m.usingStrings.any { it.contains(expectedString) }
        }
        if (byString != null) return byString.getMethodInstance(loader)
        error("FragmentTransaction op matching '$expectedString' not found on ${transactionClass.name}")
    }

    private fun findTransactionCommit(loader: ClassLoader, bridge: DexKitBridge, transactionClass: Class<*>): Method {
        val candidates = transactionClass.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Int::class.javaPrimitiveType &&
                m.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
        }
        if (candidates.size == 1) return candidates.single()
        return candidates.firstOrNull { m ->
            bridge.getMethodData(m)?.usingStrings?.any { it.contains("commit already called") } == true
        } ?: candidates.firstOrNull()
            ?: error("BackStackRecord.commitInternal(boolean) not found")
    }

    private data class CoverCallbackInfo(
        val callbackField: Field,
        val callbackOwnerField: Field,
        val coverFrame: Method,
        val resetCover: Method,
    )

    private fun findCoverCallback(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        nativeCoverMethod: Method,
    ): CoverCallbackInfo {
        val candidates = controller.declaredFields.mapNotNull { field ->
            if (Modifier.isStatic(field.modifiers)) return@mapNotNull null
            val type = field.type
            if (type.isPrimitive || !type.name.startsWith(controller.name + "\$")) return@mapNotNull null
            val ownerField = type.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.type == controller
            } ?: return@mapNotNull null
            val floatMethods = type.declaredMethods.filter { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))
            }
            val voidMethods = type.declaredMethods.filter { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE && m.parameterCount == 0
            }
            if (floatMethods.isEmpty() || voidMethods.isEmpty()) return@mapNotNull null
            val coverFrame = floatMethods.firstOrNull { m ->
                bridge.getMethodData(m)?.invokes?.any { it.methodName == nativeCoverMethod.name && it.declaredClassName == controller.name } == true
            } ?: floatMethods.singleOrNull() ?: return@mapNotNull null
            val resetCover = voidMethods.firstOrNull { m ->
                bridge.getMethodData(m)?.invokes?.any { it.methodName == nativeCoverMethod.name && it.declaredClassName == controller.name } == true
            } ?: voidMethods.firstOrNull { m ->
                bridge.getMethodData(m)?.invokes?.any { it.methodName == "setTranslationX" || it.methodName == "setTranslationY" || it.methodName == "setScaleX" } == true
            } ?: voidMethods.singleOrNull() ?: return@mapNotNull null
            CoverCallbackInfo(field, ownerField, coverFrame, resetCover)
        }
        return candidates.singleOrNull() ?: candidates.firstOrNull()
            ?: error("PlayerMainFragment cover callback inner class not found")
    }

    private fun findPaneLiveDataField(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        mutableLiveData: Class<*>,
        selectPaneMethod: Method,
    ): Field {
        val candidates = controller.declaredFields.filter { f ->
            !Modifier.isStatic(f.modifiers) && mutableLiveData.isAssignableFrom(f.type)
        }
        if (candidates.size == 1) return candidates.single()
        val selectData = bridge.getMethodData(selectPaneMethod)
        val usedInSelect = selectData?.usingFields
            ?.filter { it.field.declaredClassName == controller.name && it.field.typeName == mutableLiveData.name }
            ?.map { it.field.fieldName }?.toSet().orEmpty()
        return candidates.firstOrNull { it.name in usedInSelect }
            ?: candidates.firstOrNull()
            ?: error("PlayerMainFragment pane MutableLiveData field not found")
    }

    private fun findTransitionBooleans(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        selectPaneMethod: Method,
    ): Pair<Field, Field> {
        val boolFields = controller.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType }
            .associateBy { it.name }
        val writtenInSelect = bridge.getMethodData(selectPaneMethod)?.usingFields.orEmpty()
            .filter { it.usingType.isWrite() && it.field.declaredClassName == controller.name && it.field.typeName == "boolean" }
            .mapNotNull { boolFields[it.field.fieldName] }
            .distinct()
        if (writtenInSelect.size >= 2) return writtenInSelect[0] to writtenInSelect[1]
        // Also check inner classes of controller writing controller boolean fields during transitions
        val innerWrites = bridge.findClass {
            searchPackages(controller.`package`?.name ?: "com.apple.android.music.player.fragment")
            matcher { className(controller.name + "\$") }
        }.flatMap { it.methods }
            .flatMap { it.usingFields }
            .filter { it.usingType.isWrite() && it.field.declaredClassName == controller.name && it.field.typeName == "boolean" }
            .mapNotNull { boolFields[it.field.fieldName] }
            .distinct()
        val combined = (writtenInSelect + innerWrites).distinct()
        val j = boolFields["j"]
        val k = boolFields["k"]
        if (j != null && k != null && j in combined && k in combined) return j to k
        if (combined.size >= 2) return combined[0] to combined[1]
        if (j != null && k != null) return j to k
        val all = boolFields.values.toList()
        check(all.size >= 2) { "PlayerMainFragment transition boolean fields missing" }
        return all[0] to all[1]
    }

    private fun findLyricsVisibilityMethod(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        selectPaneMethod: Method,
        currentItemField: Field,
    ): Method {
        val candidates = controller.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
        }
        if (candidates.size == 1) return candidates.single()
        val selectInvokes = bridge.getMethodData(selectPaneMethod)?.invokes
            ?.filter { it.declaredClassName == controller.name }
            ?.map { it.methodName }?.toSet().orEmpty()
        candidates.firstOrNull { it.name in selectInvokes }?.let { return it }
        return candidates.firstOrNull { m ->
            bridge.getMethodData(m)?.usingFields?.any { it.field.fieldName == currentItemField.name } == true
        } ?: candidates.firstOrNull { it.name == "p1" }
            ?: candidates.firstOrNull()
            ?: error("PlayerMainFragment lyricsVisibility(boolean) method not found")
    }

    private fun findRefreshMethod(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        paneField: Field,
        behaviorField: Field,
        selectPaneMethod: Method,
        lyricsVisibilityMethod: Method,
    ): Method {
        val candidates = controller.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Void.TYPE && m.parameterCount == 0 &&
                !m.name.startsWith("on")
        }
        // Refresh reads paneField and typically calls lyricsVisibility or reads behaviorField
        val scored = candidates.mapNotNull { m ->
            val data = bridge.getMethodData(m) ?: return@mapNotNull null
            val readsPane = data.usingFields.any { it.field.declaredClassName == controller.name && it.field.fieldName == paneField.name }
            if (!readsPane) return@mapNotNull null
            var score = 1
            if (data.usingFields.any { it.field.declaredClassName == controller.name && it.field.fieldName == behaviorField.name }) score += 2
            if (data.invokes.any { it.declaredClassName == controller.name && it.methodName == lyricsVisibilityMethod.name }) score += 3
            if (data.callers.any { it.declaredClassName == controller.name && (it.methodName == "onResume" || it.methodName == selectPaneMethod.name) }) score += 2
            m to score
        }.sortedByDescending { it.second }
        scored.firstOrNull()?.let { return it.first }
        return candidates.firstOrNull { it.name == "r1" || it.name == "s1" }
            ?: candidates.firstOrNull()
            ?: error("PlayerMainFragment refresh() method not found")
    }

    private fun findBottomSheetStateField(loader: ClassLoader, bridge: DexKitBridge, behaviorClass: Class<*>): Field {
        // Check unobfuscated getState() first
        runCatching { behaviorClass.getDeclaredMethod("getState") }.getOrNull()?.let { getter ->
            val readField = bridge.getMethodData(getter)?.usingFields
                ?.firstOrNull { it.usingType.isRead() && it.field.declaredClassName == behaviorClass.name && it.field.typeName == "int" }
            if (readField != null) return readField.field.getFieldInstance(loader)
        }
        val behaviorData = bridge.getClassData(behaviorClass)
        // setStateInternal(int): the void(int) method that writes the behavior's state int field.
        val stateWriter = behaviorData?.methods?.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) && m.paramCount == 1 && m.returnTypeName == "void" &&
                m.usingFields.any {
                    it.usingType.isWrite() && it.field.declaredClassName == behaviorClass.name && it.field.typeName == "int"
                }
        }
        val writtenBySetter = stateWriter?.usingFields
            ?.firstOrNull {
                it.usingType.isWrite() && it.field.declaredClassName == behaviorClass.name && it.field.typeName == "int"
            }
            ?.field?.getFieldInstance(loader)
        if (writtenBySetter != null) return writtenBySetter
        // Check setStateInternal / setState using standard Material BottomSheetBehavior exception strings
        val stateSetter = behaviorData?.methods?.firstOrNull { m ->
            m.usingStrings.any { s ->
                s.contains("STATE_HALF_EXPANDED") || s.contains("Illegal state argument") || s.contains("Cannot set state")
            }
        }
        val written = stateSetter?.usingFields
            ?.firstOrNull { it.usingType.isWrite() && it.field.declaredClassName == behaviorClass.name && it.field.typeName == "int" }
            ?: stateSetter?.usingFields
                ?.firstOrNull { it.field.declaredClassName == behaviorClass.name && it.field.typeName == "int" }
        if (written != null) return written.field.getFieldInstance(loader)
        // Fallback: check known field name if int
        for (known in listOf("n0", "h0", "o0", "m0", "L", "state")) {
            runCatching { behaviorClass.getDeclaredField(known) }.getOrNull()
                ?.takeIf { it.type == Int::class.javaPrimitiveType }
                ?.let { return it }
        }
        error("BottomSheetBehavior state int field not found")
    }

    private fun findBottomSheetExpandedOffset(
        loader: ClassLoader,
        bridge: DexKitBridge,
        behaviorClass: Class<*>,
        coverFrameMethod: Method,
    ): Method {
        runCatching { behaviorClass.getDeclaredMethod("getExpandedOffset") }.getOrNull()?.let { return it }
        // Check which () -> int method on BottomSheetBehavior is invoked by coverFrameMethod or its owner class
        val coverInvokes = bridge.getMethodData(coverFrameMethod)?.invokes
            ?.filter { it.declaredClassName == behaviorClass.name && it.paramCount == 0 && it.returnTypeName == "int" }
        coverInvokes?.firstOrNull()?.let { return it.getMethodInstance(loader) }
        val callbackClassInvokes = bridge.getClassData(coverFrameMethod.declaringClass)?.methods
            ?.flatMap { it.invokes }
            ?.filter { it.declaredClassName == behaviorClass.name && it.paramCount == 0 && it.returnTypeName == "int" }
        callbackClassInvokes?.firstOrNull()?.let { return it.getMethodInstance(loader) }
        // Fallback: BottomSheetBehavior.getExpandedOffset() calls Math.max(int, int).
        // Prefer the simple max-only accessor over clamped variants that also call Math.min.
        val intGetters = bridge.getClassData(behaviorClass)?.methods?.filter { m ->
            !Modifier.isStatic(m.modifiers) && m.paramCount == 0 && m.returnTypeName == "int" &&
                m.invokes.any { it.declaredClassName == "java.lang.Math" && it.methodName == "max" }
        }.orEmpty()
        val byMathMax = intGetters.firstOrNull { m ->
            m.invokes.none { it.declaredClassName == "java.lang.Math" && it.methodName == "min" }
        } ?: intGetters.firstOrNull()
        if (byMathMax != null) return byMathMax.getMethodInstance(loader)
        return runCatching { behaviorClass.getDeclaredMethod("F") }.getOrNull()
            ?: error("BottomSheetBehavior expanded offset getter not found")
    }

    private fun findExecuteBindingMethod(loader: ClassLoader, bridge: DexKitBridge, viewDataBinding: Class<*>): Method {
        runCatching { viewDataBinding.getDeclaredMethod("executePendingBindings") }.getOrNull()?.let { return it }
        val abstractExecute = viewDataBinding.declaredMethods.filter { m ->
            Modifier.isAbstract(m.modifiers) && m.parameterCount == 0 && m.returnType == Void.TYPE
        }.map { it.name }.toSet()
        val data = bridge.getClassData(viewDataBinding)
        val match = data?.methods?.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) && !Modifier.isAbstract(m.modifiers) &&
                m.paramCount == 0 && m.returnTypeName == "void" &&
                m.invokes.any { it.declaredClassName == viewDataBinding.name && it.methodName in abstractExecute }
        }
        if (match != null) return match.getMethodInstance(loader)
        return viewDataBinding.getDeclaredMethod("m")
    }

    private fun findSupportsLyricsMethod(
        loader: ClassLoader,
        bridge: DexKitBridge,
        playbackItem: Class<*>,
        controller: Class<*>,
        lyrics: Class<*>,
    ): Method {
        val candidates = bridge.findMethod {
            matcher {
                modifiers(Modifier.STATIC)
                returnType("boolean")
                paramTypes(playbackItem.name)
            }
        }
        val calledByPlayer = candidates.firstOrNull { m ->
            m.callers.any { it.declaredClassName == controller.name || it.declaredClassName == lyrics.name }
        }
        return (calledByPlayer ?: candidates.firstOrNull())?.getMethodInstance(loader)
            ?: error("supportsLyrics(PlaybackItem) static method not found")
    }

    private data class SyncMetricsInfo(
        val syncFirst: Field,
        val syncSecond: Field,
        val metricOffset: Field,
        val metricStart: Field,
        val metricEnd: Field,
    )

    private fun findLyricsSyncMetrics(lyrics: Class<*>): SyncMetricsInfo {
        val byType = lyrics.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive && it.type.name.startsWith(lyrics.name + "\$") }
            .groupBy { it.type }
        for ((type, fields) in byType) {
            if (fields.size != 2) continue
            val instanceFields = type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            if (instanceFields.size == 3 && instanceFields.all { it.type == Int::class.javaPrimitiveType }) {
                val sorted = instanceFields.sortedBy { it.name }
                val fOffset = instanceFields.firstOrNull { it.name == "a" } ?: sorted[0]
                val fStart = instanceFields.firstOrNull { it.name == "b" } ?: sorted[1]
                val fEnd = instanceFields.firstOrNull { it.name == "c" } ?: sorted[2]
                val sortedHolders = fields.sortedBy { it.name }
                return SyncMetricsInfo(sortedHolders[0], sortedHolders[1], fOffset, fStart, fEnd)
            }
        }
        error("PlayerLyricsViewFragment synchronized metrics fields not found")
    }

    private fun findLyricsMetricsMethod(
        loader: ClassLoader,
        bridge: DexKitBridge,
        lyrics: Class<*>,
        syncFirst: Field,
        syncSecond: Field,
    ): Method {
        val candidates = lyrics.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.parameterCount == 0 && m.returnType == Boolean::class.javaPrimitiveType
        }
        return candidates.firstOrNull { m ->
            val fields = bridge.getMethodData(m)?.usingFields.orEmpty()
                .filter { it.field.declaredClassName == lyrics.name }
                .map { it.field.fieldName }.toSet()
            syncFirst.name in fields || syncSecond.name in fields
        } ?: candidates.firstOrNull { it.name == "X1" || it.name == "W1" }
            ?: error("PlayerLyricsViewFragment metrics() method not found")
    }

    private fun findLyricsControlsMethod(
        loader: ClassLoader,
        bridge: DexKitBridge,
        lyrics: Class<*>,
        bindingControlsField: Field,
    ): Method {
        val candidates = lyrics.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.parameterCount == 0 && m.returnType == View::class.java && m.name != "getView"
        }
        val usingControls = candidates.filter { m ->
            bridge.getMethodData(m)?.usingFields?.any {
                it.field.declaredClassName == bindingControlsField.declaringClass.name &&
                    it.field.fieldName == bindingControlsField.name
            } == true
        }
        return usingControls.firstOrNull { it.name == "S1" }
            ?: usingControls.firstOrNull()
            ?: candidates.firstOrNull { it.name == "S1" }
            ?: candidates.firstOrNull()
            ?: error("PlayerLyricsViewFragment controls() method not found")
    }

    private data class RecyclerViewMembers(
        val listenerClass: Class<*>,
        val registerListener: Method,
        val listenerList: Field,
        val attachMethod: Method,
        val detachMethod: Method,
        val refreshMethod: Method,
    )

    private fun findRecyclerViewMembers(
        loader: ClassLoader,
        bridge: DexKitBridge,
        recyclerView: Class<*>,
    ): RecyclerViewMembers {
        val rvData = bridge.getClassData(recyclerView)
        // OnChildAttachStateChangeListener: inner interface with 2 methods taking (View) -> void
        val listenerClass = recyclerView.declaredClasses.single { cls ->
            cls.isInterface && cls.declaredMethods.size == 2 &&
                cls.declaredMethods.all { m ->
                    m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(View::class.java))
                }
        }
        val listenerMethods = recyclerView.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(listenerClass))
        }
        val registerListener = listenerMethods.firstOrNull { m ->
            bridge.getMethodData(m)?.invokes?.any { it.methodName == "add" } == true
        } ?: listenerMethods.first()
        val listenerList = bridge.getMethodData(registerListener)?.usingFields
            ?.firstOrNull { it.field.declaredClassName == recyclerView.name && it.field.typeName == ArrayList::class.java.name }
            ?.field?.getFieldInstance(loader)
            ?: error("RecyclerView listener ArrayList field not found")

        val m0 = listenerClass.declaredMethods[0]
        val m1 = listenerClass.declaredMethods[1]
        // dispatchChildAttached is invoked from onChildAttachedToWindow / ChildHelper.addView;
        // dispatchChildDetached is invoked from removeView / onChildDetachedFromWindow
        val attachMethod = listOf(m0, m1).firstOrNull { candidate ->
            val callers = rvData?.methods?.filter { m ->
                m.invokes.any { it.declaredClassName == listenerClass.name && it.methodName == candidate.name }
            }.orEmpty()
            callers.any { c ->
                c.invokes.any { it.methodName == "onChildAttachedToWindow" } ||
                    c.callers.any { it.methodName.contains("Attach", ignoreCase = true) || it.methodName.contains("addView") }
            }
        } ?: listOf(m0, m1).firstOrNull { it.name == "d" } ?: m0
        val detachMethod = if (attachMethod == m0) m1 else m0

        // invalidateItemDecorations(): () -> void that invokes requestLayout() and reads an ArrayList (mItemDecorations)
        val refreshMethod = rvData?.methods?.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) && m.paramCount == 0 && m.returnTypeName == "void" &&
                m.invokes.any { it.methodName == "requestLayout" } &&
                m.usingFields.any { it.field.declaredClassName == recyclerView.name && it.field.typeName == ArrayList::class.java.name } &&
                m.invokes.size in 2..6
        }?.getMethodInstance(loader)
            ?: runCatching { recyclerView.getDeclaredMethod("invalidateItemDecorations") }.getOrNull()
            ?: runCatching { recyclerView.getDeclaredMethod("S") }.getOrNull()
            ?: error("RecyclerView invalidateItemDecorations() method not found")

        return RecyclerViewMembers(listenerClass, registerListener, listenerList, attachMethod, detachMethod, refreshMethod)
    }

    private data class KaraokeWidthMembers(
        val adapterField: Field,
        val adapterClass: Class<*>,
        val holderClass: Class<*>,
        val itemField: Field,
        val bindMethod: Method,
        val widthField: Field,
        val holderBindingClass: Class<*>,
        val bindingField: Field,
        val bindingClass: Class<*>,
        val flexboxField: Field,
    )

    private data class AdapterCandidate(
        val field: Field,
        val adapterClass: Class<*>,
        val bindMethod: Method,
        val score: Int,
    )

    private fun findKaraokeWidthMembers(
        loader: ClassLoader,
        bridge: DexKitBridge,
        lyrics: Class<*>,
        recyclerView: Class<*>,
        viewDataBinding: Class<*>,
        flexboxClass: Class<*>,
    ): KaraokeWidthMembers {
        // RecyclerView.ViewHolder: inner class with a public final View field (itemView)
        val holderClass = recyclerView.declaredClasses.singleOrNull { cls ->
            !cls.isInterface && !View::class.java.isAssignableFrom(cls) &&
                cls.declaredFields.any { f ->
                    Modifier.isPublic(f.modifiers) && Modifier.isFinal(f.modifiers) && f.type == View::class.java
                }
        } ?: error("RecyclerView ViewHolder class not found")
        val itemField = holderClass.declaredFields.first { f ->
            Modifier.isPublic(f.modifiers) && Modifier.isFinal(f.modifiers) && f.type == View::class.java
        }
        // RecyclerView.Adapter: abstract inner class with abstract (ViewHolder, int) -> void
        val adapterBase = recyclerView.declaredClasses.singleOrNull { cls ->
            !cls.isInterface && Modifier.isAbstract(cls.modifiers) &&
                cls.declaredMethods.any { m ->
                    Modifier.isAbstract(m.modifiers) && m.returnType == Void.TYPE &&
                        m.parameterTypes.contentEquals(arrayOf(holderClass, Int::class.javaPrimitiveType))
                }
        } ?: error("RecyclerView Adapter base class not found")

        // ViewBinding classes carrying FullWidthAlphaGradientFlexboxLayout (line + word adapters may both have one).
        val bindingClasses = bridge.findClass {
            matcher {
                superClass(viewDataBinding.name)
                addField { type(flexboxClass.name) }
            }
        }
        check(bindingClasses.isNotEmpty()) { "Karaoke ViewDataBinding containing FullWidthAlphaGradientFlexboxLayout not found" }
        val bindingNames = bindingClasses.map { it.name }.toSet()

        // The lyrics fragment owns several adapters (lines/translations/words). The karaoke one is the
        // adapter whose methods bind a flexbox-containing ViewDataBinding.
        val adapterFields = lyrics.declaredFields.filter { f ->
            !Modifier.isStatic(f.modifiers) && adapterBase.isAssignableFrom(f.type) &&
                !Modifier.isAbstract(f.type.modifiers)
        }.ifEmpty {
            lyrics.declaredFields.filter { f -> !Modifier.isStatic(f.modifiers) && adapterBase.isAssignableFrom(f.type) }
        }
        val adapterCandidates = adapterFields.mapNotNull { field ->
            val cls = field.type
            val bind = cls.declaredMethods.singleOrNull { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(holderClass, Int::class.javaPrimitiveType))
            } ?: return@mapNotNull null
            val data = bridge.getClassData(cls)
            val score = data?.methods.orEmpty().sumOf { m ->
                m.usingFields.count { u ->
                    u.field.declaredClassName in bindingNames || u.field.typeName == flexboxClass.name
                } + m.invokes.count { it.declaredClassName in bindingNames }
            }
            AdapterCandidate(field, cls, bind, score)
        }
        check(adapterCandidates.isNotEmpty()) { "Karaoke adapter with (ViewHolder,int) bind method not found" }
        val chosenAdapter = adapterCandidates.maxByOrNull { it.score }?.takeIf { it.score > 0 }
            ?: adapterCandidates.singleOrNull()
            ?: error("Karaoke adapter cannot be identified among ${adapterObjects(lyrics, adapterBase)}")
        val adapterField = chosenAdapter.field
        val adapterClass = chosenAdapter.adapterClass
        val bindMethod = chosenAdapter.bindMethod
        val adapterData = bridge.getClassData(adapterClass)

        // Pick the binding class actually consumed by the chosen adapter (the other flexbox binding may be mini-player).
        val scoredBindings = bindingClasses.map { data ->
            val refs = adapterData?.methods.orEmpty().sumOf { m ->
                m.usingFields.count { it.field.declaredClassName == data.name } +
                    m.invokes.count { it.declaredClassName == data.name }
            }
            data to refs
        }
        val bindingClassData = scoredBindings.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            ?: bindingClasses.singleOrNull()
            ?: error("Karaoke binding class cannot be identified among ${bindingClasses.map { it.name }}")
        val bindingClass = bindingClassData.getInstance(loader)
        val flexboxFields = bindingClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == flexboxClass }
            .associateBy { it.name }
        check(flexboxFields.isNotEmpty()) { "Karaoke binding ${bindingClass.name} has no flexbox field" }

        // Holder binding subclass: extends ViewHolder and declares the ViewDataBinding field read by bind().
        val bindData = bridge.getMethodData(bindMethod)
        val holderBindingFromBind = bindData?.usingFields.orEmpty().firstNotNullOfOrNull { usage ->
            val ref = usage.field
            if (ref.typeName != viewDataBinding.name || ref.declaredClassName == lyrics.name) return@firstNotNullOfOrNull null
            val owner = runCatching { loader.loadClass(ref.declaredClassName) }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (!holderClass.isAssignableFrom(owner)) return@firstNotNullOfOrNull null
            val field = runCatching { owner.getDeclaredField(ref.fieldName) }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (field.type != viewDataBinding) return@firstNotNullOfOrNull null
            owner to field
        }
        val holderBindingFallback = if (holderBindingFromBind == null) {
            val candidates = bridge.findClass {
                matcher {
                    superClass(holderClass.name)
                    addField { type(viewDataBinding.name) }
                }
            }
            val holderNamesFromAdapter = adapterData?.methods.orEmpty()
                .flatMap { it.usingFields }
                .filter { it.field.typeName == viewDataBinding.name }
                .map { it.field.declaredClassName }
                .toSet()
            val data = candidates.firstOrNull { it.name in holderNamesFromAdapter }
                ?: candidates.singleOrNull()
                ?: error("Karaoke ViewHolder binding class not found")
            val owner = data.getInstance(loader)
            val field = owner.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == viewDataBinding }
            owner to field
        } else {
            holderBindingFromBind
        }
        val holderBindingClass = holderBindingFallback.first
        val bindingField = holderBindingFallback.second

        val intFields = adapterClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .associateBy { it.name }
        val adapterMethods = adapterData?.methods.orEmpty()
        // Native adapter measure method walks from the flexbox row up to itemView and writes the
        // effective line width int. This distinguishes the karaoke width field from cached widths.
        val widthInitMethod = adapterMethods.firstOrNull { m ->
            val fields = m.usingFields
            fields.any { it.field.declaredClassName == adapterClass.name && it.field.typeName == "int" } &&
                fields.any { it.field.declaredClassName == bindingClass.name && it.field.typeName == flexboxClass.name } &&
                m.invokes.any { it.methodName == "getParent" }
        } ?: adapterMethods.firstOrNull { m ->
            val fields = m.usingFields
            fields.any { it.field.declaredClassName == adapterClass.name && it.field.typeName == "int" } &&
                fields.any { it.field.declaredClassName == bindingClass.name && it.field.typeName == flexboxClass.name } &&
                m.invokes.any { it.methodName == "getPaddingStart" } &&
                m.invokes.any { it.methodName == "getMarginStart" }
        } ?: adapterMethods.firstOrNull { m ->
            val fields = m.usingFields
            fields.any {
                it.field.declaredClassName == adapterClass.name && it.field.typeName == "int" && it.usingType.isWrite()
            } &&
                fields.any { it.field.declaredClassName == bindingClass.name && it.field.typeName == flexboxClass.name }
        }
        val initFields = widthInitMethod?.usingFields.orEmpty()
        val widthField = initFields
            .filter { it.field.declaredClassName == adapterClass.name && it.field.typeName == "int" && it.field.fieldName in intFields }
            .let { usages -> usages.firstOrNull { it.usingType.isWrite() } ?: usages.firstOrNull() }
            ?.let { intFields[it.field.fieldName] }
            ?: bindData?.usingFields.orEmpty()
                .firstOrNull { it.field.declaredClassName == adapterClass.name && it.field.typeName == "int" && it.field.fieldName in intFields }
                ?.let { intFields[it.field.fieldName] }
            ?: intFields["S"]
            ?: intFields.values.firstOrNull()
            ?: error("Karaoke adapter width int field not found")
        val flexboxField = initFields
            .firstOrNull { it.field.declaredClassName == bindingClass.name && it.field.typeName == flexboxClass.name && it.field.fieldName in flexboxFields }
            ?.let { flexboxFields[it.field.fieldName] }
            ?: flexboxFields["S"]
            ?: flexboxFields.values.singleOrNull()
            ?: flexboxFields.values.first()
        check(widthField.declaringClass == adapterClass && flexboxField.declaringClass == bindingClass)

        return KaraokeWidthMembers(
            adapterField, adapterClass, holderClass, itemField, bindMethod,
            widthField, holderBindingClass, bindingField, bindingClass, flexboxField,
        )
    }

    private fun adapterObjects(lyrics: Class<*>, adapterBase: Class<*>): List<String> =
        lyrics.declaredFields.filter { !Modifier.isStatic(it.modifiers) && adapterBase.isAssignableFrom(it.type) }
            .map { "${it.name}:${it.type.name}" }

    private fun findVideoModeField(
        loader: ClassLoader,
        bridge: DexKitBridge,
        paneBaseClass: Class<*>,
        resizeMethod: Method,
        updateSizeMethod: Method,
    ): Field {
        val resizeUsages = bridge.getMethodData(resizeMethod)?.usingFields.orEmpty()
            .filter { it.field.declaredClassName == paneBaseClass.name && it.field.typeName == "boolean" }
        val updateUsages = bridge.getMethodData(updateSizeMethod)?.usingFields.orEmpty()
            .filter { it.field.declaredClassName == paneBaseClass.name && it.field.typeName == "boolean" }
        val resizeWrites = resizeUsages.filter { it.usingType.isWrite() }.map { it.field.fieldName }.distinct()
        val updateWrites = updateUsages.filter { it.usingType.isWrite() }.map { it.field.fieldName }.distinct()
        val resizeAll = resizeUsages.map { it.field.fieldName }.distinct()
        val updateAll = updateUsages.map { it.field.fieldName }.distinct()
        val candidates = listOf(
            resizeWrites intersect updateWrites,
            resizeAll intersect updateAll,
            resizeWrites,
            updateWrites,
            resizeAll,
            updateAll,
        )
        val name = candidates.firstNotNullOfOrNull { it.firstOrNull() }
        if (name != null) return paneBaseClass.getDeclaredField(name)
        return paneBaseClass.declaredFields.first { !Modifier.isStatic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType }
    }

    private fun findMediaBrowserVideoSize(
        loader: ClassLoader,
        bridge: DexKitBridge,
        browserClass: Class<*>,
    ): Triple<Method, Field, Field> {
        // Walk browserClass + superclasses/interfaces for a 0-arg method returning a class whose
        // only 2 non-static primitive fields are ints (Media3 VideoSize: width, height; may also have float/int unappliedRotationDegrees).
        val types = collectHierarchy(browserClass)
        val candidates = types.flatMap { t ->
            t.declaredMethods.filter { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.parameterCount == 0 && !m.returnType.isPrimitive &&
                    !m.returnType.name.startsWith("java.") && !m.returnType.name.startsWith("android.")
            }
        }
        val match = candidates.firstOrNull { m ->
            val fields = m.returnType.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            val ints = fields.filter { it.type == Int::class.javaPrimitiveType }
            val floats = fields.filter { it.type == Float::class.javaPrimitiveType }
            // Media3 VideoSize has (width:int, height:int, unappliedRotationDegrees:int, pixelWidthHeightRatio:float) or shrunk (a:int, b:int)
            ints.size >= 2 && (fields.size == 2 || (ints.size in 2..3 && floats.size <= 1 && fields.size == ints.size + floats.size))
        } ?: error("MediaBrowser videoSize method not found on ${browserClass.name}")
        val intFields = match.returnType.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .sortedBy { it.name }
        val wField = intFields.firstOrNull { it.name == "a" || it.name == "width" } ?: intFields[0]
        val hField = intFields.firstOrNull { (it.name == "b" || it.name == "height") && it !== wField } ?: intFields.first { it !== wField }
        return Triple(match, wField, hField)
    }

    private fun discoverSongLayoutJson(
        loader: ClassLoader,
        bridge: DexKitBridge,
        constraintLayout: Class<*>,
        barrier: Class<*>,
        guideline: Class<*>,
        viewDataBinding: Class<*>,
        bindingRootField: Field,
        controlsBindingBase: Class<*>,
    ): JSONObject {
        val paramsType = constraintLayout.declaredClasses.single { cls ->
            ViewGroup.MarginLayoutParams::class.java.isAssignableFrom(cls)
        }
        val barrierHelper = checkNotNull(barrier.superclass) { "Barrier superclass missing" }
        val barrierGetMargin = barrier.getDeclaredMethod("getMargin")
        val barrierSetMargin = barrier.getDeclaredMethod("setMargin", Int::class.javaPrimitiveType)
        val barrierGetRefs = barrierHelper.getDeclaredMethod("getReferencedIds")
        val barrierSetRefs = barrierHelper.getDeclaredMethod("setReferencedIds", IntArray::class.java)
        val guidelineCtor = guideline.getDeclaredConstructor(Context::class.java)
        val paramsCtor = paramsType.getDeclaredConstructor(ViewGroup.LayoutParams::class.java)

        // DataBindingUtil.getBinding(View) -> ViewDataBinding
        val bindingForView = bridge.findMethod {
            searchPackages("androidx.databinding")
            matcher {
                modifiers(Modifier.STATIC)
                paramTypes(View::class.java.name)
                returnType(viewDataBinding.name)
            }
        }.firstOrNull { m ->
            m.declaredClassName != viewDataBinding.name &&
                (m.invokes.any { it.declaredClassName == viewDataBinding.name } || m.invokes.any { it.methodName == "getTag" })
        }?.getMethodInstance(loader)
            ?: bridge.findMethod {
                searchPackages("androidx.databinding")
                matcher {
                    modifiers(Modifier.STATIC)
                    paramTypes(View::class.java.name)
                    returnType(viewDataBinding.name)
                }
            }.firstOrNull()?.getMethodInstance(loader)
            ?: error("DataBindingUtil.getBinding(View) not found")

        val seekbarPaddingField = controlsBindingBase.declaredFields.single { f ->
            !Modifier.isStatic(f.modifiers) && f.type == java.lang.Float::class.java
        }
        val controlsBindingImpl = bridge.findClass {
            matcher { superClass(controlsBindingBase.name) }
        }.singleOrNull()?.getInstance(loader)
            ?: error("Controls binding impl extending ${controlsBindingBase.name} not found")
        val setSeekbarPaddingMethod = controlsBindingImpl.declaredMethods.single { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Void.TYPE && m.parameterTypes.contentEquals(arrayOf(java.lang.Float::class.java))
        }

        // ConstraintLayout.LayoutParams fields (verify unobfuscated or R8 names)
        fun clField(unobf: String, r8: String, expectedType: Class<*>): Field =
            runCatching { paramsType.getDeclaredField(unobf) }.getOrNull()?.takeIf { it.type == expectedType }
                ?: paramsType.getDeclaredField(r8).also { check(it.type == expectedType) }

        val guideBegin = clField("guideBegin", "a", Int::class.javaPrimitiveType!!)
        val guideEnd = clField("guideEnd", "b", Int::class.javaPrimitiveType!!)
        val guidePercent = clField("guidePercent", "c", Float::class.javaPrimitiveType!!)
        val orientation = clField("orientation", "V", Int::class.javaPrimitiveType!!)
        val startToStart = clField("startToStart", "t", Int::class.javaPrimitiveType!!)
        val endToEnd = clField("endToEnd", "v", Int::class.javaPrimitiveType!!)

        return JSONObject().apply {
            put("classes", JSONObject().apply {
                put("container", constraintLayout.name)
                put("parameters", paramsType.name)
                put("barrier", barrier.name)
                put("guideline", guideline.name)
            })
            put("resources", JSONObject().apply {
                put("container", "player_container")
                put("artworkStart", "artwork_guideline_start")
                put("artworkEnd", "artwork_guideline_end")
                put("metadataStart", "metadata_guideline_start")
                put("metadataEnd", "metadata_guideline_end")
                put("title", "title")
                put("subtitle", "subtitle")
                put("collaborator", "collaborator_pill")
                put("more", "list_left_icon")
                put("controls", "player_controls")
                put("barrier", "metadata_barrier_top")
            })
            put("dimensions", JSONObject().apply {
                put("artworkInset", "margin_24")
                put("metadataInset", "default_padding")
                put("progressInset", "player_seekbar_padding_horizontal")
            })
            put("methods", JSONObject().apply {
                put("barrierGetMargin", methodJson(barrierGetMargin))
                put("barrierSetMargin", methodJson(barrierSetMargin))
                put("barrierGetReferences", methodJson(barrierGetRefs))
                put("barrierSetReferences", methodJson(barrierSetRefs))
                put("bindingForView", methodJson(bindingForView))
                put("setSeekbarPadding", methodJson(setSeekbarPaddingMethod))
            })
            put("fields", JSONObject().apply {
                put("guideBegin", fieldJson(guideBegin))
                put("guideEnd", fieldJson(guideEnd))
                put("guidePercent", fieldJson(guidePercent))
                put("orientation", fieldJson(orientation))
                put("startToStart", fieldJson(startToStart))
                put("endToEnd", fieldJson(endToEnd))
                put("bindingRoot", fieldJson(bindingRootField))
                put("seekbarPadding", fieldJson(seekbarPaddingField))
            })
            put("constructors", JSONObject().apply {
                put("guideline", constructorJson(guidelineCtor))
                put("parameters", constructorJson(paramsCtor))
            })
        }
    }

    private data class BackgroundRecoveryMembers(
        val detach: Method,
        val setArtwork: Method,
        val source: Field,
        val queued: Field,
        val derived: Field,
        val shader: Field,
        val previousShader: Field,
        val paint: Field,
        val previousPaint: Field,
        val fade: Field,
    )

    private fun discoverBackgroundRecovery(loader: ClassLoader, bridge: DexKitBridge): BackgroundRecoveryMembers {
        val bgView = loader.loadClass(LYRICS_BACKGROUND_VIEW)
        val detach = bgView.getDeclaredMethod("onDetachedFromWindow")
        val setArtwork = bgView.getDeclaredMethod("setArtwork", Bitmap::class.java)
        val fields = bgView.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }

        val animators = fields.filter { it.type == ValueAnimator::class.java }
        val fade = animators.firstOrNull { it.name == "y" || it.name == "fade" }
            ?: animators.firstOrNull()
            ?: error("LyricsBackgroundLayerView fade animator not found")
        val paints = fields.filter { it.type == Paint::class.java }.sortedBy { it.name }
        val shaders = fields.filter { it.type == BitmapShader::class.java }.sortedBy { it.name }
        val bitmaps = fields.filter { it.type == Bitmap::class.java }
        check(paints.size >= 2 && shaders.size >= 2 && bitmaps.size >= 3)

        // Derived bitmap is the one recycled/nulled in onDetachedFromWindow
        val detachBitmaps = bridge.getMethodData(detach)?.usingFields.orEmpty()
            .filter { it.field.declaredClassName == bgView.name && it.field.typeName == Bitmap::class.java.name }
            .map { it.field.fieldName }.toSet()
        val derived = bitmaps.firstOrNull { it.name in detachBitmaps }
            ?: bitmaps.firstOrNull { it.name == "e" }
            ?: bitmaps.last()
        val remaining = bitmaps.filter { it !== derived }.sortedBy { it.name }
        val source = remaining.firstOrNull { it.name == "b" } ?: remaining[0]
        val queued = remaining.firstOrNull { it.name == "c" && it !== source } ?: remaining.first { it !== source }

        return BackgroundRecoveryMembers(
            detach = detach,
            setArtwork = setArtwork,
            source = source,
            queued = queued,
            derived = derived,
            shader = shaders[0],
            previousShader = shaders[1],
            paint = paints[0],
            previousPaint = paints[1],
            fade = fade,
        )
    }

    private data class PlaybackModesMembers(
        val methods: Map<String, Method>,
        val fields: Map<String, Field>,
    )

    private fun discoverTabletPlaybackModes(
        loader: ClassLoader,
        bridge: DexKitBridge,
        controller: Class<*>,
        browserMethod: Method,
    ): PlaybackModesMembers {
        val browserType = browserMethod.returnType
        val getShuffle = findNamedMethodInHierarchyOrInterfaces(browserType, "getShuffleModeEnabled")
        val setShuffle = findNamedMethodInHierarchyOrInterfaces(browserType, "setShuffleModeEnabled", Boolean::class.javaPrimitiveType!!)
        val getRepeat = findNamedMethodInHierarchyOrInterfaces(browserType, "getRepeatMode")
        val setRepeat = findNamedMethodInHierarchyOrInterfaces(browserType, "setRepeatMode", Int::class.javaPrimitiveType!!)
        val looper = findNamedMethodInHierarchyOrInterfaces(browserType, "getApplicationLooper")

        val controllerType = getShuffle.declaringClass
        val commandAvailable = collectHierarchy(controllerType).firstNotNullOf { cls ->
            cls.declaredMethods.firstOrNull { m ->
                !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                    m.returnType == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }
        }
        // Backend field on controllerType: read by getShuffleModeEnabled() -> invokes isConnected() () -> boolean
        val shuffleData = bridge.getMethodData(getShuffle)
        val backendField = shuffleData?.usingFields
            ?.firstOrNull { it.field.declaredClassName == controllerType.name && !it.field.typeName.startsWith("java.") && !it.field.typeName.startsWith("android.") }
            ?.field?.getFieldInstance(loader)
            ?: controllerType.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.type.name.startsWith(controllerType.name + "\$")
            }
            ?: error("MediaController backend field not found")
        val connectedMethod = shuffleData?.invokes
            ?.firstOrNull { it.declaredClassName == backendField.type.name && it.paramCount == 0 && it.returnTypeName == "boolean" }
            ?.getMethodInstance(loader)
            ?: backendField.type.declaredMethods.firstOrNull { m ->
                !Modifier.isStatic(m.modifiers) && m.parameterCount == 0 && m.returnType == Boolean::class.javaPrimitiveType
            }
            ?: error("MediaController backend isConnected() method not found")

        val methods = linkedMapOf(
            "tablet-playback-media-browser" to browserMethod,
            "tablet-playback-get-shuffle" to getShuffle,
            "tablet-playback-set-shuffle" to setShuffle,
            "tablet-playback-get-repeat" to getRepeat,
            "tablet-playback-set-repeat" to setRepeat,
            "tablet-playback-application-looper" to looper,
            "tablet-playback-command-available" to commandAvailable,
            "tablet-playback-backend-connected" to connectedMethod,
        )
        val fields = linkedMapOf(
            "tablet-playback-controller-backend" to backendField,
        )
        // mainState & modeBlocked are optional: if absent, TabletPlaybackModes relies on Media3 commandAvailable(14/15)
        runCatching {
            val stateField = controller.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.name == "H" &&
                    f.type.name.startsWith("com.apple.android.music.player.")
            }
            val blockedField = stateField?.type?.declaredFields?.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.name == "M" && f.type == Boolean::class.javaPrimitiveType
            }
            if (stateField != null && blockedField != null) {
                fields["tablet-playback-main-state"] = stateField
                fields["tablet-playback-mode-blocked"] = blockedField
            }
        }
        return PlaybackModesMembers(methods, fields)
    }

    private fun discoverAlphaGradientEdges(
        loader: ClassLoader,
        bridge: DexKitBridge,
        alphaGradient: Class<*>,
    ): JSONObject? {
        val allBools = alphaGradient.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Boolean::class.javaPrimitiveType }
            .map { it.name }
            .sorted()
        val setFadeSizes = alphaGradient.declaredMethods.singleOrNull { m ->
            !Modifier.isStatic(m.modifiers) && !m.isSynthetic && !m.isBridge &&
                m.returnType == Void.TYPE &&
                m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
        }
        if (setFadeSizes != null) {
            val vertical = bridge.getMethodData(setFadeSizes)?.usingFields.orEmpty()
                .filter { it.usingType.isWrite() && it.field.declaredClassName == alphaGradient.name && it.field.typeName == "boolean" }
                .map { it.field.fieldName }
                .distinct()
            if (vertical.size == 2) {
                val horizontal = allBools.filter { it !in vertical }.take(2)
                if (horizontal.size == 2) {
                    return JSONObject().apply {
                        put("vertical", JSONArray(vertical))
                        put("horizontal", JSONArray(horizontal))
                        put("requiredIntegers", JSONArray())
                    }
                }
            }
        }
        if (allBools.size == 4) {
            return JSONObject().apply {
                put("vertical", JSONArray(allBools.take(2)))
                put("horizontal", JSONArray(allBools.drop(2)))
                put("requiredIntegers", JSONArray())
            }
        }
        return null
    }

    // =========================================================================
    // Reflection & JSON Serialization Utilities
    // =========================================================================

    private fun loadClassOrNull(loader: ClassLoader, name: String): Class<*>? =
        runCatching { Class.forName(name, false, loader) }.getOrNull()

    private fun walkSuperclasses(start: Class<*>): Sequence<Class<*>> =
        generateSequence(start) { it.superclass }

    private fun collectHierarchy(start: Class<*>): List<Class<*>> {
        val visited = LinkedHashSet<Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        queue.add(start)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) continue
            current.superclass?.let(queue::add)
            current.interfaces.forEach(queue::add)
        }
        return visited.toList()
    }

    private fun findDeclaredInHierarchy(start: Class<*>, name: String, vararg params: Class<*>): Method {
        for (cls in walkSuperclasses(start)) {
            runCatching { cls.getDeclaredMethod(name, *params) }.getOrNull()?.let { return it }
        }
        throw NoSuchMethodException("${start.name}#$name")
    }

    private fun findNamedMethodInHierarchyOrInterfaces(start: Class<*>, name: String, vararg params: Class<*>): Method {
        for (cls in collectHierarchy(start)) {
            runCatching { cls.getDeclaredMethod(name, *params) }.getOrNull()
                ?.takeIf { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && !it.isBridge }
                ?.let { return it }
        }
        throw NoSuchMethodException("${start.name}#$name")
    }

    private fun findSingleMethodInHierarchy(
        start: Class<*>,
        stopInclusive: Class<*>,
        predicate: (Method) -> Boolean,
    ): Method {
        for (cls in walkSuperclasses(start)) {
            cls.declaredMethods.firstOrNull(predicate)?.let { return it }
            if (cls == stopInclusive) break
        }
        error("No matching method found between ${start.name} and ${stopInclusive.name}")
    }

    private fun methodJson(method: Method, invocationOnly: Boolean = false): JSONObject = JSONObject().apply {
        put("owner", method.declaringClass.name)
        put("name", method.name)
        put("parameters", JSONArray(method.parameterTypes.map { it.name }))
        put("returns", method.returnType.name)
        put("static", Modifier.isStatic(method.modifiers))
        if (invocationOnly) put("invocationOnly", true)
    }

    private fun fieldJson(field: Field): JSONObject = JSONObject().apply {
        put("owner", field.declaringClass.name)
        put("name", field.name)
        put("type", field.type.name)
    }

    private fun constructorJson(ctor: Constructor<*>): JSONObject = JSONObject().apply {
        put("owner", ctor.declaringClass.name)
        put("parameters", JSONArray(ctor.parameterTypes.map { it.name }))
    }
}
