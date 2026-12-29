package com.latesh.jarvis

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.Normalizer
import java.util.Locale

class LocalMemoryCache(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "jarvis_memory.db", null, 2) {

    data class Entry(val answer: String, val provider: String)

    data class LifeNote(
        val id: Long,
        val category: String,
        val keyName: String,
        val content: String,
        val updatedAt: Long
    )

    data class LifeTask(
        val id: Long,
        val title: String,
        val dueText: String,
        val priority: String,
        val done: Boolean,
        val createdAt: Long
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS memory (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "normalized TEXT NOT NULL UNIQUE, " +
                "question TEXT NOT NULL, " +
                "answer TEXT NOT NULL, " +
                "provider TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS memory_updated ON memory(updated_at DESC)")
        createLifeOsTables(db)
    }

    private fun createLifeOsTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS life_notes (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "category TEXT NOT NULL, " +
                "key_name TEXT NOT NULL UNIQUE, " +
                "content TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_life_notes_updated ON life_notes(updated_at DESC)")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS life_tasks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT NOT NULL, " +
                "due_text TEXT NOT NULL, " +
                "priority TEXT NOT NULL, " +
                "done INTEGER NOT NULL DEFAULT 0, " +
                "created_at INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_life_tasks_done ON life_tasks(done, created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createLifeOsTables(db)
        }
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    // --- Q&A Cache ---

    fun save(question: String, answer: String, provider: String) {
        val normalized = normalize(question)
        if (normalized.isBlank() || answer.isBlank()) return
        val values = ContentValues().apply {
            put("normalized", normalized)
            put("question", question)
            put("answer", answer)
            put("provider", provider)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("memory", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL(
            "DELETE FROM memory WHERE id IN " +
                "(SELECT id FROM memory ORDER BY updated_at DESC, id DESC LIMIT -1 OFFSET 500)"
        )
    }

    fun find(question: String): Entry? {
        val normalized = normalize(question)
        if (normalized.isBlank()) return null
        readableDatabase.query(
            "memory",
            arrayOf("answer", "provider"),
            "normalized=?",
            arrayOf(normalized),
            null, null, null, "1"
        ).use {
            if (it.moveToFirst()) return Entry(it.getString(0), it.getString(1))
        }
        val words = normalized.split(' ').filter { it.length >= 2 }.toSet()
        if (words.size < 3) return null
        var best: Entry? = null
        var bestScore = 0.90
        readableDatabase.query(
            "memory",
            arrayOf("normalized", "answer", "provider"),
            null, null, null, null,
            "updated_at DESC", "500"
        ).use { cursor ->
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

    fun clearMemory() {
        writableDatabase.delete("memory", null, null)
    }

    // --- Long-Term Life OS Memory (notes, habits, birthdays, deadlines, routines) ---

    fun saveNote(keyName: String, content: String, category: String = "note"): Long {
        val key = keyName.trim().lowercase(Locale.ROOT).ifBlank {
            "note_${System.currentTimeMillis()}"
        }
        val cat = category.trim().lowercase(Locale.ROOT).ifBlank { "note" }
        val cv = ContentValues().apply {
            put("category", cat)
            put("key_name", key)
            put("content", content.trim())
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict("life_notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getNotes(query: String = "", limit: Int = 20): List<LifeNote> {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = mutableListOf<LifeNote>()
        readableDatabase.query(
            "life_notes",
            arrayOf("id", "category", "key_name", "content", "updated_at"),
            null, null, null, null,
            "updated_at DESC",
            "100"
        ).use { c ->
            while (c.moveToNext()) {
                val note = LifeNote(
                    id = c.getLong(0),
                    category = c.getString(1),
                    keyName = c.getString(2),
                    content = c.getString(3),
                    updatedAt = c.getLong(4)
                )
                if (q.isEmpty() ||
                    note.keyName.lowercase(Locale.ROOT).contains(q) ||
                    note.category.lowercase(Locale.ROOT).contains(q) ||
                    note.content.lowercase(Locale.ROOT).contains(q)
                ) {
                    out.add(note)
                    if (out.size >= limit) break
                }
            }
        }
        return out
    }

    fun deleteNote(id: Long): Boolean {
        return writableDatabase.delete("life_notes", "id=?", arrayOf(id.toString())) > 0
    }

    // --- Life OS Tasks & Reminders ---

    fun addTask(title: String, dueText: String = "Today", priority: String = "normal"): Long {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return -1L
        val cv = ContentValues().apply {
            put("title", cleanTitle)
            put("due_text", dueText.trim().ifBlank { "Today" })
            put("priority", priority.trim().lowercase(Locale.ROOT).ifBlank { "normal" })
            put("done", 0)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("life_tasks", null, cv)
    }

    fun listTasks(includeDone: Boolean = false, limit: Int = 30): List<LifeTask> {
        val selection = if (includeDone) null else "done=0"
        val out = mutableListOf<LifeTask>()
        readableDatabase.query(
            "life_tasks",
            arrayOf("id", "title", "due_text", "priority", "done", "created_at"),
            selection, null, null, null,
            "done ASC, created_at DESC",
            limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    LifeTask(
                        id = c.getLong(0),
                        title = c.getString(1),
                        dueText = c.getString(2),
                        priority = c.getString(3),
                        done = c.getInt(4) == 1,
                        createdAt = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    fun setTaskDone(id: Long, done: Boolean = true): Boolean {
        val cv = ContentValues().apply { put("done", if (done) 1 else 0) }
        return writableDatabase.update("life_tasks", cv, "id=?", arrayOf(id.toString())) > 0
    }

    fun completeTaskByQuery(query: String): LifeTask? {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val idAttempt = q.toLongOrNull()
        val tasks = listTasks(includeDone = false, limit = 50)
        val match = if (idAttempt != null) {
            tasks.firstOrNull { it.id == idAttempt }
        } else {
            tasks.firstOrNull { it.title.lowercase(Locale.ROOT).contains(q) }
        } ?: return null
        setTaskDone(match.id, true)
        return match
    }

    fun deleteTask(id: Long): Boolean {
        return writableDatabase.delete("life_tasks", "id=?", arrayOf(id.toString())) > 0
    }

    fun buildLifeContext(maxChars: Int = 280): String {
        val notes = getNotes("", limit = 5)
        val tasks = listTasks(includeDone = false, limit = 5)
        if (notes.isEmpty() && tasks.isEmpty()) return ""
        val sb = StringBuilder()
        if (tasks.isNotEmpty()) {
            sb.append("Tasks: ")
            sb.append(tasks.joinToString("; ") { "${it.title}(${it.dueText})" })
            sb.append(". ")
        }
        if (notes.isNotEmpty()) {
            sb.append("Memory: ")
            sb.append(notes.joinToString("; ") { "${it.keyName}=${it.content.take(40)}" })
        }
        return sb.toString().take(maxChars)
    }
}
