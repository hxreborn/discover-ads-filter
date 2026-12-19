package eu.hxreborn.discoveradsfilter.discovery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.MethodData
import java.util.Locale

object DexKitResolver {
    private const val AD_METADATA_EXTENSION_FIELD_NUMBER = 393053250L
    private const val MAX_CARD_PROCESSOR_METHODS = 120
    private const val CLINIT = "<clinit>"
    private const val TYPE_STRING = "java.lang.String"
    private const val TYPE_URI = "android.net.Uri"
    private const val CUSTOM_TAB_SHARE_LINK_SOURCE = "share-sdl-aga-3p"
    private const val NO_VISIBLE_CONTENT_LOG = "No visible content when scrolling down."
    private const val ANCHORED_WINDOW_TO_STRING = "AnchoredRangeRequest(size="
    private val CUSTOM_TAB_SHARE_PARAMS =
        listOf(
            listOf(TYPE_URI, TYPE_STRING, "android.content.IntentSender"),
            listOf(TYPE_URI, TYPE_URI, TYPE_STRING, "android.content.IntentSender"),
        )
    private val RUNTIME_PACKAGES = listOf("java.", "kotlin.", "android.")
    private val NON_PROTO_RETURNS = setOf("void", "java.lang.Object")

    private val nativeLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("dexkit") }.isSuccess
    }

    @Suppress("kotlin:S6310")
    suspend fun resolveAll(
        agsaApkPath: String,
        onStep: ((name: String, value: String?) -> Unit)? = null,
    ): ResolvedTargets =
        withContext(Dispatchers.IO) {
            if (!nativeLoaded) {
                return@withContext ResolvedTargets.Missing("libdexkit.so failed to load")
            }
            runCatching {
                DexKitBridge.create(agsaApkPath).use { bridge ->
                    resolve(bridge, onStep)
                }
            }.getOrElse { t ->
                ResolvedTargets.Missing("DexKit threw ${t.javaClass.simpleName}: ${t.message}")
            }
        }

    private fun resolve(
        bridge: DexKitBridge,
        onStep: ((name: String, value: String?) -> Unit)?,
    ): ResolvedTargets {
        val adMetaClass =
            findAdMetadataClass(bridge) ?: return ResolvedTargets.Missing(diagnostic(bridge))
        val adMetaName = adMetaClass.name
        onStep?.invoke("Ad metadata", adMetaName)

        val feedCardClass =
            findFeedCardClass(bridge, adMetaName) ?: return ResolvedTargets.Missing(
                "found ad-metadata class $adMetaName but no feed-card class referencing it",
            )
        val feedCardName = feedCardClass.name
        onStep?.invoke("Feed card", feedCardName)

        val adFlagField = findAdFlagField(adMetaClass)
        onStep?.invoke("Ad flag", adFlagField)

        val adLabelField = findAdLabelField(adMetaClass)
        onStep?.invoke("Ad label", adLabelField)

        val adMetaField = findAdMetadataField(feedCardClass, adMetaName)
        onStep?.invoke("Ad metadata ref", adMetaField)

        if (adFlagField == null && adLabelField == null) {
            return ResolvedTargets.Missing(
                "found classes ($adMetaName, $feedCardName) but no ad flag/label fields",
            )
        }
        if (adMetaField == null) {
            return ResolvedTargets.Missing(
                "found classes but no field of type $adMetaName on $feedCardName",
            )
        }

        val processors = findCardProcessorMethods(bridge, feedCardName, adMetaName, adMetaField)
        val processorValue = processors.takeIf { it.isNotEmpty() }?.let { "${it.size} methods" }
        onStep?.invoke("Card processors", processorValue)

        val streamRenderableListMethod = findStreamRenderableListMethod(bridge)
        val streamValue =
            streamRenderableListMethod?.let {
                "${it.className.substringAfterLast('.')}.${it.methodName}()"
            }
        onStep?.invoke("Stream list", streamValue)

        val shareIntentMethod = findShareIntentMethod(bridge)
        val shareValue =
            shareIntentMethod?.let {
                "${it.className.substringAfterLast('.')}.${it.methodName}()"
            }
        onStep?.invoke("Share intent", shareValue)

        val customTabShare = findCustomTabShareMethod(bridge)
        val customTabShortLinkField = customTabShare?.let(::findShortLinkSwitchField)
        val customTabShareMethod = customTabShare?.takeIf { customTabShortLinkField != null }
        val customTabShareCallers =
            customTabShareMethod?.let { findCallers(bridge, it) }.orEmpty()
        onStep?.invoke(
            "Web page share",
            customTabShareMethod?.let {
                "${it.declaredClassName.substringAfterLast(
                    '.',
                )}.${it.name}() $customTabShortLinkField"
            },
        )

        val refreshProgressMethod = runCatching { findRefreshProgressMethod(bridge) }.getOrNull()
        onStep?.invoke("Refresh indicator", refreshProgressMethod?.toString())

        val feedWindow = runCatching { findFeedWindow(bridge) }.getOrNull()
        onStep?.invoke("Feed window", feedWindow?.toString())

        if (processors.isEmpty()) {
            return ResolvedTargets.Missing(
                "found proto classes and fields but no card-processor methods reading $adMetaField",
            )
        }

        return ResolvedTargets.Resolved(
            adMetadataClass = adMetaName,
            feedCardClass = feedCardName,
            adFlagFieldName = adFlagField,
            adLabelFieldName = adLabelField,
            adMetadataFieldName = adMetaField,
            cardProcessorMethods = processors,
            streamRenderableListMethod = streamRenderableListMethod,
            shareIntentMethod = shareIntentMethod,
            customTabShareMethod = customTabShareMethod?.let(::toMethodRef),
            customTabShortLinkFieldName = customTabShortLinkField,
            customTabShareCallers = customTabShareCallers,
            refreshProgressMethod = refreshProgressMethod,
            feedWindow = feedWindow,
        )
    }

    private fun findAdMetadataClass(bridge: DexKitBridge): ClassData? {
        val candidates =
            runCatching {
                bridge.findClass {
                    matcher {
                        methods {
                            add {
                                name(CLINIT)
                                usingNumbers(AD_METADATA_EXTENSION_FIELD_NUMBER)
                            }
                        }
                    }
                }
            }.getOrDefault(emptyList())

        return candidates
            .mapNotNull { candidate ->
                val fields = runCatching { candidate.fields }.getOrDefault(emptyList())
                val nonStatic = fields.filterNot { it.isStatic }
                if (nonStatic.none { it.typeName == TYPE_STRING } ||
                    nonStatic.none { it.typeName == "boolean" } ||
                    nonStatic.none { it.typeName == "long" }
                ) {
                    return@mapNotNull null
                }
                val score =
                    scoreCandidate(
                        scoreIf(nonStatic.any { it.typeName == TYPE_STRING }, 35),
                        scoreIf(nonStatic.any { it.typeName == "boolean" }, 30),
                        scoreIf(nonStatic.any { it.typeName == "long" }, 20),
                        scoreIf(nonStatic.size in 3..12, 10),
                    )
                ScoredClass(candidate, score)
            }.maxByOrNull(ScoredClass::score)
            ?.data
    }

    private fun findFeedCardClass(
        bridge: DexKitBridge,
        adMetaName: String,
    ): ClassData? {
        val candidates =
            runCatching {
                bridge.findClass {
                    matcher {
                        fields {
                            add { type(adMetaName) }
                        }
                    }
                }
            }.getOrDefault(emptyList())

        return candidates
            .mapNotNull { candidate ->
                val fields = runCatching { candidate.fields }.getOrDefault(emptyList())
                val nonStatic = fields.filterNot { it.isStatic }
                val stringCount = nonStatic.count { it.typeName == TYPE_STRING }
                if (stringCount < 5) {
                    return@mapNotNull null
                }
                val score =
                    scoreCandidate(
                        50,
                        stringCount.coerceAtMost(12),
                        scoreIf(nonStatic.any { it.typeName == adMetaName }, 20),
                        scoreIf(nonStatic.size in 6..24, 10),
                    )
                ScoredClass(candidate, score)
            }.maxByOrNull(ScoredClass::score)
            ?.data
    }

    private fun findAdFlagField(adMetaClass: ClassData): String? =
        runCatching {
            adMetaClass.fields.find { !it.isStatic && it.typeName == "boolean" }?.name
        }.getOrNull()

    private fun findAdLabelField(adMetaClass: ClassData): String? =
        runCatching {
            adMetaClass.fields.find { !it.isStatic && it.typeName == TYPE_STRING }?.name
        }.getOrNull()

    private fun findAdMetadataField(
        feedCardClass: ClassData,
        adMetaName: String,
    ): String? =
        runCatching {
            feedCardClass.fields.singleOrNull { !it.isStatic && it.typeName == adMetaName }?.name
        }.getOrNull()

    private fun findCardProcessorMethods(
        bridge: DexKitBridge,
        feedCardName: String,
        adMetaName: String,
        adMetaFieldName: String,
    ): List<MethodRef> {
        val fieldReaders =
            runCatching {
                val field =
                    bridge
                        .findField {
                            matcher {
                                declaredClass(feedCardName)
                                type(adMetaName)
                                name(adMetaFieldName)
                            }
                        }.singleOrNull()
                field?.readers ?: emptyList()
            }.getOrDefault(emptyList())

        val fromReaders =
            fieldReaders
                .asSequence()
                .filter { isHookableMethod(it, feedCardName) }
                .sortedByDescending(::scoreCardProcessorCandidate)
                .map(::toMethodRef)
                .toList()

        val fromReaderCallers =
            fieldReaders
                .asSequence()
                .flatMap { reader ->
                    runCatching { reader.callers.asSequence() }.getOrDefault(emptySequence())
                }.filter { isHookableMethod(it, feedCardName) }
                .sortedByDescending(::scoreCardProcessorCandidate)
                .map(::toMethodRef)
                .toList()

        val byParam =
            runCatching {
                bridge.findMethod {
                    matcher {
                        paramTypes(feedCardName)
                        paramCount(range = 1..8)
                    }
                }
            }.getOrDefault(emptyList())

        val fromByParam =
            byParam
                .asSequence()
                .filter { isHookableMethod(it, feedCardName) }
                .sortedByDescending(::scoreCardProcessorCandidate)
                .map(::toMethodRef)
                .toList()

        return (fromReaders + fromReaderCallers + fromByParam)
            .distinctBy {
                "${it.className}.${it.methodName}(${it.paramTypeNames.joinToString(",")})"
            }.take(MAX_CARD_PROCESSOR_METHODS)
    }

    private fun isHookableMethod(
        method: MethodData,
        feedCardName: String,
    ): Boolean {
        if (method.name == "<init>" || method.name == CLINIT) return false
        if (method.declaredClassName == feedCardName) return false
        return !RUNTIME_PACKAGES.any(method.declaredClassName::startsWith)
    }

    private fun toMethodRef(method: MethodData): MethodRef =
        MethodRef(
            className = method.declaredClassName,
            methodName = method.name,
            paramTypeNames = method.paramTypeNames,
        )

    private fun scoreCardProcessorCandidate(method: MethodData): Int {
        val methodName = method.name
        val className = method.declaredClassName.lowercase(Locale.ROOT)
        return scoreCandidate(
            scoreIf(methodName == "onBindViewHolder" || methodName.contains("bind"), 35),
            scoreIf(methodName.contains("render"), 20),
            scoreIf(methodName.contains("slice"), 15),
            scoreIf(className.contains("discover"), 25),
            scoreIf(className.contains("stream"), 15),
            scoreIf(className.contains("card"), 10),
            scoreIf(method.paramTypeNames.size <= 3, 5),
        )
    }

    private fun findStreamRenderableListMethod(bridge: DexKitBridge): MethodRef? {
        val streamClasses =
            runCatching {
                bridge.findClass {
                    matcher {
                        usingStrings =
                            listOf(
                                "WithContent(sessionRepresentation=",
                                "contentSlices=",
                                "elementsRenderableData=",
                            )
                    }
                }
            }.getOrDefault(emptyList())

        return streamClasses
            .asSequence()
            .flatMap { candidate ->
                runCatching {
                    bridge
                        .findMethod {
                            matcher {
                                declaredClass(candidate.name)
                                returnType("java.util.List")
                                paramCount(0)
                            }
                        }.asSequence()
                }.getOrDefault(emptySequence())
            }.filterNot { it.name == "<init>" || it.name == CLINIT }
            .maxByOrNull(::scoreStreamMethodCandidate)
            ?.let(::toMethodRef)
    }

    private fun findShareIntentMethod(bridge: DexKitBridge): MethodRef? =
        runCatching {
            bridge.findMethod {
                matcher {
                    usingStrings =
                        listOf(
                            "android.intent.action.SEND",
                            "android.intent.extra.TEXT",
                            "text/plain",
                        )
                    paramCount(2)
                    addInvoke {
                        name = "createChooser"
                        declaredClass = "android.content.Intent"
                    }
                }
            }
        }.getOrDefault(emptyList())
            .filter { method ->
                method.paramTypeNames.none { name ->
                    RUNTIME_PACKAGES.any(name::startsWith)
                }
            }.filterNot { it.returnTypeName in NON_PROTO_RETURNS }
            .map(::toMethodRef)
            .singleOrNull()

    private fun findCustomTabShareMethod(bridge: DexKitBridge): MethodData? =
        runCatching {
            bridge.findMethod {
                matcher {
                    usingStrings(CUSTOM_TAB_SHARE_LINK_SOURCE)
                    returnType("void")
                }
            }
        }.getOrDefault(emptyList())
            .singleOrNull { it.paramTypeNames in CUSTOM_TAB_SHARE_PARAMS }

    private fun findCallers(
        bridge: DexKitBridge,
        callee: MethodData,
    ): List<MethodRef> =
        runCatching {
            bridge.findMethod {
                matcher {
                    addInvoke { descriptor = callee.descriptor }
                }
            }
        }.getOrDefault(emptyList())
            .map(::toMethodRef)

    private fun findShortLinkSwitchField(method: MethodData): String? =
        method.usingFields
            .firstOrNull {
                it.usingType.isRead() &&
                    it.field.declaredClassName == method.declaredClassName &&
                    it.field.typeName == "boolean"
            }?.field
            ?.name

    private fun findRefreshProgressMethod(bridge: DexKitBridge): MethodRef? {
        val layout =
            bridge.getClassData("androidx.swiperefreshlayout.widget.SwipeRefreshLayout")
                ?: return null
        val drawable =
            layout.fields.map { it.type }.singleOrNull {
                it.superClass?.name == "android.graphics.drawable.Drawable" &&
                    it.interfaces.any { type ->
                        type.name == "android.graphics.drawable.Animatable"
                    }
            } ?: return null
        return bridge
            .findMethod {
                matcher {
                    declaredClass(drawable.name)
                    paramTypes("float")
                    returnType("void")
                    usingNumbers(0f)
                    addInvoke { name("invalidateSelf") }
                }
            }.singleOrNull()
            ?.let(::toMethodRef)
    }

    private fun findFeedWindow(bridge: DexKitBridge): FeedWindowRef? {
        val method =
            bridge
                .findMethod { matcher { usingStrings = listOf(NO_VISIBLE_CONTENT_LOG) } }
                .singleOrNull() ?: return null
        val request =
            bridge
                .findClass { matcher { usingStrings = listOf(ANCHORED_WINDOW_TO_STRING) } }
                .singleOrNull() ?: return null
        if (method.returnTypeName != request.name &&
            method.returnTypeName != request.superClass?.name
        ) {
            return null
        }
        val sizeField =
            request.fields.singleOrNull { it.typeName == "int" && !it.isStatic } ?: return null
        return FeedWindowRef(toMethodRef(method), request.name, sizeField.name)
    }

    private val FieldData.isStatic: Boolean
        get() =
            runCatching {
                java.lang.reflect.Modifier
                    .isStatic(modifiers)
            }.getOrDefault(false)

    private fun diagnostic(bridge: DexKitBridge): String =
        buildString {
            append("no ad-metadata class found. Diagnostic:\n")
            append("  searched for <clinit> using number $AD_METADATA_EXTENSION_FIELD_NUMBER\n")

            val protoClasses =
                runCatching {
                    bridge
                        .findClass {
                            matcher {
                                methods {
                                    add { name("dynamicMethod") }
                                }
                            }
                        }.size
                }.getOrDefault(0)
            append("  protobuf-lite classes (have dynamicMethod): $protoClasses\n")

            val sponsoredLabelUsers =
                runCatching {
                    bridge.findClass {
                        matcher { usingStrings = listOf("sponsored_label") }
                    }
                }.getOrDefault(emptyList())
            append("  classes using 'sponsored_label' string: ${sponsoredLabelUsers.size}\n")
            sponsoredLabelUsers.take(3).forEach { c ->
                append("    ${c.name}\n")
            }

            val sponsoredEnums =
                runCatching {
                    bridge
                        .findClass {
                            matcher { usingStrings = listOf("SPONSORED") }
                        }.filter {
                            runCatching { it.superClass?.name == "java.lang.Enum" }.getOrDefault(
                                false,
                            )
                        }
                }.getOrDefault(emptyList())
            append("  enums with SPONSORED literal: ${sponsoredEnums.size}\n")
            sponsoredEnums.take(2).forEach { c ->
                append("    ${c.name}\n")
            }
        }

    private fun scoreStreamMethodCandidate(method: MethodData): Int {
        val methodName = method.name.lowercase(Locale.ROOT)
        val className = method.declaredClassName.lowercase(Locale.ROOT)
        return scoreCandidate(
            40,
            scoreIf(methodName.contains("content"), 20),
            scoreIf(methodName.contains("element"), 15),
            scoreIf(methodName.contains("render"), 15),
            scoreIf(className.contains("discover"), 15),
            scoreIf(className.contains("stream"), 20),
        )
    }

    private fun scoreCandidate(vararg parts: Int): Int = parts.sum()

    private fun scoreIf(
        condition: Boolean,
        value: Int,
    ): Int = if (condition) value else 0

    private data class ScoredClass(
        val data: ClassData,
        val score: Int,
    )
}
