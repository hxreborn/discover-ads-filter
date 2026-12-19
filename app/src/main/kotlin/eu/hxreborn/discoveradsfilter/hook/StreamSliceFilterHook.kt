package eu.hxreborn.discoveradsfilter.hook

import android.content.SharedPreferences
import android.util.Log
import eu.hxreborn.discoveradsfilter.discovery.ResolvedTargets
import eu.hxreborn.discoveradsfilter.filter.CardText
import eu.hxreborn.discoveradsfilter.filter.NewsFilter
import eu.hxreborn.discoveradsfilter.module
import eu.hxreborn.discoveradsfilter.util.Logger
import eu.hxreborn.discoveradsfilter.util.ObjectStrings
import io.github.libxposed.api.XposedInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

object StreamSliceFilterHook {
    private const val AD_NAMESPACE_TOKEN = "feedads"
    private const val CARD_NAME_DEPTH = 4
    private const val CARD_NAME_NODES = 300
    private const val SNAPSHOT_SLOTS = 8
    private const val MAX_WINDOW_SCALE = 6f

    private val countedAdKeys = ConcurrentHashMap.newKeySet<String>()
    private val countedNewsKeys = ConcurrentHashMap.newKeySet<String>()

    private val keylessClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val loggedNamespaces = ConcurrentHashMap.newKeySet<String>()

    private class Snapshot(
        val source: List<*>,
        val filtered: List<*>,
    )

    @Volatile
    private var snapshots: List<Snapshot> = emptyList()

    val windowScale: Float
        get() =
            snapshots
                .maxOfOrNull { it.source.size.toFloat() / it.filtered.size.coerceAtLeast(1) }
                ?.let { ceil(it * 2f) / 2f }
                ?.coerceAtMost(MAX_WINDOW_SCALE) ?: 1f

    fun install(
        loader: ClassLoader,
        prefs: SharedPreferences,
        targets: ResolvedTargets,
        processName: String,
    ): Boolean {
        val streamRef = (targets as? ResolvedTargets.Resolved)?.streamRenderableListMethod
        if (streamRef == null) {
            val reason = (targets as? ResolvedTargets.Missing)?.reason ?: "no cached targets"
            Logger.log(
                Log.WARN,
                "no stream method in cache proc=$processName reason=$reason, " +
                    "open Discover Ads Filter and tap Verify",
            )
            return false
        }
        val method =
            runCatching { streamRef.resolve(loader) }.getOrElse {
                Logger.log(Log.WARN, "failed to rehydrate $streamRef: ${it.message}")
                return false
            }
        module.hook(method).intercept(StreamListHooker)
        Logger.log(Log.INFO, "hooked $streamRef proc=$processName")
        return true
    }

    fun countedAdKeysCopy(): HashSet<String> = HashSet(countedAdKeys)

    fun countedNewsKeysCopy(): HashSet<String> = HashSet(countedNewsKeys)

    fun restoreCountedKeys(
        ads: Collection<String>,
        news: Collection<String>,
    ) {
        countedAdKeys += ads
        countedNewsKeys += news
    }

    private val keysDumped = AtomicBoolean(false)

    @Volatile
    private var warnedUnreadableCard = false

    internal fun resetDiagnostics() {
        keysDumped.set(false)
        loggedNamespaces.clear()
        snapshots = emptyList()
        keylessClasses.forEach(::logKeylessClass)
    }

    internal fun resetFilterState() {
        FeedContentStore.reset()
        snapshots = emptyList()
    }

    private fun dumpKeysOnce(items: List<*>) {
        if (!keysDumped.compareAndSet(false, true)) return
        Logger.debug {
            items
                .mapIndexed { i, item ->
                    val cls = item?.javaClass?.simpleName ?: "null"
                    val key = item?.let(::stableItemKey) ?: "<no-key>"
                    val card = item?.let { cardTextFor(cardNames(it)) }
                    "  [$i] $cls → $key\n" +
                        "        source=${card?.source} title=${card?.headline}"
                }.joinToString("\n", prefix = "item key dump (${items.size} items):\n")
        }
    }

