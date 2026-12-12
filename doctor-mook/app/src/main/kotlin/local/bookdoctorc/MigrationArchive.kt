package local.bookdoctorc

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Read the complete index and decide where every source belongs before writing anything. */
internal class MigrationArchive private constructor(val file: File, val data: JSONObject) : Closeable {
    val id = data.getString("id")
    val mask = data.getInt("modules")
    val schema = data.getInt("schema")
    data class Payload(val name: String, val size: Long, val digest: String, val path: String?)
    val entries = LinkedHashMap<String, Payload>()
    val sources get() = entries.values.filter { it.path != null }

    private fun validate(zip: ZipFile) {
        require(data.getString("format") == "BookDoctorC" && schema in 1..2) { "迁移文件版本不受支持" }
        require(UUID.fromString(id).toString() == id && mask in 1..ModuleTransfer.ALL) { "迁移信息无效" }
        val legacyNames = HashMap<String, String>()
        if (schema == 1) {
            for (items in listOfNotNull(data.optJSONArray("music"), data.optJSONObject("books")?.optJSONArray("books"),
                data.optJSONObject("podcast")?.optJSONArray("items"))) {
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    legacyNames[item.getString("payload")] = item.optString("name")
                }
            }
        }
        val rows = data.getJSONArray("payloads")
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val entry = row.getString("path")
            val module = when {
                entry.startsWith("files/books/") || entry.matches(Regex("covers/[0-9]+\\.jpg")) -> ModuleTransfer.BOOKS
                entry.startsWith("files/podcast/") -> ModuleTransfer.PODCAST
                entry.startsWith("files/music/") -> ModuleTransfer.MUSIC
                else -> 0
            }
            require(module and mask != 0 && entry.length <= 1800 && '\\' !in entry &&
                entry.split('/').all { it.isNotEmpty() && it != "." && it != ".." && it.none(Char::isISOControl) }) {
                "迁移项目超出所选模块"
            }
            val size = row.getLong("bytes")
            val sha = row.getString("sha256")
            require(size >= 0 && zip.getEntry(entry)?.size == size && sha.matches(Regex("[0-9a-f]{64}"))) {
                "源文件大小或校验值无效"
            }
            val path = if (entry.startsWith("covers/")) {
                require(size <= 3 * 1024 * 1024)
                null
            } else MigrationRoute.validate(entry, if (schema == 1) MigrationRoute.legacy(entry, legacyNames[entry]) else row.getString("relativePath"))
            require(entries.put(entry, Payload(entry, size, sha, path)) == null) { "迁移文件含重复路径" }
        }
        val names = HashSet<String>()
        for (item in zip.entries()) require(!item.isDirectory && (item.name == META || item.name in entries) && names.add(item.name)) {
            "迁移文件含无法识别的项目"
        }
        require(names.size == entries.size + 1)
        val referenced = HashSet<String>()
        fun collect(key: String, items: org.json.JSONArray) {
            for (i in 0 until items.length()) {
                val path = items.getJSONObject(i).getString("payload")
                require(path.startsWith("files/$key/") && path in entries) { "迁移记录与源文件不匹配" }
                referenced += path
            }
        }
        if (mask and ModuleTransfer.BOOKS != 0) collect("books", data.getJSONObject("books").getJSONArray("books"))
        if (mask and ModuleTransfer.PODCAST != 0) collect("podcast", data.getJSONObject("podcast").getJSONArray("items"))
        if (mask and ModuleTransfer.MUSIC != 0) collect("music", data.getJSONArray("music"))
        require(referenced.size == sources.size) { "迁移包中存在未登记的文件" }
    }

    fun folders(context: Context): List<String> {
        val storage = LibraryStorage(context)
        return sources.mapNotNull { it.path }.filter(storage::needsFolder).map { it.substringBefore('/') }.distinct()
    }

    fun summary(): String {
        val roots = sources.mapNotNull { it.path?.substringBefore('/') }.groupingBy { it }.eachCount()
        val modules = listOf("书架", "播客", "音乐").filterIndexed { i, _ -> (mask and (1 shl i)) != 0 }
        val lines = roots.entries.take(6).joinToString("\n") { (path, count) -> "$path/    $count 个文件" }
        val note = if (schema == 1) "旧包未记录完整路径，按模块保留包内子目录。" else "按原路径自动创建子目录。"
        return modules.joinToString(" · ") + "   共 " + sources.size + " 个文件\n\n" + lines +
            "\n\n" + note + "同名异内容文件会另存，已有文件不会被覆盖。"
    }

    override fun close() { file.delete() }

    companion object {
        const val META = "bookdoctorc-migration.json"
        const val LIMIT = 32 * 1024 * 1024
        private fun directory(context: Context) = File(context.cacheDir, "module-transfers/restore")

        fun open(context: Context, name: String): MigrationArchive {
            require(name.matches(Regex("restore-[A-Za-z0-9_-]+\\.part")))
            val file = File(directory(context), name)
            return ZipFile(file).use { zip ->
                val entry = checkNotNull(zip.getEntry(META)) { "缺少迁移记录" }
                val data = zip.getInputStream(entry).use { JSONObject(String(SourceFiles.bytes(it, LIMIT), Charsets.UTF_8)) }
                MigrationArchive(file, data).also { it.validate(zip) }
            }
        }

        @JvmStatic fun prepare(context: Context, uri: Uri): MigrationArchive {
            require(uri.scheme == "content")
            val dir = directory(context)
            check(dir.isDirectory || dir.mkdirs()) { "无法创建恢复暂存目录" }
            val file = File.createTempFile("restore-", ".part", dir)
            try {
                SourceFiles(context).read(uri).use { input -> file.outputStream().use { input.copyTo(it, 131072) } }
                return open(context, file.name)
            } catch (error: Exception) {
                file.delete()
                throw error
            }
        }
    }
}
