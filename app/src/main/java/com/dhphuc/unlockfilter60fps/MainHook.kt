package com.dhphuc.unlockfilter60fps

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

        private const val MODE_VIDEO = "video_mode"
        private const val MODE_PHOTO = "photo_mode"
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
            // Color Palette / LUT Color
            VendorTagOverride("com.oplus.feature.color.palette.support", "Byte", "1", "1"),
            VendorTagOverride("com.oplus.palette.capture.enable", "Byte", "1", "1"),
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
            "com.oplus.palette.capture.enable" to true,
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
        val getFeatureValue: String?
    )

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PKG) return

        val classLoader = lpparam.classLoader
        hookOplusCameraConfig(classLoader)
        hookCameraConfigBoolean(classLoader)
        hookPaletteSeekbarColors(classLoader)
        hookCombineLutHelper(classLoader)
        hookProtobufFeatureTable(classLoader)

        val resolved = resolveWithCache(lpparam)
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

    private fun hookCameraConfigBoolean(classLoader: ClassLoader) {
        runCatching {
            val configClass = XposedHelpers.findClass(CAMERA_CONFIG_CLASS, classLoader)
            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args.firstOrNull() as? String ?: return
                    BOOLEAN_CONFIG_OVERRIDES[key]?.let { override ->
                        param.result = override
                    }
                }
            }
            var count = 0
            for (m in configClass.declaredMethods) {
                val params = m.parameterTypes
                if (m.returnType == Boolean::class.javaPrimitiveType &&
                    params.isNotEmpty() &&
                    params[0] == String::class.java &&
                    java.lang.reflect.Modifier.isStatic(m.modifiers)
                ) {
                    XposedBridge.hookMethod(m, hook)
                    count++
                }
            }
            XposedBridge.log("[$TAG] Hooked $count CameraConfig boolean methods (incl. d(String, boolean, boolean))")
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

    private fun resolveWithCache(lpparam: XC_LoadPackage.LoadPackageParam): ResolvedHooks? {
        val apkPath = lpparam.appInfo?.sourceDir ?: return null
        val apkFile = File(apkPath)
        val fingerprint = "${apkFile.absolutePath}:${apkFile.length()}:${apkFile.lastModified()}"

        val cacheFile = runCatching {
            val dataDir = lpparam.appInfo?.dataDir
            if (!dataDir.isNullOrBlank()) {
                File(File(dataDir, "cache"), "unlock_filter_60fps_dexkit_v1.properties")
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
                        getFeatureValue = props.getProperty("getFeature")?.ifBlank { null }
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
                }.firstOrNull()

                if (checkResetMethod == null) {
                    XposedBridge.log("[$TAG] DexKit: checkVideoFilterReset() not found")
                    return null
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

                val onSelectedMethod = bridge.findMethod {
                    searchPackages = listOf(presenterClassName.substringBeforeLast('.', ""))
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
                }.firstOrNull()

                val onConflictMethod = bridge.findMethod {
                    searchPackages = listOf(presenterClassName.substringBeforeLast('.', ""))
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
                    getFeatureValue = getFeatureMethod?.descriptor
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

        if (!videoModified && !photoModified) return null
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
