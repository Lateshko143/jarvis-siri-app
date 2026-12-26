package com.latesh.jarvis

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import java.text.Normalizer
import java.util.Locale

class LocalMemoryCache(context: Context) : SQLiteOpenHelper(context.applicationContext, "jarvis_memory.db", null, 1) {
    data class Entry(val answer: String, val provider: String)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE memory (id INTEGER PRIMARY KEY AUTOINCREMENT, normalized TEXT NOT NULL UNIQUE, question TEXT NOT NULL, answer TEXT NOT NULL, provider TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX memory_updated ON memory(updated_at DESC)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").trim().replace(Regex("\\s+"), " ")

    fun save(question: String, answer: String, provider: String) {
        val normalized = normalize(question)
        if (normalized.isBlank() || answer.isBlank()) return
        val values = ContentValues().apply {
            put("normalized", normalized); put("question", question); put("answer", answer)
            put("provider", provider); put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("memory", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("DELETE FROM memory WHERE id IN (SELECT id FROM memory ORDER BY updated_at DESC, id DESC LIMIT -1 OFFSET 500)")
    }

    fun find(question: String): Entry? {
        val normalized = normalize(question)
        if (normalized.isBlank()) return null
        readableDatabase.query("memory", arrayOf("answer", "provider"), "normalized=?", arrayOf(normalized), null, null, null, "1").use {
            if (it.moveToFirst()) return Entry(it.getString(0), it.getString(1))
        }
        val words = normalized.split(' ').filter { it.length >= 2 }.toSet()
        if (words.size < 3) return null
        var best: Entry? = null
        var bestScore = 0.90
        readableDatabase.query("memory", arrayOf("normalized", "answer", "provider"), null, null, null, null, "updated_at DESC", "500").use { cursor ->
            while (cursor.moveToNext()) {
                val other = cursor.getString(0).split(' ').filter { it.length >= 2 }.toSet()
                val union = words.union(other).size
                if (union == 0) continue
                val score = words.intersect(other).size.toDouble() / union
                if (score >= bestScore && score > 0.0) {
                    bestScore = score
                    best = Entry(cursor.getString(1), cursor.getString(2))
                }
            }
        }
        return best
    }

    fun clearMemory() { writableDatabase.delete("memory", null, null) }
}
