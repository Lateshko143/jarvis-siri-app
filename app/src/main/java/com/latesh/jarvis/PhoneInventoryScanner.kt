package com.latesh.jarvis

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.os.Environment
import java.io.File
import java.text.Normalizer
import java.util.ArrayDeque
import java.util.Locale

class PhoneInventoryScanner(private val context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    data class AppEntry(
        val appName: String,
        val packageName: String,
        val normalizedName: String
    )

    data class FileEntry(
        val name: String,
        val path: String,
        val parentDir: String,
        val isDir: Boolean,
        val sizeBytes: Long,
        val modifiedAt: Long
    )

    data class ScanSummary(
        val appCount: Int,
        val fileCount: Int,
        val lastScannedAt: Long,
        val storageReadable: Boolean
    )

    companion object {
        private const val DB_NAME = "jarvis_inventory.db"
        private const val DB_VERSION = 1
        private const val MAX_SCAN_DEPTH = 3
        private const val MAX_FILE_ENTRIES = 1500

        private val SKIP_DIR_NAMES = setOf(
            ".thumbnails",
            ".cache",
            ".trash",
            ".trashed",
            "lost+found",
            "node_modules",
            "obb",
            "data"
        )

        private val IMPORTANT_SUBDIRS = listOf(
            "Download",
            "Downloads",
            "Documents",
            "DCIM",
            "Pictures",
            "Music",
            "Movies",
            "Podcasts",
            "Recordings",
            "WhatsApp",
            "Telegram",
            "Android/media/com.whatsapp/WhatsApp/Media"
        )

        private val APP_ALIASES = mapOf(
            "yt" to "youtube",
            "you tube" to "youtube",
            "wa" to "whatsapp",
            "whats app" to "whatsapp",
            "watsapp" to "whatsapp",
            "insta" to "instagram",
            "ig" to "instagram",
            "fb" to "facebook",
            "tg" to "telegram",
            "gm" to "gmail",
            "mail" to "gmail",
            "map" to "maps",
            "gmap" to "maps",
            "gmaps" to "maps",
            "cam" to "camera",
            "calc" to "calculator",
            "setting" to "settings",
            "browser" to "chrome",
            "playstore" to "play store"
        )
    }

    @Volatile
    var cachedApps: List<AppEntry> = emptyList()
        private set

    @Volatile
    var cachedFiles: List<FileEntry> = emptyList()
        private set

    @Volatile
    var lastScannedAt: Long = 0L
        private set

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE installed_apps (
                package_name TEXT PRIMARY KEY,
                app_name TEXT NOT NULL,
                normalized_name TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_apps_norm ON installed_apps(normalized_name)")

        db.execSQL(
            """
            CREATE TABLE indexed_files (
                path TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                normalized_name TEXT NOT NULL,
                parent_dir TEXT NOT NULL,
                is_dir INTEGER NOT NULL,
                size_bytes INTEGER NOT NULL,
                modified_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_files_norm ON indexed_files(normalized_name)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS installed_apps")
        db.execSQL("DROP TABLE IF EXISTS indexed_files")
        onCreate(db)
    }

    private fun normalize(text: String): String {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s.]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val root = Environment.getExternalStorageDirectory()
            root.exists() && root.canRead()
        }
    }

    fun loadFromDb(): ScanSummary {
        val apps = mutableListOf<AppEntry>()
        var latestTs = 0L
        try {
            readableDatabase.query(
                "installed_apps",
                arrayOf("app_name", "package_name", "normalized_name", "updated_at"),
                null, null, null, null,
                "app_name ASC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    apps.add(
                        AppEntry(
                            appName = cursor.getString(0),
                            packageName = cursor.getString(1),
                            normalizedName = cursor.getString(2)
                        )
                    )
                    val ts = cursor.getLong(3)
                    if (ts > latestTs) latestTs = ts
                }
            }
        } catch (_: Exception) {
        }

        val files = mutableListOf<FileEntry>()
        try {
            readableDatabase.query(
                "indexed_files",
                arrayOf("name", "path", "parent_dir", "is_dir", "size_bytes", "modified_at"),
                null, null, null, null,
                "modified_at DESC",
                MAX_FILE_ENTRIES.toString()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    files.add(
                        FileEntry(
                            name = cursor.getString(0),
                            path = cursor.getString(1),
                            parentDir = cursor.getString(2),
                            isDir = cursor.getInt(3) == 1,
                            sizeBytes = cursor.getLong(4),
                            modifiedAt = cursor.getLong(5)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        cachedApps = apps
        cachedFiles = files
        lastScannedAt = latestTs
        return getSummary()
    }

    fun scanAll(): ScanSummary {
        val appCount = scanApps()
        val fileCount = scanFiles()
        lastScannedAt = System.currentTimeMillis()
        return ScanSummary(
            appCount = appCount,
            fileCount = fileCount,
            lastScannedAt = lastScannedAt,
            storageReadable = hasStorageAccess()
        )
    }

    fun scanApps(): Int {
        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launchIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launchIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }

        val unique = LinkedHashMap<String, AppEntry>()
        for (ri in resolveInfos) {
            val pkg = ri.activityInfo?.packageName ?: continue
            val label = try {
                ri.loadLabel(pm).toString().trim()
            } catch (_: Exception) {
                pkg
            }
            val finalLabel = if (label.isNotEmpty()) label else pkg
            unique[pkg] = AppEntry(
                appName = finalLabel,
                packageName = pkg,
                normalizedName = normalize(finalLabel)
            )
        }

        val apps = unique.values.sortedBy { it.appName.lowercase(Locale.ROOT) }
        val now = System.currentTimeMillis()

        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("installed_apps", null, null)
            for (app in apps) {
                val cv = ContentValues().apply {
                    put("package_name", app.packageName)
                    put("app_name", app.appName)
                    put("normalized_name", app.normalizedName)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("installed_apps", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        cachedApps = apps
        lastScannedAt = now
        return apps.size
    }

    fun scanFiles(): Int {
        val storageRoot = try {
            val envRoot = Environment.getExternalStorageDirectory()
            if (envRoot.exists()) envRoot else File("/sdcard")
        } catch (_: Exception) {
            File("/sdcard")
        }

        if (!storageRoot.exists() || !storageRoot.canRead()) {
            return cachedFiles.size
        }

        val seenPaths = HashSet<String>()
        val collected = mutableListOf<FileEntry>()
        val queue = ArrayDeque<Pair<File, Int>>()

        // First add top-level entries from /sdcard/
        val topEntries = try {
            storageRoot.listFiles()
        } catch (_: Exception) {
            null
        }
        if (topEntries != null) {
            for (entry in topEntries) {
                if (collected.size >= MAX_FILE_ENTRIES) break
                val name = entry.name
                if (name.startsWith(".") || SKIP_DIR_NAMES.contains(name.lowercase(Locale.ROOT))) {
                    continue
                }
                if (seenPaths.add(entry.absolutePath)) {
                    collected.add(toFileEntry(entry))
                }
            }
        }

        // Seed important directories for deeper BFS indexing
        for (sub in IMPORTANT_SUBDIRS) {
            val dir = File(storageRoot, sub)
            if (dir.exists() && dir.isDirectory && dir.canRead()) {
                queue.add(dir to 0)
            }
        }

        while (queue.isNotEmpty() && collected.size < MAX_FILE_ENTRIES) {
            val (dir, depth) = queue.removeFirst()
            if (depth >= MAX_SCAN_DEPTH) continue

            val children = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue

            for (child in children) {
                if (collected.size >= MAX_FILE_ENTRIES) break
                val name = child.name
                val lower = name.lowercase(Locale.ROOT)
                if (name.startsWith(".") || SKIP_DIR_NAMES.contains(lower)) continue

                val absPath = child.absolutePath
                if (seenPaths.add(absPath)) {
                    collected.add(toFileEntry(child))
                }
                if (child.isDirectory && depth + 1 < MAX_SCAN_DEPTH) {
                    queue.add(child to (depth + 1))
                }
            }
        }

        val sorted = collected.sortedByDescending { it.modifiedAt }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("indexed_files", null, null)
            for (f in sorted) {
                val cv = ContentValues().apply {
                    put("path", f.path)
                    put("name", f.name)
                    put("normalized_name", normalize(f.name))
                    put("parent_dir", f.parentDir)
                    put("is_dir", if (f.isDir) 1 else 0)
                    put("size_bytes", f.sizeBytes)
                    put("modified_at", f.modifiedAt)
                }
                db.insertWithOnConflict("indexed_files", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        cachedFiles = sorted
        return sorted.size
    }

    private fun toFileEntry(file: File): FileEntry {
        return FileEntry(
            name = file.name,
            path = file.absolutePath,
            parentDir = file.parent ?: "",
            isDir = file.isDirectory,
            sizeBytes = if (file.isFile) file.length() else 0L,
            modifiedAt = file.lastModified()
        )
    }

    fun getSummary(): ScanSummary {
        return ScanSummary(
            appCount = cachedApps.size,
            fileCount = cachedFiles.size,
            lastScannedAt = lastScannedAt,
            storageReadable = hasStorageAccess()
        )
    }

    fun findApp(rawQuery: String): AppEntry? {
        val cleaned = normalize(rawQuery)
        if (cleaned.isEmpty()) return null
        val target = APP_ALIASES[cleaned] ?: cleaned

        val apps = cachedApps.ifEmpty {
            loadFromDb()
            cachedApps
        }
        if (apps.isEmpty()) return null

        // 1. Exact package name match
        apps.firstOrNull { it.packageName.equals(rawQuery.trim(), ignoreCase = true) }?.let { return it }
        // 2. Exact normalized app name match
        apps.firstOrNull { it.normalizedName == target }?.let { return it }
        // 3. Starts-with match
        apps.firstOrNull { it.normalizedName.startsWith(target) }?.let { return it }
        // 4. Contains match (prefer shorter app names like "YouTube" over "YouTube Studio")
        apps.filter { it.normalizedName.contains(target) || it.packageName.lowercase(Locale.ROOT).contains(target) }
            .minByOrNull { it.appName.length }
            ?.let { return it }
        // 5. Reverse token match when user says something like "open whatsapp please"
        val words = cleaned.split(' ').filter { it.length >= 2 }
        for (word in words) {
            val mapped = APP_ALIASES[word] ?: word
            apps.firstOrNull { it.normalizedName == mapped }?.let { return it }
        }
        return null
    }

    fun findFiles(rawQuery: String, limit: Int = 10): List<FileEntry> {
        val query = normalize(rawQuery)
        val files = cachedFiles.ifEmpty {
            loadFromDb()
            cachedFiles
        }
        if (query.isEmpty()) return files.take(limit)

        val tokens = query.split(' ').filter { it.isNotBlank() }
        return files.filter { entry ->
            val hay = normalize("${entry.name} ${entry.parentDir}")
            tokens.all { token -> hay.contains(token) } || entry.path.lowercase(Locale.ROOT).contains(query)
        }.take(limit)
    }

    fun findGgufModels(): List<FileEntry> {
        val files = cachedFiles.ifEmpty {
            loadFromDb()
            cachedFiles
        }
        return files.filter { !it.isDir && it.name.lowercase(Locale.ROOT).endsWith(".gguf") }
    }

    fun buildCompactPromptContext(userQuery: String): String {
        val q = normalize(userQuery)
        val words = q.split(' ').filter { it.length >= 2 }.toSet()

        val matchedApps = if (words.isNotEmpty()) {
            cachedApps.filter { app ->
                words.any { w ->
                    val mapped = APP_ALIASES[w] ?: w
                    app.normalizedName.contains(mapped)
                }
            }.take(8)
        } else {
            emptyList()
        }
        val appsToList = if (matchedApps.isNotEmpty()) matchedApps else cachedApps.take(10)

        val matchedFiles = if (words.isNotEmpty()) {
            cachedFiles.filter { f ->
                val norm = normalize(f.name)
                words.any { w -> norm.contains(w) }
            }.take(6)
        } else {
            emptyList()
        }

        val sb = StringBuilder()
        sb.append("Phone: ${cachedApps.size} apps, ${cachedFiles.size} files.")
        if (appsToList.isNotEmpty()) {
            sb.append(" Apps: ")
            sb.append(appsToList.joinToString(", ") { "${it.appName}(${it.packageName})" })
            sb.append(".")
        }
        if (matchedFiles.isNotEmpty()) {
            sb.append(" Files: ")
            sb.append(matchedFiles.joinToString(", ") { it.path })
            sb.append(".")
        }
        return sb.toString().take(420)
    }
}
