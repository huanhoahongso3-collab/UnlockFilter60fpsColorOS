package com.dhphuc.unlockfilter60fps

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.InputStream
import java.lang.reflect.Method

class MainHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "UnlockFilter60fpsColorOS"
        private const val TARGET_PKG = "com.oplus.camera"
        private const val FEATURE_TABLE_CLASS =
            "com.oplus.ocs.camera.configure.ProtobufFeatureConfig\$FeatureTable"
        private const val FEATURE_CLASS =
            "com.oplus.ocs.camera.configure.ProtobufFeatureConfig\$Feature"

        private const val MODE_VIDEO = "video_mode"
        private const val FILTER_FEATURE_NAME = "com.oplus.camera.feature.filter"
        private const val FILTER_FEATURE_KEY = "feature_filter_index"
        private const val FILTER_VALUE_RANGE = "[0~100]"
        private const val FILTER_DEFAULT_VALUE = "0"
        private const val FILTER_ENTRY_TYPE =
            "main_menu,other_app,video_other_app,quick_launch,watch,gimbal"
        private const val FILTER_VALUE_TYPE = "int"

        private const val VIDEO_SIZE_FEATURE = "com.oplus.camera.feature.video_size"
        private const val VIDEO_FPS_FEATURE = "com.oplus.configure.video.fps"
        private const val VIDEO_SIZE_1080P = "video_size_1080p"

        // OplusCamera FilterPresenter (rg.v -> wc.u)
        private const val FILTER_PRESENTER_CLASS = "rg.v"
        private const val METHOD_CHECK_VIDEO_FILTER_RESET = "L4"
        private const val METHOD_ON_FILTER_SELECTED = "s4"
        private const val METHOD_GET_FEATURE_VALUE = "j1"

        private val REVERSE_CONFLICT_KEYS = setOf(
            "pref_video_fps_key",
            "pref_video_size_key"
        )

        private val STANDARD_CAMERAS = listOf(
            "rear_main",
            "rear_tele",
            "rear_sat",
            "rear_wide",
            "front_main"
        )

        // Thread-local guard: only spoof video size/fps while inside FilterPresenter.L4() / s4(int)
        private val inFilterVideoCheck = ThreadLocal<Int>()
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PKG) return

        val classLoader = lpparam.classLoader
        hookProtobufFeatureTable(classLoader)
        hookFilterPresenter(classLoader)
    }

    private fun hookFilterPresenter(classLoader: ClassLoader) {
        val presenterClass = runCatching {
            XposedHelpers.findClass(FILTER_PRESENTER_CLASS, classLoader)
        }.onFailure {
            XposedBridge.log("[$TAG] FilterPresenter ($FILTER_PRESENTER_CLASS) not found: ${it.message}")
        }.getOrNull() ?: return

        val guardHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val depth = inFilterVideoCheck.get() ?: 0
                inFilterVideoCheck.set(depth + 1)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val depth = (inFilterVideoCheck.get() ?: 1) - 1
                if (depth <= 0) {
                    inFilterVideoCheck.remove()
                } else {
                    inFilterVideoCheck.set(depth)
                }
            }
        }

        // 1. Hook L4() — prevents FilterPresenter from resetting video filter to 0 when returning to Video mode at 60fps/4K
        runCatching {
            XposedHelpers.findAndHookMethod(
                presenterClass,
                METHOD_CHECK_VIDEO_FILTER_RESET,
                guardHook
            )
            XposedBridge.log("[$TAG] Hooked $FILTER_PRESENTER_CLASS.$METHOD_CHECK_VIDEO_FILTER_RESET()")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook $METHOD_CHECK_VIDEO_FILTER_RESET(): ${it.message}")
        }

        // 2. Hook s4(int) — allows immediate preview filter update at 60fps when selecting a filter
        runCatching {
            XposedHelpers.findAndHookMethod(
                presenterClass,
                METHOD_ON_FILTER_SELECTED,
                Int::class.javaPrimitiveType,
                guardHook
            )
            XposedBridge.log("[$TAG] Hooked $FILTER_PRESENTER_CLASS.$METHOD_ON_FILTER_SELECTED(int)")
        }.onFailure {
            XposedBridge.log("[$TAG] Failed to hook $METHOD_ON_FILTER_SELECTED(int): ${it.message}")
        }

        // 3. Hook j1(String, ue$b, Object) on presenterClass hierarchy to return 1080p/30fps ONLY while inside L4()/s4()
        val getFeatureMethod = findMethodInHierarchy(presenterClass, METHOD_GET_FEATURE_VALUE) { m ->
            val p = m.parameterTypes
            p.size == 3 && p[0] == String::class.java && p[2] == Any::class.java
        }

        if (getFeatureMethod != null) {
            XposedBridge.hookMethod(getFeatureMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val depth = inFilterVideoCheck.get() ?: 0
                    if (depth <= 0) return

                    when (param.args[0] as? String) {
                        VIDEO_SIZE_FEATURE -> {
                            param.result = VIDEO_SIZE_1080P
                        }
                        VIDEO_FPS_FEATURE -> {
                            param.result = 30
                        }
                    }
                }
            })
            XposedBridge.log(
                "[$TAG] Hooked ${getFeatureMethod.declaringClass.name}.${getFeatureMethod.name}(String, *, Object)"
            )
        } else {
            XposedBridge.log("[$TAG] Could not find $METHOD_GET_FEATURE_VALUE(String, *, Object) in $FILTER_PRESENTER_CLASS hierarchy")
        }
    }

    private fun findMethodInHierarchy(
        startClass: Class<*>,
        name: String,
        predicate: (Method) -> Boolean
    ): Method? {
        var cur: Class<*>? = startClass
        while (cur != null && cur != Any::class.java) {
            for (m in cur.declaredMethods) {
                if (m.name == name && predicate(m)) {
                    return m
                }
            }
            cur = cur.superclass
        }
        return null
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
                } else if (key in REVERSE_CONFLICT_KEYS) {
                    val stripped = stripFilterConflict(feat, strPool)
                    if (stripped != null) {
                        XposedHelpers.callMethod(camBuilder, "setFeatureList", i, stripped)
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
        XposedBridge.log("[$TAG] Successfully patched video_mode filter conflicts")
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
                if (strPool.get(cfNameIdx) == FILTER_FEATURE_KEY) {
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