    private fun buildFilteredList(items: List<*>): List<Any?>? {
        var newAds = 0
        var newNews = 0
        val filtered = ArrayList<Any?>(items.size)
        for (item in items) {
            val key = item?.let(::stableItemKey)
            if (item == null || key == null) {
                filtered += item
                continue
            }
            val names = lazy(LazyThreadSafetyMode.NONE) { cardNamesOrEmpty(item) }
            if (verbose) logNamespaces(key, names.value)
            if (filterAds && (isAdName(key) || names.value.any(::isAdName))) {
                if (countedAdKeys.add(key)) {
                    newAds++
                    Logger.debug { "blocked ad key=$key" }
                }
                continue
            }
            if (hiddenByRules(names)) {
                if (countedNewsKeys.add(key)) newNews++
                continue
            }
            filtered += item
        }
        if (filtered.size == items.size) return null
        HookMetrics.addHidden(ads = newAds, news = newNews)
        Logger.debug { "filtered ${items.size} items to ${filtered.size}" }
        return filtered
    }

    private object StreamListHooker : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val items = result as? List<*> ?: return result
            if (items.isEmpty()) return result

            snapshots.firstOrNull { it.source === items }?.let { return it.filtered }

            val failedReads = FeedContentStore.failedReads
            dumpKeysOnce(items)

            val filtered = buildFilteredList(items) ?: items
            if (FeedContentStore.failedReads == failedReads) {
                snapshots = (listOf(Snapshot(items, filtered)) + snapshots).take(SNAPSHOT_SLOTS)
            }
            return filtered
        }
    }

    private fun cardNames(item: Any): List<String> =
        ObjectStrings.collect(
            listOf(item),
            CARD_NAME_DEPTH,
            CARD_NAME_NODES,
            FeedContentStore.CARD_PREFIX,
        )

    private fun cardNamesOrEmpty(item: Any): List<String> =
        runCatching { cardNames(item) }.getOrDefault(emptyList())

    private fun cardTextFor(names: List<String>): CardText? {
        val card = names.firstNotNullOfOrNull(FeedContentStore::cardText)
        if (card == null && names.isNotEmpty() && !warnedUnreadableCard) {
            warnedUnreadableCard = true
            Logger.log(Log.WARN, "no readable card text for $names, news rules cannot match it")
        }
        return card
    }

    private fun hiddenByRules(names: Lazy<List<String>>): Boolean {
        val rules = newsRules
        if (rules.isEmpty()) return false
        val card = runCatching { cardTextFor(names.value) }.getOrNull() ?: return false
        val hidden = NewsFilter.shouldHide(rules, card)
        if (hidden) {
            Logger.debug { "hidden news source=${card.source} title=${card.headline}" }
        }
        return hidden
    }

    private fun isAdName(name: String): Boolean =
        name.contains(AD_NAMESPACE_TOKEN, ignoreCase = true)

    private fun logNamespaces(
        key: String,
        names: List<String>,
    ) {
        logNamespace(key)
        names.forEach(::logNamespace)
    }

    private fun logNamespace(name: String) {
        val end = name.lastIndexOf("::")
        if (end <= 0) return
        val namespace = name.substring(0, end)
        if (loggedNamespaces.add(namespace)) Logger.log(Log.INFO, "feed namespace $namespace")
    }

    private fun stableItemKey(item: Any): String? {
        val cls = item.javaClass
        if (cls in keylessClasses) return null

        val fields = ObjectStrings.fieldsOf(cls)
        val value =
            fields.firstNotNullOfOrNull { f ->
                runCatching { f.get(item) as? String }.getOrNull()?.takeIf { it.isNotBlank() }
            }
        if (value == null && keylessClasses.add(cls) && verbose) logKeylessClass(cls)
        return value?.let { "${cls.simpleName}#$it" }
    }

    private fun logKeylessClass(cls: Class<*>) {
        Logger.log(Log.INFO, "feed item without key class=${cls.name}")
    }
}
