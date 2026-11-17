package io.clairveil.sample.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.Executors

internal class SampleDatabase(context: Context, name: String = "clairveil-sample.db") : SQLiteOpenHelper(context, name, null, 1) {
    private val cipher = KeystoreCipher("clairveil.sample.db.v1")
    private val mutex = Mutex()

    // Platform SQLite binds transactions to threads. A suspend store callback must return to the same one.
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db: SQLiteDatabase) { db.execSQL("PRAGMA synchronous=FULL") }
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE state (namespace TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL)") }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { error("Explicit sample storage migration required") }

    suspend fun <T> read(namespace: String, block: suspend (JSONObject) -> T): T = withContext(dispatcher) {
        mutex.withLock {
            val db = readableDatabase
            db.beginTransactionNonExclusive()
            val state = try { load(db, namespace).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
            block(state)
        }
    }
    suspend fun <T> update(namespace: String, block: suspend (JSONObject) -> T): T = withContext(dispatcher) {
        mutex.withLock {
            val db = writableDatabase
            db.beginTransactionNonExclusive()
            try {
                val state = load(db, namespace)
                val result = block(state)
                val raw = state.toString().encodeToByteArray()
                val payload = try { cipher.encrypt(namespace, raw) } finally { raw.fill(0) }
                val values = ContentValues().apply { put("namespace", namespace); put("payload", payload) }
                check(db.insertWithOnConflict("state", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
                db.setTransactionSuccessful()
                result
            } finally { db.endTransaction() }
        }
    }
    override fun close() { try { super.close() } finally { dispatcher.close() } }

    // Avoid CursorWindow's per-row limit. Every slice belongs to the same SQLite snapshot.
    private fun load(db: SQLiteDatabase, namespace: String): JSONObject {
        val size = db.rawQuery("SELECT length(payload) FROM state WHERE namespace=?", arrayOf(namespace)).use {
            if (!it.moveToFirst()) return JSONObject()
            it.getLong(0)
        }
        require(size in 30L..KeystoreCipher.MAX_BLOB_BYTES.toLong()) { "Invalid encrypted sample partition size" }
        val encoded = ByteArray(size.toInt())
        var offset = 0
        while (offset < encoded.size) {
            val count = minOf(128 * 1024, encoded.size - offset)
            db.rawQuery("SELECT substr(payload,?,?) FROM state WHERE namespace=?", arrayOf((offset + 1).toString(), count.toString(), namespace)).use {
                check(it.moveToFirst())
                val chunk = it.getBlob(0)
                check(chunk.size == count)
                chunk.copyInto(encoded, offset)
            }
            offset += count
        }
        val raw = cipher.decrypt(namespace, encoded)
        return try { JSONObject(raw.toString(Charsets.UTF_8)) } finally { raw.fill(0) }
    }
}
