package com.dhphuc.unlockfilter60fps

import android.content.Context
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Properties

class MainHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "UnlockFilter60fpsColorOS"
        private const val TARGET_PKG = "com.oplus.camera"
        private const val FEATURE_TABLE_CLASS =
            "com.oplus.ocs.camera.configure.ProtobufFeatureConfig\$FeatureTable"
        private const val FEATURE_CLASS =
            "com.oplus.ocs.camera.configure.ProtobufFeatureConfig\$Feature"
        private const val FEATURE_KEY_CLASS =
            "com.oplus.ocs.camera.config.FeatureKey"
        private const val UPDATE_HELPER_CLASS =
            "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper"
        private const val CAMERA_CONFIG_CLASS =
            "com.oplus.camera.configure.CameraConfig"
        private const val PALETTE_SEEKBAR_COLORS_CLASS =
            "com.oplus.ocs.camera.ipuapi.process.filter.palette.PaletteSeekbarColors"
        private const val PALETTE_SEEKBAR_RECIPE_CLASS =
            "com.oplus.ocs.camera.ipuapi.process.filter.palette.PaletteSeekbarColorRecipe"
        private const val PALETTE_COLORS_CLASS =
            "com.oplus.ocs.camera.ipuapi.process.filter.palette.PaletteColors"
        private const val PALETTE_COLOR_RECIPE_CLASS =
            "com.oplus.ocs.camera.ipuapi.process.filter.palette.PaletteColorRecipe"
        private const val COMBINE_LUT_HELPER_CLASS =
            "com.oplus.ocs.camera.CombineLutHelper"
        private const val AI_COMPOSITION_HELPER_CLASS =
            "com.oplus.ocs.camera.OplusAICompositionHelper"
        private const val AI_COMPOSITION_CALLBACK_CLASS =
            "com.oplus.ocs.camera.OplusAICompositionHelper\$CompositionStreamCallback"

        private const val MODE_VIDEO = "video_mode"
        private const val MODE_PHOTO = "photo_mode"
        private const val MODE_MASTER_VIDEO = "master_video_mode"
        private const val MODE_COMMON_VIDEO = "commonVideo"
        private const val FILTER_FEATURE_NAME = "com.oplus.camera.feature.filter"
        private const val FILTER_FEATURE_KEY = "feature_filter_index"
        private const val FILTER_VALUE_RANGE = "[0~100]"
        private const val FILTER_DEFAULT_VALUE = "0"
        private const val FILTER_ENTRY_TYPE =
            "main_menu,other_app,video_other_app,quick_launch,watch,gimbal"
        private const val FILTER_VALUE_TYPE = "int"

        private const val AI_COMPOSITION_FEATURE = "com.oplus.camera.feature.ai_composition"
        private const val AI_COMPOSITION_KEY = "key_ai_composition"

        private const val LOG_VIDEO_FEATURE = "com.oplus.camera.feature.logvideo"
        private const val LOG_VIDEO_KEY = "pref_log_video_key"
        private const val MASTER_VIDEO_FEATURE_LIST_KEY = "com.oplus.camera.master.video.feature.list"

        // getSupportFunction(String) dispatch keys gating Pro/Master Video's quality (resolution/fps)
        // chooser and Log recording behind hardware-capability maps that unsupported devices lack.
        private const val MASTER_VIDEO_QUALITY_CHOOSER_KEY = "pref_master_video_size_and_fps"
        private const val MASTER_VIDEO_LOG_SUPPORT_KEY = "func_master_video_log"
        private val FORCED_SUPPORT_FUNCTION_KEYS = setOf(
            MASTER_VIDEO_QUALITY_CHOOSER_KEY,
            MASTER_VIDEO_LOG_SUPPORT_KEY
        )

        private const val VIDEO_SIZE_FEATURE = "com.oplus.camera.feature.video_size"
        private const val VIDEO_FPS_FEATURE = "com.oplus.configure.video.fps"
        private const val VIDEO_AI_ENHANCE_FEATURE = "com.oplus.camera.feature.ai_enhancement_video"
        private const val VIDEO_SIZE_1080P = "video_size_1080p"
        private const val VIDEO_SIZE_4K = "video_size_4kuhd"
        private const val VIDEO_RETENTION_FILTER = "oplus_video_filter_portrait_retention"

        private val KEEP_CONFLICT_KEYS = setOf(
            "pref_video_super_eis_key",
            "key_video_dolby",
            "pref_video_blur_menu",
            "key_ultra_night_video"
        )

        private val STANDARD_CAMERAS = listOf(
            "rear_main",
            "rear_tele",
            "rear_sat",
            "rear_wide",
            "front_main"
        )

        private val REAR_CAMERAS = listOf(
            "rear_main",
            "rear_wide",
            "rear_sat",
            "rear_tele"
        )

        // VendorTags injected into oplus_camera_config (Color Palette / LUT + Offline AI Composition)
        private val VENDOR_TAG_OVERRIDES = listOf(
            // Color Palette / LUT Color (keep palette.capture.enable=0 to prevent APS libBasicTonePhoto.so freeLutCPU() SIGABRT on session reinit)
            VendorTagOverride("com.oplus.feature.color.palette.support", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.palette.capture.enable", "Byte", "1", "0"),
            VendorTagOverride("com.oplus.3d.lut.support", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.camera.preview.hdr.transform.lut.video.support", "Byte", "1", "1"),
            // Offline Local AI Composition (cloud inspiration explicitly disabled; ai_capture_guide omitted due to ColorOS 17 BaseMode.e1 recursion)
            VendorTagOverride("com.oplus.auto.composition.enable", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.ai.composition.enable", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.feature.aicomposition.realscene.support", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.ai.perfect.shot.guide.support", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.feature.aicomposition.inspiration.support", "Byte", "1", "0")
        )

        private val BOOLEAN_CONFIG_OVERRIDES = mapOf(
            "com.oplus.feature.color.palette.support" to true,
            "com.oplus.palette.capture.enable" to false,
            "com.oplus.3d.lut.support" to true,
            "com.oplus.camera.preview.hdr.transform.lut.video.support" to true,
            "com.oplus.auto.composition.enable" to true,
            "com.oplus.ai.composition.enable" to true,
            "com.oplus.feature.aicomposition.realscene.support" to true,
            "com.oplus.ai.perfect.shot.guide.support" to true,
            "com.oplus.feature.aicomposition.inspiration.support" to false
        )

        private val inResetCheck = ThreadLocal<Int>()
        private val inFilterVideoCheck = ThreadLocal<Int>()
        private val combineLutLock = Any()
        @Volatile private var cachedBaseLut: FloatArray? = null
        @Volatile private var cachedBaseLutSize: Int = 17
        @Volatile private var cachedBaseLutKey: String? = null

        private val aiCompLock = Any()
        @Volatile private var aiTrackX: Float = 0f
        @Volatile private var aiTrackY: Float = 0f
        @Volatile private var aiTrackW: Int = 1080
        @Volatile private var aiTrackH: Int = 1440
        @Volatile private var aiTrackZoom: Float = 1f
        @Volatile private var aiLastImu: FloatArray? = null
        @Volatile private var aiLastTs: Long = 0L
        @Volatile private var aiImuLogged: Boolean = false
    }

    private data class VendorTagOverride(
        val tag: String,
        val type: String,
        val count: String,
        val value: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("VendorTag", tag)
            put("Type", type)
            put("Count", count)
            put("Value", value)
        }
    }

    private data class ResolvedHooks(
        val checkVideoFilterReset: String?,
        val resetFilter: String?,
        val onFilterSelected: String?,
        val onFeatureConflict: String?,
        val getFeatureValue: String?,
        val cameraConfigClass: String?,
        val lutPersistenceClass: String?,
        val getSupportFunction: String?
    )

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PKG) return

        val classLoader = lpparam.classLoader
        val resolved = resolveWithCache(lpparam)

        hookOplusCameraConfig(classLoader)
        hookCameraConfigBoolean(classLoader, resolved?.cameraConfigClass)
        hookPaletteSeekbarColors(classLoader)
        hookCombineLutHelper(classLoader)
        hookOplusAICompositionHelper(classLoader)
        hookLutListPersistenceManager(classLoader, resolved?.lutPersistenceClass)
        hookProtobufFeatureTable(classLoader)

        if (resolved != null) {
            hookResolvedFilterPresenter(resolved, classLoader)
        } else {
            XposedBridge.log("[$TAG] DexKit failed to resolve FilterPresenter hooks")
        }
    }

    private fun hookOplusCameraConfig(classLoader: ClassLoader) {
        runCatching {
            val helperClass = XposedHelpers.findClass(UPDATE_HELPER_CLASS, classLoader)
            XposedBridge.hookAllMethods(helperClass, "getValidConfigData", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val isCameraConfig = param.args.any { it == "oplus_camera_config" }
                    if (!isCameraConfig) return

                    val raw = param.result as? String ?: return
                    if (raw.isBlank()) return

                    runCatching {
                        val modified = injectVendorTags(raw)
                        if (modified != null) {
                            param.result = modified
                            XposedBridge.log("[$TAG] Injected ${VENDOR_TAG_OVERRIDES.size} LUT/Palette/OfflineGuide VendorTags into oplus_camera_config")
                        }
                    }.onFailure { err ->
                        XposedBridge.log("[$TAG] Failed to patch oplus_camera_config: ${err.message}")
                    }
                }
            })
            XposedBridge.log("[$TAG] Hooked UpdateHelper.getValidConfigData")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook UpdateHelper.getValidConfigData: ${it.message}")
        }
    }

    private fun injectVendorTags(rawJson: String): String? {
        val trimmed = rawJson.trim()
        val wrapperObj: JSONObject?
        val arr: JSONArray

        if (trimmed.startsWith("[")) {
            wrapperObj = null
            arr = JSONArray(trimmed)
        } else if (trimmed.startsWith("{")) {
            wrapperObj = JSONObject(trimmed)
            arr = when {
                wrapperObj.has("file_data") && wrapperObj.optJSONArray("file_data") != null ->
                    wrapperObj.getJSONArray("file_data")
                wrapperObj.has("appConfig") && wrapperObj.optJSONArray("appConfig") != null ->
                    wrapperObj.getJSONArray("appConfig")
                else -> return null
            }
        } else {
            return null
        }

        val existingIndex = HashMap<String, Int>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val tag = obj.optString("VendorTag")
            if (tag.isNotEmpty()) {
                existingIndex[tag] = i
            }
        }

        for (override in VENDOR_TAG_OVERRIDES) {
            val idx = existingIndex[override.tag]
            if (idx != null) {
                arr.put(idx, override.toJson())
            } else {
                arr.put(override.toJson())
            }
        }

        return if (wrapperObj != null) {
            if (wrapperObj.has("file_data")) {
                wrapperObj.put("file_data", arr)
            } else {
                wrapperObj.put("appConfig", arr)
            }
            wrapperObj.toString()
        } else {
            arr.toString()
        }
    }

    private fun hookCameraConfigBoolean(classLoader: ClassLoader, dexKitClassName: String? = null) {
        runCatching {
            val configClass = XposedHelpers.findClassIfExists(CAMERA_CONFIG_CLASS, classLoader)
                ?: dexKitClassName?.let { XposedHelpers.findClassIfExists(it, classLoader) }
                ?: run {
                    XposedBridge.log("[$TAG] CameraConfig class not found")
                    return
                }
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args.firstOrNull() as? String ?: return
                    BOOLEAN_CONFIG_OVERRIDES[key]?.let { override ->
                        param.result = override
                    }
                }
            }
            var boolCount = 0
            var intArrCount = 0
            val intArrayHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val key = param.args.firstOrNull() as? String ?: return
                    if (key != MASTER_VIDEO_FEATURE_LIST_KEY) return
                    val orig = param.result as? IntArray
                    val out = IntArray(maxOf(orig?.size ?: 0, 12))
                    if (orig != null) System.arraycopy(orig, 0, out, 0, orig.size)
                    // 1 = Log Video, 4 = Log LUT preview, 8 = Custom .cube LUT
                    out[1] = 1
                    out[4] = 1
                    out[8] = 1
                    param.result = out
                }
            }
            for (m in configClass.declaredMethods) {
                val params = m.parameterTypes
                if (params.isNotEmpty() &&
                    params[0] == String::class.java &&
                    java.lang.reflect.Modifier.isStatic(m.modifiers)
                ) {
                    if (m.returnType == Boolean::class.javaPrimitiveType) {
                        XposedBridge.hookMethod(m, hook)
                        boolCount++
                    } else if (m.returnType == IntArray::class.java) {
                        XposedBridge.hookMethod(m, intArrayHook)
                        intArrCount++
                    }
                }
            }
            XposedBridge.log("[$TAG] Hooked $boolCount bool & $intArrCount int[] methods on ${configClass.simpleName}")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook CameraConfig boolean methods: ${it.message}")
        }
    }

    private fun hookPaletteSeekbarColors(classLoader: ClassLoader) {
        runCatching {
            val colorsClass = XposedHelpers.findClass(PALETTE_SEEKBAR_COLORS_CLASS, classLoader)
            val recipeClass = XposedHelpers.findClass(PALETTE_SEEKBAR_RECIPE_CLASS, classLoader)
            val recipeCtor = recipeClass.getConstructor(IntArray::class.java)

            val defaultGradient = intArrayOf(
                0xFF6B8DD6.toInt(),
                0xFFF5F5F5.toInt(),
                0xFFE8A87C.toInt()
            )
            val cachedDefault = recipeCtor.newInstance(defaultGradient)

            XposedHelpers.findAndHookMethod(
                colorsClass,
                "get",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = (param.args[0] as? String).orEmpty().lowercase()
                        val colors = when {
                            "warm" in key || "sunset" in key || "gold" in key ->
                                intArrayOf(0xFF4A6FA5.toInt(), 0xFFFFD194.toInt(), 0xFFFF8C42.toInt())
                            "cool" in key || "blue" in key || "cyan" in key ->
                                intArrayOf(0xFF1E3C72.toInt(), 0xFF74B9FF.toInt(), 0xFFE0F7FA.toInt())
                            "bw" in key || "mono" in key || "gray" in key ->
                                intArrayOf(0xFF222222.toInt(), 0xFF888888.toInt(), 0xFFEEEEEE.toInt())
                            else -> null
                        }
                        param.result = if (colors != null) recipeCtor.newInstance(colors) else cachedDefault
                    }
                }
            )
            XposedHelpers.findAndHookMethod(
                colorsClass,
                "hasSeekbarColors",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )
            XposedBridge.log("[$TAG] Hooked PaletteSeekbarColors.get/hasSeekbarColors fallback")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook PaletteSeekbarColors: ${it.message}")
        }

        runCatching {
            val paletteColorsClass = XposedHelpers.findClass(PALETTE_COLORS_CLASS, classLoader)
            val paletteRecipeClass = XposedHelpers.findClass(PALETTE_COLOR_RECIPE_CLASS, classLoader)
            val paletteRecipeCtor = paletteRecipeClass.getConstructor(
                IntArray::class.java,
                IntArray::class.java,
                IntArray::class.java,
                IntArray::class.java
            )

            val defaultSecondary = intArrayOf(
                0xFF2B5876.toInt(),
                0xFF8EC5FC.toInt(),
                0xFFE8A87C.toInt()
            )
            val defaultEmphasis = intArrayOf(
                0xFF3A7BD5.toInt(),
                0xFFF5F5F5.toInt(),
                0xFFFF8C42.toInt()
            )
            val cachedPaletteRecipe = paletteRecipeCtor.newInstance(
                defaultSecondary,
                defaultEmphasis,
                defaultEmphasis,
                defaultSecondary
            )

            XposedHelpers.findAndHookMethod(
                paletteColorsClass,
                "get",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = cachedPaletteRecipe
                    }
                }
            )
            XposedHelpers.findAndHookMethod(
                paletteColorsClass,
                "hasPalette",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )
            XposedBridge.log("[$TAG] Hooked PaletteColors.get/hasPalette fallback")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook PaletteColors: ${it.message}")
        }
    }

    private fun hookCombineLutHelper(classLoader: ClassLoader) {
        runCatching {
            val helperClass = XposedHelpers.findClass(COMBINE_LUT_HELPER_CLASS, classLoader)

            // 1) Redirect 6-arg init(..., palettePath) -> 5-arg initV2(...) because /odm/etc/camera/basictone/palette
            // does not exist on CPH2825 and initV3 fails or leaves engine uninitialized.
            XposedHelpers.findAndHookMethod(
                helperClass,
                "init",
                String::class.java,
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val res = synchronized(combineLutLock) {
                            cachedBaseLut = null
                            cachedBaseLutKey = null
                            runCatching {
                                XposedHelpers.callMethod(
                                    param.thisObject,
                                    "init",
                                    param.args[0],
                                    param.args[1],
                                    param.args[2],
                                    param.args[3],
                                    param.args[4]
                                ) as? Int ?: 0
                            }.onFailure { err ->
                                XposedBridge.log("[$TAG] CombineLutHelper.initV3->initV2 fallback error: ${err.message}")
                            }.getOrDefault(0)
                        }
                        XposedBridge.log("[$TAG] CombineLutHelper.init(6-arg) redirected to initV2 -> $res")
                        param.result = res
                    }
                }
            )

            // Invalidate cached base LUT on release()
            XposedHelpers.findAndHookMethod(
                helperClass,
                "release",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        synchronized(combineLutLock) {
                            cachedBaseLut = null
                            cachedBaseLutKey = null
                        }
                    }
                }
            )

            // 2) Intercept 9-arg process(x, y, v=saturation, w=contrast, z, A, B, m[], outSize[]) BEFORE it hits
            // the ABI-mismatched native CombineLutJNI.processV3.
            // IMPORTANT: Always pass v=0, w=0 to native processV2 so Param_BasicTone_CPU_V2::BasicToneProcessNext
            // never crashes on negative/out-of-range palette values, cache the neutral base 3D LUT under lock,
            // and apply real-time 3D LUT tone/contrast & saturation grading on every drag!
            XposedHelpers.findAndHookMethod(
                helperClass,
                "process",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Array<String>::class.java,
                IntArray::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val x = param.args[0] as? Int ?: 0
                        val y = param.args[1] as? Int ?: 0
                        val sat = param.args[2] as? Int ?: 0
                        val contrast = param.args[3] as? Int ?: 0
                        val paletteArgs = param.args[7] as? Array<*>
                        val outSize = param.args[8] as? IntArray ?: IntArray(1)

                        val baseKey = "$x:$y"
                        val baseLut: FloatArray = synchronized(combineLutLock) {
                            val existing = cachedBaseLut
                            if (existing != null && cachedBaseLutKey == baseKey) {
                                outSize[0] = cachedBaseLutSize
                                existing
                            } else {
                                val tempSize = IntArray(1)
                                val fresh = runCatching {
                                    XposedHelpers.callMethod(
                                        param.thisObject,
                                        "process",
                                        x,
                                        y,
                                        0,
                                        0,
                                        param.args[4],
                                        param.args[5],
                                        param.args[6],
                                        tempSize
                                    ) as? FloatArray
                                }.onFailure { err ->
                                    XposedBridge.log("[$TAG] CombineLutHelper.processV2(0,0) error: ${err.message}")
                                }.getOrNull()

                                if (fresh != null && fresh.size >= 3) {
                                    val dim = if (tempSize[0] > 0) tempSize[0] else 17
                                    cachedBaseLut = fresh
                                    cachedBaseLutSize = dim
                                    cachedBaseLutKey = baseKey
                                    outSize[0] = dim
                                    fresh
                                } else {
                                    val id = buildIdentityLut3d(17)
                                    cachedBaseLut = id
                                    cachedBaseLutSize = 17
                                    cachedBaseLutKey = baseKey
                                    outSize[0] = 17
                                    id
                                }
                            }
                        }

                        val lut = baseLut.copyOf()
                        applyPaletteGradingToLut(lut, sat, contrast, paletteArgs)
                        XposedBridge.log("[$TAG] CombineLutHelper.process(V3): x=$x y=$y sat=$sat contrast=$contrast dim=${outSize[0]} len=${lut.size}")
                        param.result = lut
                    }
                }
            )

            XposedBridge.log("[$TAG] Hooked CombineLutHelper.init(6-arg), release(), process(9-arg) -> safe cached V2 + real-time 3D LUT grading")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook CombineLutHelper: ${it.message}")
        }
    }

    private fun buildIdentityLut3d(dim: Int): FloatArray {
        val out = FloatArray(dim * dim * dim * 3)
        val scale = 1.0f / (dim - 1).coerceAtLeast(1)
        var idx = 0
        for (b in 0 until dim) {
            val bf = b * scale
            for (g in 0 until dim) {
                val gf = g * scale
                for (r in 0 until dim) {
                    out[idx++] = r * scale
                    out[idx++] = gf
                    out[idx++] = bf
                }
            }
        }
        return out
    }

    private fun applyPaletteGradingToLut(
        lut: FloatArray,
        satRaw: Int,
        contrastRaw: Int,
        paletteArgs: Array<*>?
    ) {
        if (lut.size < 3) return
        val paletteFlag = (paletteArgs?.getOrNull(5) as? String)?.toIntOrNull() ?: 1
        if (paletteFlag == 0) return

        // PalettePanelView 2D pad drives:
        //   contrastRaw (arg[3], PaletteContrastController) -> Tone / Exposure / Contrast
        //   satRaw      (arg[2], PaletteSaturationController) -> Saturation / Color Vibrance
        // Typical OPPO PalettePanelView range is -50..+50 (or -100..+100).
        val nTone = (contrastRaw / 50f).coerceIn(-1.5f, 1.5f)
        val nSat = (satRaw / 50f).coerceIn(-1.5f, 1.5f)

        if (nTone == 0f && nSat == 0f) return

        // Tone/Contrast axis: positive = brighter/punchier, negative = moodier/deeper shadows
        val contrastFactor = (1.0f + nTone * 0.22f).coerceIn(0.65f, 1.45f)
        val exposureOffset = nTone * 0.12f
        val gamma = Math.pow(2.0, (-nTone * 0.28).toDouble()).toFloat()

        // Saturation axis: -1.5 -> near monochrome, 0 -> neutral, +1.5 -> rich vivid
        val satFactor = (1.0f + nSat * 0.65f).coerceIn(0.0f, 2.1f)
        // Subtle warmth tint along positive saturation so Lumo Color feels filmic
        val warmth = nSat * 0.035f

        var i = 0
        val len = lut.size - 2
        while (i < len) {
            var r = lut[i].coerceIn(0f, 1f)
            var g = lut[i + 1].coerceIn(0f, 1f)
            var b = lut[i + 2].coerceIn(0f, 1f)

            // Smooth gamma curve for tone/brightness
            if (nTone != 0f) {
                r = Math.pow(r.toDouble(), gamma.toDouble()).toFloat()
                g = Math.pow(g.toDouble(), gamma.toDouble()).toFloat()
                b = Math.pow(b.toDouble(), gamma.toDouble()).toFloat()
                r = (r - 0.5f) * contrastFactor + 0.5f + exposureOffset * 0.35f
                g = (g - 0.5f) * contrastFactor + 0.5f + exposureOffset * 0.35f
                b = (b - 0.5f) * contrastFactor + 0.5f + exposureOffset * 0.35f
            }

            // Saturation
            if (nSat != 0f) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = luma + (r - luma) * satFactor
                g = luma + (g - luma) * satFactor
                b = luma + (b - luma) * satFactor

                val midWeight = (1f - kotlin.math.abs(2f * luma.coerceIn(0f, 1f) - 1f)).coerceIn(0.15f, 1f)
                r += warmth * midWeight
                b -= warmth * midWeight
            }

            lut[i] = r.coerceIn(0f, 1f)
            lut[i + 1] = g.coerceIn(0f, 1f)
            lut[i + 2] = b.coerceIn(0f, 1f)
            i += 3
        }
    }

    private fun hookOplusAICompositionHelper(classLoader: ClassLoader) {
        runCatching {
            val helperClass = XposedHelpers.findClass(AI_COMPOSITION_HELPER_CLASS, classLoader)
            val callbackClass = XposedHelpers.findClass(AI_COMPOSITION_CALLBACK_CLASS, classLoader)

            val noOpHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.result = null
                }
            }
            XposedHelpers.findAndHookMethod(helperClass, "initComposition", noOpHook)
            XposedHelpers.findAndHookMethod(helperClass, "initTracker", String::class.java, noOpHook)
            XposedHelpers.findAndHookMethod(helperClass, "setDumpEnabled", Boolean::class.javaPrimitiveType, noOpHook)
            XposedHelpers.findAndHookMethod(helperClass, "setUseGyro", Boolean::class.javaPrimitiveType, noOpHook)

            val resetHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    synchronized(aiCompLock) {
                        aiLastImu = null
                        aiLastTs = 0L
                    }
                    param.result = null
                }
            }
            XposedHelpers.findAndHookMethod(helperClass, "reset", resetHook)
            XposedHelpers.findAndHookMethod(helperClass, "release", resetHook)

            XposedHelpers.findAndHookMethod(
                helperClass,
                "runComposition",
                HardwareBuffer::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val buf = param.args[0] as? HardwareBuffer
                        val json = computeOfflineCompositionJson(buf)
                        XposedBridge.log("[$TAG] OplusAICompositionHelper.runComposition -> $json")
                        param.result = json
                    }
                }
            )

            XposedHelpers.findAndHookMethod(
                helperClass,
                "runCompositionStreaming",
                HardwareBuffer::class.java,
                callbackClass,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val buf = param.args[0] as? HardwareBuffer
                        val cb = param.args[1]
                        if (cb == null) {
                            param.result = false
                            return
                        }
                        val json = computeOfflineCompositionJson(buf)
                        XposedBridge.log("[$TAG] OplusAICompositionHelper.runCompositionStreaming -> $json")
                        runCatching {
                            XposedHelpers.callMethod(cb, "onEvent", 1, json)
                            XposedHelpers.callMethod(cb, "onEvent", 2, json)
                        }.onFailure { err ->
                            XposedBridge.log("[$TAG] CompositionStreamCallback.onEvent error: ${err.message}")
                        }
                        param.result = true
                    }
                }
            )

            XposedHelpers.findAndHookMethod(
                helperClass,
                "initializeTracker",
                HardwareBuffer::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                FloatArray::class.java,
                FloatArray::class.java,
                FloatArray::class.java,
                Float::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val w = (param.args[1] as? Int ?: 1080).coerceAtLeast(1)
                        val h = (param.args[2] as? Int ?: 1440).coerceAtLeast(1)
                        val tx = (param.args[3] as? FloatArray)?.firstOrNull() ?: (w * 0.5f)
                        val ty = (param.args[4] as? FloatArray)?.firstOrNull() ?: (h * 0.5f)
                        val imu = param.args[5] as? FloatArray
                        val zoom = (param.args[6] as? Float ?: 1f).coerceAtLeast(0.5f)
                        val ts = param.args[7] as? Long ?: 0L

                        synchronized(aiCompLock) {
                            aiTrackW = w
                            aiTrackH = h
                            aiTrackX = tx
                            aiTrackY = ty
                            aiTrackZoom = zoom
                            aiLastImu = imu?.copyOf()
                            aiLastTs = ts
                            aiImuLogged = false
                        }
                        XposedBridge.log("[$TAG] OplusAICompositionHelper.initializeTracker: w=$w h=$h target=($tx,$ty) zoom=$zoom imuLen=${imu?.size}")
                        param.result = true
                    }
                }
            )

            XposedHelpers.findAndHookMethod(
                helperClass,
                "track",
                HardwareBuffer::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                FloatArray::class.java,
                Long::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val w = (param.args[1] as? Int ?: aiTrackW).coerceAtLeast(1)
                        val h = (param.args[2] as? Int ?: aiTrackH).coerceAtLeast(1)
                        val imu = param.args[3] as? FloatArray
                        val ts = param.args[4] as? Long ?: 0L

                        val result = synchronized(aiCompLock) {
                            val prevImu = aiLastImu
                            if (!aiImuLogged && imu != null) {
                                aiImuLogged = true
                                XposedBridge.log("[$TAG] AI tracker IMU sample (len=${imu.size}): ${imu.take(9).joinToString(",")}")
                            }
                            if (imu != null && prevImu != null && imu.size == prevImu.size) {
                                // RotationSampleBuffer stores Android getQuaternionFromVector output: [w, x, y, z]
                                val focalPx = (kotlin.math.max(w, h) * 0.85f) * aiTrackZoom
                                var dYaw = 0f
                                var dPitch = 0f
                                when {
                                    imu.size == 4 -> {
                                        // Relative rotation in device-local frame: q_delta = conj(prev) * curr
                                        val w1 = prevImu[0]; val x1 = prevImu[1]; val y1 = prevImu[2]; val z1 = prevImu[3]
                                        val w2 = imu[0]; val x2 = imu[1]; val y2 = imu[2]; val z2 = imu[3]
                                        val dxLocal = w1 * x2 - x1 * w2 - y1 * z2 + z1 * y2
                                        val dyLocal = w1 * y2 + x1 * z2 - y1 * w2 - z1 * x2
                                        dPitch = dxLocal * 2.0f
                                        dYaw = dyLocal * 2.0f
                                    }
                                    imu.size >= 9 -> {
                                        dYaw = imu[2] - prevImu[2]
                                        dPitch = imu[5] - prevImu[5]
                                    }
                                    imu.size >= 3 -> {
                                        val dtSec = if (aiLastTs > 0L && ts > aiLastTs) {
                                            ((ts - aiLastTs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.2f)
                                        } else 0.033f
                                        val d0 = imu[0] - prevImu[0]
                                        val d1 = imu[1] - prevImu[1]
                                        if (kotlin.math.abs(d0) < 0.5f && kotlin.math.abs(d1) < 0.5f) {
                                            dPitch = d0
                                            dYaw = d1
                                        } else {
                                            dPitch = imu[0] * dtSec
                                            dYaw = imu[1] * dtSec
                                        }
                                    }
                                }
                                // Pan right (dyLocal < 0) -> target on screen moves left (x decreases)
                                // Tilt up (dxLocal < 0) -> target on screen moves down (y increases)
                                aiTrackX = (aiTrackX + dYaw * focalPx).coerceIn(0f, w.toFloat())
                                aiTrackY = (aiTrackY - dPitch * focalPx).coerceIn(0f, h.toFloat())
                            }
                            aiLastImu = imu?.copyOf()
                            aiLastTs = ts
                            // index 3 is TrackStatus: CompositionStateMachine.g() treats anything other than 3 or 6 as "track failed"
                            floatArrayOf(aiTrackX, aiTrackY, 1.0f, 3.0f)
                        }
                        param.result = result
                    }
                }
            )

            XposedBridge.log("[$TAG] Hooked OplusAICompositionHelper -> offline saliency composition + IMU tracker")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook OplusAICompositionHelper: ${it.message}")
        }
    }

    private fun computeOfflineCompositionJson(buf: HardwareBuffer?): String {
        val w = (buf?.width ?: 1080).coerceAtLeast(64)
        val h = (buf?.height ?: 1440).coerceAtLeast(64)

        // Default subject centroid slightly off-center if HardwareBuffer isn't CPU-readable
        var subjX = 0.52f
        var subjY = 0.46f
        var spread = 0.28f

        if (buf != null && !buf.isClosed) {
            runCatching {
                val hwBmp = Bitmap.wrapHardwareBuffer(buf, null)
                if (hwBmp != null) {
                    val swBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                    hwBmp.recycle()
                    if (swBmp != null) {
                        val gw = 64
                        val gh = (64f * h / w).toInt().coerceIn(36, 96)
                        val small = Bitmap.createScaledBitmap(swBmp, gw, gh, true)
                        swBmp.recycle()

                        val pixels = IntArray(gw * gh)
                        small.getPixels(pixels, 0, gw, 0, 0, gw, gh)
                        small.recycle()

                        val luma = FloatArray(gw * gh)
                        var sumR = 0f
                        var sumG = 0f
                        var sumB = 0f
                        for (idx in pixels.indices) {
                            val c = pixels[idx]
                            val r = ((c shr 16) and 0xFF) / 255f
                            val g = ((c shr 8) and 0xFF) / 255f
                            val b = (c and 0xFF) / 255f
                            luma[idx] = 0.299f * r + 0.587f * g + 0.114f * b
                            sumR += r
                            sumG += g
                            sumB += b
                        }
                        val invN = 1f / pixels.size
                        val avgR = sumR * invN
                        val avgG = sumG * invN
                        val avgB = sumB * invN

                        var totalW = 0f
                        var wx = 0f
                        var wy = 0f
                        var wx2 = 0f
                        var wy2 = 0f
                        for (y in 1 until gh - 1) {
                            val row = y * gw
                            val ny = y.toFloat() / gh
                            for (x in 1 until gw - 1) {
                                val i = row + x
                                val nx = x.toFloat() / gw
                                val gx = kotlin.math.abs(luma[i + 1] - luma[i - 1])
                                val gy = kotlin.math.abs(luma[i + gw] - luma[i - gw])
                                val edge = gx + gy

                                val c = pixels[i]
                                val r = ((c shr 16) and 0xFF) / 255f
                                val g = ((c shr 8) and 0xFF) / 255f
                                val b = (c and 0xFF) / 255f
                                val colorDist = kotlin.math.abs(r - avgR) +
                                    kotlin.math.abs(g - avgG) +
                                    kotlin.math.abs(b - avgB)

                                // Mild center bias so edges/vignette don't dominate
                                val dxC = nx - 0.5f
                                val dyC = ny - 0.5f
                                val centerPrior = (1f - 0.6f * (dxC * dxC + dyC * dyC)).coerceAtLeast(0.4f)
                                val weight = (edge * 1.8f + colorDist * 0.7f) * centerPrior
                                if (weight > 0.12f) {
                                    totalW += weight
                                    wx += nx * weight
                                    wy += ny * weight
                                    wx2 += nx * nx * weight
                                    wy2 += ny * ny * weight
                                }
                            }
                        }
                        if (totalW > 1f) {
                            subjX = (wx / totalW).coerceIn(0.18f, 0.82f)
                            subjY = (wy / totalW).coerceIn(0.18f, 0.82f)
                            val varX = (wx2 / totalW - subjX * subjX).coerceAtLeast(0.01f)
                            val varY = (wy2 / totalW - subjY * subjY).coerceAtLeast(0.01f)
                            spread = kotlin.math.sqrt(varX + varY).coerceIn(0.16f, 0.42f)
                        }
                    }
                }
            }
        }

        // Compute primary Rule-of-Thirds crop around the salient subject
        // Zoom chosen from subject spread (always >= 1.25f and <= 2.4f as required by wb/t)
        val zoom1 = (0.52f / spread).coerceIn(1.35f, 2.25f)
        val cropW1 = (w / zoom1).toInt().coerceIn(w / 3, (w * 0.82f).toInt())
        val cropH1 = (h / zoom1).toInt().coerceIn(h / 3, (h * 0.82f).toInt())

        // Place subject on nearest Rule-of-Thirds intersection (1/3 or 2/3) inside the crop
        val targetThirdX = if (subjX < 0.5f) 0.36f else 0.64f
        val targetThirdY = if (subjY < 0.5f) 0.38f else 0.62f
        val left1 = (subjX * w - targetThirdX * cropW1).toInt().coerceIn(0, (w - cropW1).coerceAtLeast(0))
        val top1 = (subjY * h - targetThirdY * cropH1).toInt().coerceIn(0, (h - cropH1).coerceAtLeast(0))

        // Secondary balanced centered crop at slightly tighter zoom
        val zoom2 = (zoom1 * 1.15f).coerceIn(1.5f, 2.5f)
        val cropW2 = (w / zoom2).toInt().coerceIn(w / 3, (w * 0.80f).toInt())
        val cropH2 = (h / zoom2).toInt().coerceIn(h / 3, (h * 0.80f).toInt())
        val left2 = (subjX * w - 0.5f * cropW2).toInt().coerceIn(0, (w - cropW2).coerceAtLeast(0))
        val top2 = (subjY * h - 0.45f * cropH2).toInt().coerceIn(0, (h - cropH2).coerceAtLeast(0))

        fun cropObj(zoom: Float, l: Int, t: Int, cw: Int, ch: Int, title: String, desc: String): JSONObject {
            return JSONObject().apply {
                put("zoom", zoom.toDouble())
                put("confidenceLevel", 1)
                put("version", "2.0")
                put("srcCrop", JSONArray().apply {
                    put(l)
                    put(t)
                    put(l + cw)
                    put(t + ch)
                })
                put("compositionDesc", JSONObject().apply {
                    put("title", title)
                    put("desc1", desc)
                    put("desc2", "")
                    put("desc3", "")
                })
            }
        }

        val crops = JSONArray().apply {
            put(cropObj(zoom1, left1, top1, cropW1, cropH1, "Rule of Thirds", "Align subject with guide point"))
            put(cropObj(zoom2, left2, top2, cropW2, cropH2, "Balanced Frame", "Center subject cleanly"))
        }
        return JSONObject().apply {
            put("outputNum", crops.length())
            put("crops", crops)
        }.toString()
    }

    private fun hookLutListPersistenceManager(classLoader: ClassLoader, clsName: String?) {
        if (clsName.isNullOrBlank()) return
        runCatching {
            val mgrClass = XposedHelpers.findClass(clsName, classLoader)
            XposedHelpers.findAndHookConstructor(
                mgrClass,
                Context::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val ctx = param.args[0] as? Context ?: return
                        val instance = param.thisObject ?: return
                        val lutDir = File(ctx.applicationContext.filesDir, "customize_lut").apply { mkdirs() }
                        val lutListFile = File(lutDir, "lut_list.json")

                        var dirSet = false
                        var fileSet = false
                        for (f in mgrClass.declaredFields) {
                            if (f.type == File::class.java && !java.lang.reflect.Modifier.isStatic(f.modifiers)) {
                                f.isAccessible = true
                                val cur = f.get(instance) as? File
                                val path = cur?.absolutePath.orEmpty()
                                if (path.endsWith("lut_list.json")) {
                                    f.set(instance, lutListFile)
                                    fileSet = true
                                } else {
                                    f.set(instance, lutDir)
                                    dirSet = true
                                }
                            }
                        }
                        if (dirSet && fileSet) {
                            seedDefaultProVideoLuts(lutDir, lutListFile)
                            XposedBridge.log("[$TAG] Redirected LutListPersistenceManager to ${lutDir.absolutePath}")
                        }
                    }
                }
            )
            XposedBridge.log("[$TAG] Hooked LutListPersistenceManager ($clsName)")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook LutListPersistenceManager: ${it.message}")
        }
    }

    private fun seedDefaultProVideoLuts(lutDir: File, lutListFile: File) {
        if (lutListFile.exists() && lutListFile.length() > 4L) return
        runCatching {
            val presets = listOf(
                Triple("ProVideo_EtherealGlow", floatArrayOf(1.04f, 0.99f, 0.94f), floatArrayOf(1.12f, 1.06f, 0.03f)),
                Triple("ProVideo_CloudyAzure", floatArrayOf(0.92f, 1.00f, 1.10f), floatArrayOf(0.95f, 1.08f, -0.02f)),
                Triple("ProVideo_CloudyAmber", floatArrayOf(1.10f, 1.01f, 0.88f), floatArrayOf(1.08f, 1.10f, 0.01f))
            )
            val arr = JSONArray()
            for ((name, rgbGain, tone) in presets) {
                val cubeFile = File(lutDir, "$name.cube")
                if (!cubeFile.exists()) {
                    writeCubeLut17(cubeFile, name, rgbGain, tone[0], tone[1], tone[2])
                }
                arr.put(JSONObject().apply {
                    put("title", name)
                    put("filePath", cubeFile.absolutePath)
                })
            }
            lutListFile.writeText(arr.toString())
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to seed default Pro Video LUTs: ${it.message}")
        }
    }

    private fun writeCubeLut17(
        outFile: File,
        title: String,
        rgbGain: FloatArray,
        sat: Float,
        contrast: Float,
        lift: Float
    ) {
        val dim = 17
        val sb = StringBuilder(dim * dim * dim * 26)
        sb.append("TITLE \"").append(title).append("\"\n")
        sb.append("LUT_3D_SIZE ").append(dim).append('\n')
        sb.append("DOMAIN_MIN 0.0 0.0 0.0\nDOMAIN_MAX 1.0 1.0 1.0\n")
        val inv = 1f / (dim - 1)
        for (b in 0 until dim) {
            val bf = b * inv
            for (g in 0 until dim) {
                val gf = g * inv
                for (r in 0 until dim) {
                    var rf = r * inv
                    var g1 = gf
                    var b1 = bf
                    // Subtle filmic S-curve + contrast + saturation + tint
                    rf = ((rf - 0.5f) * contrast + 0.5f + lift) * rgbGain[0]
                    g1 = ((g1 - 0.5f) * contrast + 0.5f + lift) * rgbGain[1]
                    b1 = ((b1 - 0.5f) * contrast + 0.5f + lift) * rgbGain[2]
                    val luma = 0.2126f * rf + 0.7152f * g1 + 0.0722f * b1
                    rf = (luma + (rf - luma) * sat).coerceIn(0f, 1f)
                    g1 = (luma + (g1 - luma) * sat).coerceIn(0f, 1f)
                    b1 = (luma + (b1 - luma) * sat).coerceIn(0f, 1f)
                    sb.append(String.format(java.util.Locale.US, "%.6f %.6f %.6f\n", rf, g1, b1))
                }
            }
        }
        outFile.writeText(sb.toString())
    }

    private fun resolveWithCache(lpparam: XC_LoadPackage.LoadPackageParam): ResolvedHooks? {
        val apkPath = lpparam.appInfo?.sourceDir ?: return null
        val apkFile = File(apkPath)
        val fingerprint = "${apkFile.absolutePath}:${apkFile.length()}:${apkFile.lastModified()}"

        val cacheFile = runCatching {
            val dataDir = lpparam.appInfo?.dataDir
            if (!dataDir.isNullOrBlank()) {
                File(File(dataDir, "cache"), "unlock_filter_60fps_dexkit_v2.properties")
            } else null
        }.getOrNull()

        if (cacheFile != null && cacheFile.exists()) {
            runCatching {
                val props = Properties()
                FileInputStream(cacheFile).use { props.load(it) }
                if (props.getProperty("fp") == fingerprint) {
                    val cached = ResolvedHooks(
                        checkVideoFilterReset = props.getProperty("checkReset")?.ifBlank { null },
                        resetFilter = props.getProperty("resetFilter")?.ifBlank { null },
                        onFilterSelected = props.getProperty("onSelected")?.ifBlank { null },
                        onFeatureConflict = props.getProperty("onConflict")?.ifBlank { null },
                        getFeatureValue = props.getProperty("getFeature")?.ifBlank { null },
                        cameraConfigClass = props.getProperty("cameraConfigClass")?.ifBlank { null },
                        lutPersistenceClass = props.getProperty("lutPersistenceClass")?.ifBlank { null },
                        getSupportFunction = props.getProperty("getSupportFunction")?.ifBlank { null }
                    )
                    if (cached.checkVideoFilterReset != null) {
                        XposedBridge.log("[$TAG] Loaded DexKit cache: $cached")
                        return cached
                    }
                }
            }
        }

        val fresh = scanWithDexKit(apkPath) ?: return null
        if (cacheFile != null) {
            runCatching {
                cacheFile.parentFile?.mkdirs()
                val props = Properties().apply {
                    setProperty("fp", fingerprint)
                    setProperty("checkReset", fresh.checkVideoFilterReset.orEmpty())
                    setProperty("resetFilter", fresh.resetFilter.orEmpty())
                    setProperty("onSelected", fresh.onFilterSelected.orEmpty())
                    setProperty("onConflict", fresh.onFeatureConflict.orEmpty())
                    setProperty("getFeature", fresh.getFeatureValue.orEmpty())
                    setProperty("cameraConfigClass", fresh.cameraConfigClass.orEmpty())
                    setProperty("lutPersistenceClass", fresh.lutPersistenceClass.orEmpty())
                    setProperty("getSupportFunction", fresh.getSupportFunction.orEmpty())
                }
                FileOutputStream(cacheFile).use { props.store(it, "UnlockFilter60fpsColorOS DexKit cache") }
            }
        }
        return fresh
    }

    private fun scanWithDexKit(apkPath: String): ResolvedHooks? {
        return runCatching {
            System.loadLibrary("dexkit")
            DexKitBridge.create(apkPath).use { bridge ->
                val cameraConfigMethod = bridge.findMethod {
                    matcher {
                        returnType = "boolean"
                        usingStrings = listOf("com.oplus.3d.lut.support")
                    }
                }.firstOrNull { m ->
                    val params = m.paramTypeNames
                    params.isNotEmpty() && params[0] == "java.lang.String"
                }

                val lutPersistenceMethod = bridge.findMethod {
                    matcher {
                        usingStrings = listOf(
                            "/data/vendor/camera_process/customize_lut/",
                            "lut_list.json"
                        )
                    }
                }.firstOrNull()

                // Pro/Master Video's single getSupportFunction(String) dispatch gating the
                // quality (resolution/fps) chooser and Log recording behind device-capability maps.
                val getSupportFunctionMethod = bridge.findMethod {
                    matcher {
                        returnType = "boolean"
                        paramTypes = listOf("java.lang.String")
                        usingStrings = listOf(
                            MASTER_VIDEO_QUALITY_CHOOSER_KEY,
                            MASTER_VIDEO_LOG_SUPPORT_KEY
                        )
                    }
                }.firstOrNull()

                val checkResetMethod = bridge.findMethod {
                    matcher {
                        returnType = "void"
                        paramCount = 0
                        usingStrings = listOf(
                            VIDEO_SIZE_FEATURE,
                            VIDEO_FPS_FEATURE,
                            VIDEO_SIZE_4K,
                            VIDEO_RETENTION_FILTER
                        )
                    }
                }.firstOrNull() ?: bridge.findMethod {
                    matcher {
                        returnType = "void"
                        paramCount = 0
                        usingStrings = listOf(
                            VIDEO_SIZE_FEATURE,
                            VIDEO_FPS_FEATURE,
                            VIDEO_SIZE_4K
                        )
                    }
                }.firstOrNull { candidate ->
                    candidate.invokes.any { inv ->
                        inv.className == candidate.className &&
                            inv.paramTypeNames == listOf("boolean") &&
                            inv.returnTypeName == "void"
                    }
                }

                if (checkResetMethod == null) {
                    XposedBridge.log("[$TAG] DexKit: checkVideoFilterReset() not found")
                    return ResolvedHooks(
                        checkVideoFilterReset = null,
                        resetFilter = null,
                        onFilterSelected = null,
                        onFeatureConflict = null,
                        getFeatureValue = null,
                        cameraConfigClass = cameraConfigMethod?.className,
                        lutPersistenceClass = lutPersistenceMethod?.className,
                        getSupportFunction = getSupportFunctionMethod?.descriptor
                    )
                }

                val presenterClassName = checkResetMethod.className
                XposedBridge.log("[$TAG] DexKit found FilterPresenter=$presenterClassName, checkReset=${checkResetMethod.descriptor}")

                val invokes = checkResetMethod.invokes
                val getFeatureMethod = invokes.firstOrNull { m ->
                    val params = m.paramTypeNames
                    params.size == 3 &&
                        params[0] == "java.lang.String" &&
                        params[2] == "java.lang.Object" &&
                        m.returnTypeName == "java.lang.Object"
                }

                val resetFilterMethod = invokes.firstOrNull { m ->
                    m.className == presenterClassName &&
                        m.paramTypeNames == listOf("boolean") &&
                        m.returnTypeName == "void"
                }

                val pkgPrefix = presenterClassName.substringBeforeLast('.', "")
                val onSelectedMethod = bridge.findMethod {
                    if (pkgPrefix.isNotEmpty()) searchPackages = listOf(pkgPrefix)
                    matcher {
                        declaredClass = presenterClassName
                        returnType = "void"
                        paramTypes = listOf("int")
                        usingStrings = listOf(
                            VIDEO_FPS_FEATURE,
                            VIDEO_SIZE_4K,
                            VIDEO_RETENTION_FILTER
                        )
                    }
                }.firstOrNull() ?: bridge.findMethod {
                    if (pkgPrefix.isNotEmpty()) searchPackages = listOf(pkgPrefix)
                    matcher {
                        declaredClass = presenterClassName
                        returnType = "void"
                        paramTypes = listOf("int")
                        usingStrings = listOf(
                            VIDEO_FPS_FEATURE,
                            VIDEO_SIZE_4K
                        )
                    }
                }.firstOrNull()

                val onConflictMethod = bridge.findMethod {
                    if (pkgPrefix.isNotEmpty()) searchPackages = listOf(pkgPrefix)
                    matcher {
                        declaredClass = presenterClassName
                        returnType = "void"
                        paramTypes = listOf(FEATURE_KEY_CLASS, "java.lang.Object")
                    }
                }.firstOrNull()

                val resolved = ResolvedHooks(
                    checkVideoFilterReset = checkResetMethod.descriptor,
                    resetFilter = resetFilterMethod?.descriptor,
                    onFilterSelected = onSelectedMethod?.descriptor,
                    onFeatureConflict = onConflictMethod?.descriptor,
                    getFeatureValue = getFeatureMethod?.descriptor,
                    cameraConfigClass = cameraConfigMethod?.className,
                    lutPersistenceClass = lutPersistenceMethod?.className,
                    getSupportFunction = getSupportFunctionMethod?.descriptor
                )
                XposedBridge.log("[$TAG] DexKit resolved: $resolved")
                resolved
            }
        }.onFailure { err ->
            XposedBridge.log("[$TAG] DexKit scan error: ${err.message}")
            XposedBridge.log(err)
        }.getOrNull()
    }

    private fun hookResolvedFilterPresenter(resolved: ResolvedHooks, classLoader: ClassLoader) {
        fun resolveMethod(descriptor: String?): Method? {
            if (descriptor.isNullOrBlank()) return null
            return runCatching {
                DexMethod(descriptor).getMethodInstance(classLoader)
            }.onFailure {
                XposedBridge.log("[$TAG] Failed to reflect $descriptor: ${it.message}")
            }.getOrNull()
        }

        resolveMethod(resolved.checkVideoFilterReset)?.let { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    inResetCheck.set((inResetCheck.get() ?: 0) + 1)
                    inFilterVideoCheck.set((inFilterVideoCheck.get() ?: 0) + 1)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val d1 = (inResetCheck.get() ?: 1) - 1
                    if (d1 <= 0) inResetCheck.remove() else inResetCheck.set(d1)

                    val d2 = (inFilterVideoCheck.get() ?: 1) - 1
                    if (d2 <= 0) inFilterVideoCheck.remove() else inFilterVideoCheck.set(d2)
                }
            })
            XposedBridge.log("[$TAG] Hooked checkVideoFilterReset: ${method.declaringClass.name}.${method.name}()")
        }

        resolveMethod(resolved.resetFilter)?.let { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if ((inResetCheck.get() ?: 0) > 0) {
                        XposedBridge.log("[$TAG] Blocked resetFilter() inside checkVideoFilterReset()")
                        param.result = null
                    }
                }
            })
            XposedBridge.log("[$TAG] Hooked resetFilter: ${method.declaringClass.name}.${method.name}(boolean)")
        }

        resolveMethod(resolved.onFilterSelected)?.let { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    inFilterVideoCheck.set((inFilterVideoCheck.get() ?: 0) + 1)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val d = (inFilterVideoCheck.get() ?: 1) - 1
                    if (d <= 0) inFilterVideoCheck.remove() else inFilterVideoCheck.set(d)
                }
            })
            XposedBridge.log("[$TAG] Hooked onFilterSelected: ${method.declaringClass.name}.${method.name}(int)")
        }

        resolveMethod(resolved.getFeatureValue)?.let { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if ((inFilterVideoCheck.get() ?: 0) <= 0) return
                    when (param.args[0] as? String) {
                        VIDEO_SIZE_FEATURE -> param.result = VIDEO_SIZE_1080P
                        VIDEO_FPS_FEATURE -> param.result = 30
                        VIDEO_AI_ENHANCE_FEATURE -> {
                            if ((inResetCheck.get() ?: 0) > 0) param.result = false
                        }
                    }
                }
            })
            XposedBridge.log("[$TAG] Hooked getFeatureValue: ${method.declaringClass.name}.${method.name}")
        }

        resolveMethod(resolved.onFeatureConflict)?.let { method ->
            val stringFields = collectStringFields(method.declaringClass)
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args[0] ?: return
                    val value = param.args[1] as? Int ?: return
                    if (value != 0) return

                    val keyName = runCatching {
                        XposedHelpers.callMethod(key, "getName") as? String
                    }.getOrNull()
                    if (keyName != FILTER_FEATURE_KEY) return

                    val isCommonVideo = stringFields.any { field ->
                        runCatching { field.get(param.thisObject) as? String }.getOrNull() == MODE_COMMON_VIDEO
                    }
                    if (isCommonVideo) {
                        XposedBridge.log("[$TAG] Blocked automatic conflict reset feature_filter_index=0 in commonVideo")
                        param.result = null
                    }
                }
            })
            XposedBridge.log("[$TAG] Hooked onFeatureConflict: ${method.declaringClass.name}.${method.name}")
        }

        resolveMethod(resolved.getSupportFunction)?.let { method ->
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args.getOrNull(0) as? String ?: return
                    if (key in FORCED_SUPPORT_FUNCTION_KEYS) {
                        param.result = true
                    }
                }
            })
            XposedBridge.log(
                "[$TAG] Hooked getSupportFunction: ${method.declaringClass.name}.${method.name} -> " +
                    "force-enable $FORCED_SUPPORT_FUNCTION_KEYS"
            )
        }
    }

    private fun collectStringFields(cls: Class<*>): List<Field> {
        val result = ArrayList<Field>()
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            for (f in cur.declaredFields) {
                if (f.type == String::class.java) {
                    runCatching {
                        f.isAccessible = true
                        result.add(f)
                    }
                }
            }
            cur = cur.superclass
        }
        return result
    }

    private fun hookProtobufFeatureTable(classLoader: ClassLoader) {
        val hookCallback = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val result = param.result ?: return
                runCatching {
                    val patched = patchFeatureTable(result, classLoader)
                    if (patched != null) {
                        param.result = patched
                    }
                }.onFailure { err ->
                    XposedBridge.log("[$TAG] Failed to patch FeatureTable: ${err.message}")
                    XposedBridge.log(err)
                }
            }
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                FEATURE_TABLE_CLASS,
                classLoader,
                "parseFrom",
                ByteArray::class.java,
                hookCallback
            )
            XposedBridge.log("[$TAG] Hooked FeatureTable.parseFrom(byte[])")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook parseFrom(byte[]): ${it.message}")
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                FEATURE_TABLE_CLASS,
                classLoader,
                "parseFrom",
                InputStream::class.java,
                hookCallback
            )
            XposedBridge.log("[$TAG] Hooked FeatureTable.parseFrom(InputStream)")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook parseFrom(InputStream): ${it.message}")
        }
    }

    private fun patchFeatureTable(featureTable: Any, classLoader: ClassLoader): Any? {
        val tableBuilder = XposedHelpers.callMethod(featureTable, "toBuilder") ?: return null
        val strPool = StrPoolHelper(tableBuilder)

        val cameraFeatureTableBuilder =
            XposedHelpers.callMethod(tableBuilder, "getCameraFeatureTableBuilder") ?: return null

        @Suppress("UNCHECKED_CAST")
        val modeTables = XposedHelpers.callMethod(
            cameraFeatureTableBuilder,
            "getMutableModeFeatureTables"
        ) as? MutableMap<String, Any> ?: return null

        val videoModified = patchVideoModeFilters(modeTables, strPool, classLoader)
        val photoModified = patchPhotoModeAiComposition(modeTables, strPool, classLoader)
        val masterModified = patchMasterVideoLogLut(modeTables, strPool, classLoader)

        if (!videoModified && !photoModified && !masterModified) return null
        return XposedHelpers.callMethod(tableBuilder, "build")
    }

    private fun patchVideoModeFilters(
        modeTables: MutableMap<String, Any>,
        strPool: StrPoolHelper,
        classLoader: ClassLoader
    ): Boolean {
        val videoModeTable = modeTables[MODE_VIDEO] ?: return false
        val videoModeBuilder = XposedHelpers.callMethod(videoModeTable, "toBuilder") ?: return false

        @Suppress("UNCHECKED_CAST")
        val cameraTypeTables = XposedHelpers.callMethod(
            videoModeBuilder,
            "getMutableCameraTypeFeatureTables"
        ) as? MutableMap<Int, Any> ?: return false

        val standardCameraIndices = STANDARD_CAMERAS.map { strPool.getOrAdd(it) }.toSet()
        val strippedFromKeys = LinkedHashSet<String>()
        var anyModified = false

        for (camIdx in cameraTypeTables.keys.toList()) {
            val camTable = cameraTypeTables[camIdx] ?: continue
            val camBuilder = XposedHelpers.callMethod(camTable, "toBuilder") ?: continue
            val count = XposedHelpers.callMethod(camBuilder, "getFeatureListCount") as Int

            var camModified = false
            var foundFilterFeature = false

            for (i in 0 until count) {
                val feat = XposedHelpers.callMethod(camBuilder, "getFeatureList", i) ?: continue
                val nameIdx = XposedHelpers.callMethod(feat, "getFeatureNameIndex") as Int
                val keyIdx = XposedHelpers.callMethod(feat, "getFeatureKeyNameIndex") as Int
                val name = strPool.get(nameIdx)
                val key = strPool.get(keyIdx)

                if (name == FILTER_FEATURE_NAME && key == FILTER_FEATURE_KEY) {
                    foundFilterFeature = true
                    val featBuilder = XposedHelpers.callMethod(feat, "toBuilder")
                    XposedHelpers.callMethod(
                        featBuilder,
                        "setFeatureValueRangeIndex",
                        strPool.getOrAdd(FILTER_VALUE_RANGE)
                    )
                    XposedHelpers.callMethod(
                        featBuilder,
                        "setFeatureDefaultValueIndex",
                        strPool.getOrAdd(FILTER_DEFAULT_VALUE)
                    )
                    XposedHelpers.callMethod(featBuilder, "clearConflictMap")
                    XposedHelpers.callMethod(featBuilder, "setGroupConflict", false)

                    XposedHelpers.callMethod(
                        camBuilder,
                        "setFeatureList",
                        i,
                        XposedHelpers.callMethod(featBuilder, "build")
                    )
                    camModified = true
                } else if (key !in KEEP_CONFLICT_KEYS) {
                    val stripped = stripFilterConflict(feat, strPool)
                    if (stripped != null) {
                        XposedHelpers.callMethod(camBuilder, "setFeatureList", i, stripped)
                        strippedFromKeys.add(key)
                        camModified = true
                    }
                }
            }

            if (!foundFilterFeature && camIdx in standardCameraIndices) {
                val newFeature = buildFeature(
                    strPool = strPool,
                    classLoader = classLoader,
                    name = FILTER_FEATURE_NAME,
                    key = FILTER_FEATURE_KEY,
                    range = FILTER_VALUE_RANGE,
                    defaultVal = FILTER_DEFAULT_VALUE,
                    entryType = FILTER_ENTRY_TYPE,
                    valueType = FILTER_VALUE_TYPE
                )
                if (newFeature != null) {
                    XposedHelpers.callMethod(camBuilder, "addFeatureList", newFeature)
                    camModified = true
                }
            }

            if (camModified) {
                cameraTypeTables[camIdx] = XposedHelpers.callMethod(camBuilder, "build")
                anyModified = true
            }
        }

        if (anyModified) {
            modeTables[MODE_VIDEO] = XposedHelpers.callMethod(videoModeBuilder, "build")
            XposedBridge.log("[$TAG] Patched video_mode filter conflicts; stripped reverse conflicts from: $strippedFromKeys")
        }
        return anyModified
    }

    private fun patchPhotoModeAiComposition(
        modeTables: MutableMap<String, Any>,
        strPool: StrPoolHelper,
        classLoader: ClassLoader
    ): Boolean {
        if (XposedHelpers.findClassIfExists(AI_COMPOSITION_HELPER_CLASS, classLoader) == null) {
            return false
        }
        val photoModeTable = modeTables[MODE_PHOTO] ?: return false
        val photoModeBuilder = XposedHelpers.callMethod(photoModeTable, "toBuilder") ?: return false

        @Suppress("UNCHECKED_CAST")
        val cameraTypeTables = XposedHelpers.callMethod(
            photoModeBuilder,
            "getMutableCameraTypeFeatureTables"
        ) as? MutableMap<Int, Any> ?: return false

        var anyModified = false
        for (camName in REAR_CAMERAS) {
            val camIdx = strPool.getOrAdd(camName)
            val camTable = cameraTypeTables[camIdx] ?: continue
            val camBuilder = XposedHelpers.callMethod(camTable, "toBuilder") ?: continue
            val count = XposedHelpers.callMethod(camBuilder, "getFeatureListCount") as Int

            var exists = false
            for (i in 0 until count) {
                val feat = XposedHelpers.callMethod(camBuilder, "getFeatureList", i) ?: continue
                val name = strPool.get(XposedHelpers.callMethod(feat, "getFeatureNameIndex") as Int)
                val key = strPool.get(XposedHelpers.callMethod(feat, "getFeatureKeyNameIndex") as Int)
                if (name == AI_COMPOSITION_FEATURE && key == AI_COMPOSITION_KEY) {
                    exists = true
                    break
                }
            }

            if (!exists) {
                val newFeature = buildFeature(
                    strPool = strPool,
                    classLoader = classLoader,
                    name = AI_COMPOSITION_FEATURE,
                    key = AI_COMPOSITION_KEY,
                    range = "[on,off]",
                    defaultVal = "0",
                    entryType = FILTER_ENTRY_TYPE,
                    valueType = "string"
                )
                if (newFeature != null) {
                    XposedHelpers.callMethod(camBuilder, "addFeatureList", newFeature)
                    cameraTypeTables[camIdx] = XposedHelpers.callMethod(camBuilder, "build")
                    anyModified = true
                }
            }
        }

        if (anyModified) {
            modeTables[MODE_PHOTO] = XposedHelpers.callMethod(photoModeBuilder, "build")
            XposedBridge.log("[$TAG] Added offline AI Composition (key_ai_composition) to photo_mode")
        }
        return anyModified
    }

    private fun patchMasterVideoLogLut(
        modeTables: MutableMap<String, Any>,
        strPool: StrPoolHelper,
        classLoader: ClassLoader
    ): Boolean {
        val masterTable = modeTables[MODE_MASTER_VIDEO] ?: return false
        val masterBuilder = XposedHelpers.callMethod(masterTable, "toBuilder") ?: return false

        @Suppress("UNCHECKED_CAST")
        val cameraTypeTables = XposedHelpers.callMethod(
            masterBuilder,
            "getMutableCameraTypeFeatureTables"
        ) as? MutableMap<Int, Any> ?: return false

        var anyModified = false
        for (camName in STANDARD_CAMERAS) {
            val camIdx = strPool.getOrAdd(camName)
            val camTable = cameraTypeTables[camIdx] ?: continue
            val camBuilder = XposedHelpers.callMethod(camTable, "toBuilder") ?: continue
            val count = XposedHelpers.callMethod(camBuilder, "getFeatureListCount") as Int

            var exists = false
            for (i in 0 until count) {
                val feat = XposedHelpers.callMethod(camBuilder, "getFeatureList", i) ?: continue
                val name = strPool.get(XposedHelpers.callMethod(feat, "getFeatureNameIndex") as Int)
                val key = strPool.get(XposedHelpers.callMethod(feat, "getFeatureKeyNameIndex") as Int)
                if (name == LOG_VIDEO_FEATURE && key == LOG_VIDEO_KEY) {
                    exists = true
                    break
                }
            }

            if (!exists) {
                val newFeature = buildFeature(
                    strPool = strPool,
                    classLoader = classLoader,
                    name = LOG_VIDEO_FEATURE,
                    key = LOG_VIDEO_KEY,
                    range = "[on,off]",
                    defaultVal = "0",
                    entryType = FILTER_ENTRY_TYPE,
                    valueType = "string"
                )
                if (newFeature != null) {
                    XposedHelpers.callMethod(camBuilder, "addFeatureList", newFeature)
                    cameraTypeTables[camIdx] = XposedHelpers.callMethod(camBuilder, "build")
                    anyModified = true
                }
            }
        }

        if (anyModified) {
            modeTables[MODE_MASTER_VIDEO] = XposedHelpers.callMethod(masterBuilder, "build")
            XposedBridge.log("[$TAG] Added Log Video & LUT (pref_log_video_key) to master_video_mode")
        }
        return anyModified
    }

    private fun stripFilterConflict(feature: Any, strPool: StrPoolHelper): Any? {
        val featBuilder = XposedHelpers.callMethod(feature, "toBuilder") ?: return null
        @Suppress("UNCHECKED_CAST")
        val conflictMap = XposedHelpers.callMethod(
            featBuilder,
            "getMutableConflictMap"
        ) as? MutableMap<Int, Any> ?: return null

        var changed = false
        for (entryKey in conflictMap.keys.toList()) {
            val conflictList = conflictMap[entryKey] ?: continue
            val cfCount =
                XposedHelpers.callMethod(conflictList, "getConflictFeaturesCount") as Int
            if (cfCount <= 0) continue

            val kept = ArrayList<Any>(cfCount)
            var removedAny = false
            for (j in 0 until cfCount) {
                val cf = XposedHelpers.callMethod(conflictList, "getConflictFeatures", j) ?: continue
                val cfNameIdx = XposedHelpers.callMethod(cf, "getFeatureNameIndex") as Int
                val cfName = strPool.get(cfNameIdx)
                if (cfName == FILTER_FEATURE_KEY || cfName == FILTER_FEATURE_NAME) {
                    removedAny = true
                } else {
                    kept.add(cf)
                }
            }

            if (removedAny) {
                val listBuilder = XposedHelpers.callMethod(conflictList, "toBuilder")
                XposedHelpers.callMethod(listBuilder, "clearConflictFeatures")
                for (cf in kept) {
                    XposedHelpers.callMethod(listBuilder, "addConflictFeatures", cf)
                }
                conflictMap[entryKey] = XposedHelpers.callMethod(listBuilder, "build")
                changed = true
            }
        }

        return if (changed) XposedHelpers.callMethod(featBuilder, "build") else null
    }

    private fun buildFeature(
        strPool: StrPoolHelper,
        classLoader: ClassLoader,
        name: String,
        key: String,
        range: String,
        defaultVal: String,
        entryType: String,
        valueType: String
    ): Any? {
        return runCatching {
            val featureClass = XposedHelpers.findClass(FEATURE_CLASS, classLoader)
            val builder = XposedHelpers.callStaticMethod(featureClass, "newBuilder")
            XposedHelpers.callMethod(builder, "setFeatureNameIndex", strPool.getOrAdd(name))
            XposedHelpers.callMethod(builder, "setFeatureKeyNameIndex", strPool.getOrAdd(key))
            XposedHelpers.callMethod(builder, "setFeatureValueRangeIndex", strPool.getOrAdd(range))
            XposedHelpers.callMethod(builder, "setFeatureDefaultValueIndex", strPool.getOrAdd(defaultVal))
            XposedHelpers.callMethod(builder, "setEntryTypeIndex", strPool.getOrAdd(entryType))
            XposedHelpers.callMethod(builder, "setFeatureValueTypeIndex", strPool.getOrAdd(valueType))
            XposedHelpers.callMethod(builder, "setGroupConflict", false)
            XposedHelpers.callMethod(builder, "build")
        }.getOrNull()
    }

    private class StrPoolHelper(private val tableBuilder: Any) {
        private val indexMap = HashMap<String, Int>()
        private val listCache = ArrayList<String>()

        init {
            @Suppress("UNCHECKED_CAST")
            val pool = XposedHelpers.callMethod(tableBuilder, "getStrPoolList") as List<String>
            pool.forEachIndexed { idx, value ->
                listCache.add(value)
                indexMap.putIfAbsent(value, idx)
            }
        }

        fun get(index: Int): String = listCache.getOrElse(index) { "" }

        fun getOrAdd(value: String): Int {
            indexMap[value]?.let { return it }
            XposedHelpers.callMethod(tableBuilder, "addStrPool", value)
            val newIndex = (XposedHelpers.callMethod(tableBuilder, "getStrPoolCount") as Int) - 1
            while (listCache.size <= newIndex) {
                listCache.add("")
            }
            listCache[newIndex] = value
            indexMap[value] = newIndex
            return newIndex
        }
    }
}
