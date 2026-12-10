package com.dhphuc.unlockfilter60fps

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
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

        private const val MODE_VIDEO = "video_mode"
        private const val MODE_COMMON_VIDEO = "commonVideo"
        private const val FILTER_FEATURE_NAME = "com.oplus.camera.feature.filter"
        private const val FILTER_FEATURE_KEY = "feature_filter_index"
        private const val FILTER_VALUE_RANGE = "[0~100]"
        private const val FILTER_DEFAULT_VALUE = "0"
        private const val FILTER_ENTRY_TYPE =
            "main_menu,other_app,video_other_app,quick_launch,watch,gimbal"
        private const val FILTER_VALUE_TYPE = "int"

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

        private val inResetCheck = ThreadLocal<Int>()
        private val inFilterVideoCheck = ThreadLocal<Int>()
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
        hookProtobufFeatureTable(classLoader)

        val resolved = resolveWithCache(lpparam)
        if (resolved != null) {
            hookResolvedFilterPresenter(resolved, classLoader)
        } else {
            XposedBridge.log("[$TAG] DexKit failed to resolve FilterPresenter hooks")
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
                // 1. Find checkVideoFilterReset(): void () using video_size, video.fps, 4kuhd, retention strings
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

                // 2. From checkVideoFilterReset()'s invoked methods, find:
                //    - getFeatureValue(String, *, Object): Object
                //    - resetFilter(boolean): void on FilterPresenter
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

                // 3. Find onFilterSelected(int): void on FilterPresenter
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

                // 4. Find onFeatureConflict(FeatureKey, Object): void on FilterPresenter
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

        // 1. Hook checkVideoFilterReset()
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

        // 2. Safeguard: block resetFilter(boolean) while inside checkVideoFilterReset()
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

        // 3. Hook onFilterSelected(int) for immediate preview refresh at 60fps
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

        // 4. Hook getFeatureValue(String, *, Object) to spoof 1080p/30fps strictly inside checkReset/onSelected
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

        // 5. Hook onFeatureConflict(FeatureKey, Object) to block automatic feature_filter_index -> 0 reset in commonVideo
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

        val videoModeTable = modeTables[MODE_VIDEO] ?: return null
        val videoModeBuilder = XposedHelpers.callMethod(videoModeTable, "toBuilder") ?: return null

        @Suppress("UNCHECKED_CAST")
        val cameraTypeTables = XposedHelpers.callMethod(
            videoModeBuilder,
            "getMutableCameraTypeFeatureTables"
        ) as? MutableMap<Int, Any> ?: return null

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
                val newFeature = buildFilterFeature(strPool, classLoader)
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

        if (!anyModified) return null

        modeTables[MODE_VIDEO] = XposedHelpers.callMethod(videoModeBuilder, "build")
        XposedBridge.log("[$TAG] Patched video_mode filter conflicts; stripped reverse conflicts from: $strippedFromKeys")
        return XposedHelpers.callMethod(tableBuilder, "build")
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

    private fun buildFilterFeature(strPool: StrPoolHelper, classLoader: ClassLoader): Any? {
        return runCatching {
            val featureClass = XposedHelpers.findClass(FEATURE_CLASS, classLoader)
            val builder = XposedHelpers.callStaticMethod(featureClass, "newBuilder")
            XposedHelpers.callMethod(builder, "setFeatureNameIndex", strPool.getOrAdd(FILTER_FEATURE_NAME))
            XposedHelpers.callMethod(builder, "setFeatureKeyNameIndex", strPool.getOrAdd(FILTER_FEATURE_KEY))
            XposedHelpers.callMethod(builder, "setFeatureValueRangeIndex", strPool.getOrAdd(FILTER_VALUE_RANGE))
            XposedHelpers.callMethod(builder, "setFeatureDefaultValueIndex", strPool.getOrAdd(FILTER_DEFAULT_VALUE))
            XposedHelpers.callMethod(builder, "setEntryTypeIndex", strPool.getOrAdd(FILTER_ENTRY_TYPE))
            XposedHelpers.callMethod(builder, "setFeatureValueTypeIndex", strPool.getOrAdd(FILTER_VALUE_TYPE))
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
