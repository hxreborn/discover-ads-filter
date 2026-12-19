package eu.hxreborn.discoveradsfilter.hook

import android.database.sqlite.SQLiteDatabase
import eu.hxreborn.discoveradsfilter.filter.CardBlob
import eu.hxreborn.discoveradsfilter.filter.CardText
import eu.hxreborn.discoveradsfilter.util.Logger
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object FeedContentStore {
    const val CARD_PREFIX = "CARD::"

    private const val DB_NAME = "name_value_stream_store.db"
    private const val QUERY = "SELECT value FROM feed_content_table WHERE name = ? LIMIT 1"
    private const val MAX_CACHED_CARDS = 600

    private val cache = ConcurrentHashMap<String, CardText>()
    private val misses = ConcurrentHashMap.newKeySet<String>()
    private val connections = ConcurrentHashMap<String, SQLiteDatabase>()
    private val failedReadCount = AtomicInteger()

    val failedReads: Int get() = failedReadCount.get()

    @Volatile
    private var stores: List<File> = emptyList()

    fun init(filesDir: File) {
        stores =
            runCatching {
                File(filesDir, "accounts")
                    .listFiles()
                    ?.filter(File::isDirectory)
                    ?.map { File(it, DB_NAME) }
                    ?.filter(File::isFile)
                    .orEmpty()
            }.getOrDefault(emptyList())
    }

    fun reset() {
        cache.clear()
        misses.clear()
    }

    fun close() {
        stores = emptyList()
        connections.keys.toList().forEach { path ->
            connections.remove(path)?.let { db -> runCatching { db.close() } }
        }
        reset()
    }

    fun cardText(name: String): CardText? {
        cache[name]?.let { return it }
        if (name in misses) return null
        val blob =
            readBlob(name).getOrElse {
                failedReadCount.incrementAndGet()
                return null
            }
        val card = blob?.let(CardBlob::parse)?.takeIf { !it.isEmpty }
        if (card == null) {
            if (misses.size >= MAX_CACHED_CARDS) misses.clear()
            misses += name
            return null
        }
        if (cache.size >= MAX_CACHED_CARDS) cache.clear()
        cache[name] = card
        return card
    }

    private fun readBlob(name: String): Result<ByteArray?> {
        var failure: Throwable? = null
        for (store in stores) {
            queryBlob(store, name)
                .onSuccess { blob -> if (blob != null) return Result.success(blob) }
                .onFailure { failure = it }
        }
        return failure?.let { Result.failure(it) } ?: Result.success(null)
    }

    private fun queryBlob(
        file: File,
        name: String,
    ): Result<ByteArray?> =
        runCatching {
            openStore(file).rawQuery(QUERY, arrayOf(name)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getBlob(0) else null
            }
        }.onFailure {
            connections.remove(file.path)?.let { db -> runCatching { db.close() } }
            Logger.debug { "feed store read failed: ${it.message}" }
        }

    private fun openStore(file: File): SQLiteDatabase =
        connections.computeIfAbsent(file.path) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        }
}
