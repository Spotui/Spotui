package com.music.spotui.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Which YouTube video each track plays (keyed by Spotify id where known). An SQLite
 * table rather than SharedPreferences: those load the whole map into memory and
 * rewrite all of it on every change, which got slow once playlists filled it.
 */
class YtMatchStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "yt_matches.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE matches (key TEXT PRIMARY KEY, video_id TEXT NOT NULL, updated_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun get(key: String): String? =
        readableDatabase.rawQuery("SELECT video_id FROM matches WHERE key = ?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun put(key: String, videoId: String) {
        writableDatabase.insertWithOnConflict(
            "matches", null,
            ContentValues().apply { put("key", key); put("video_id", videoId); put("updated_at", System.currentTimeMillis()) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun count(): Long = readableDatabase.compileStatement("SELECT COUNT(*) FROM matches").simpleQueryForLong()

    companion object {
        @Volatile private var instance: YtMatchStore? = null

        /** The store, with matches saved by older versions (SharedPreferences) moved in once. */
        fun get(context: Context, keyOf: (String) -> String): YtMatchStore =
            instance ?: synchronized(this) {
                instance ?: YtMatchStore(context.applicationContext).also { store ->
                    val old = context.getSharedPreferences("yt_matches", Context.MODE_PRIVATE)
                    if (old.all.isNotEmpty()) {
                        val db = store.writableDatabase
                        db.beginTransaction()
                        try {
                            old.all.forEach { (query, id) -> (id as? String)?.let { store.put(keyOf(query), it) } }
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        old.edit().clear().apply()
                    }
                    instance = store
                }
            }
    }
}
