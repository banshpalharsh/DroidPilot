package dev.droidpilot.files

import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.agent.ToolException
import dev.droidpilot.agent.ToolHandler
import dev.droidpilot.agent.ToolResult
import dev.droidpilot.agent.bool
import dev.droidpilot.agent.int
import dev.droidpilot.agent.reqStr
import dev.droidpilot.agent.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * File access limited to Storage Access Framework trees the owner picked in DroidPilot → Permissions.
 * No broad storage permission is requested. Paths are "<root name>/<relative path>".
 */
class FileTools(private val app: DroidPilotApp) {
    val handlers: Map<String, ToolHandler> = buildMap<String, ToolHandler> {
        put("list_accessible_files", ::list)
        put("read_file", ::read)
        put("create_file", ::create)
        put("write_file", ::write)
        put("delete_file", ::delete)
    }

    private fun split(path: String): Pair<String, List<String>> {
        val parts = path.trim().trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw ToolException("invalid_path", "Empty path")
        if (parts.any { it == ".." || it == "." || it.contains('\u0000') }) throw ToolException("invalid_path", "Relative segments are not allowed")
        return parts.first() to parts.drop(1)
    }

    private fun root(name: String): DocumentFile {
        val r = app.settings.current.fileRoots.firstOrNull { it.name == name }
            ?: throw ToolException("not_authorized", "'$name' is not an authorised folder. Authorised: ${app.settings.current.fileRoots.joinToString { it.name }.ifEmpty { "none (owner must add one in DroidPilot → Permissions)" }}")
        return DocumentFile.fromTreeUri(app, r.uri)?.takeIf { it.canRead() }
            ?: throw ToolException("not_authorized", "Access to '$name' was revoked. The owner must re-add the folder.")
    }

    private fun resolve(path: String, mustExist: Boolean = true): DocumentFile? {
        val (rootName, rest) = split(path)
        var cur = root(rootName)
        for ((i, seg) in rest.withIndex()) {
            val next = cur.findFile(seg)
            if (next == null) {
                if (!mustExist && i == rest.lastIndex) return null
                throw ToolException("not_found", "No such file or folder: $path")
            }
            cur = next
        }
        return cur
    }

    private fun describe(f: DocumentFile, path: String): Map<String, Any?> = mapOf(
        "path" to path, "type" to if (f.isDirectory) "dir" else "file",
        "size" to (if (f.isFile) f.length() else null), "modified" to f.lastModified().takeIf { it > 0 }, "mime" to f.type,
    )

    private suspend fun list(a: JSONObject): ToolResult = withContext(Dispatchers.IO) {
        val path = a.str("path")
        val roots = app.settings.current.fileRoots
        if (path.isNullOrBlank()) {
            return@withContext ToolResult.json(mapOf("roots" to roots.map { it.name },
                "note" to if (roots.isEmpty()) "No folders authorised. The owner can add one in DroidPilot → Permissions → Files." else null))
        }
        val dir = resolve(path)!!
        if (!dir.isDirectory) return@withContext ToolResult.json(describe(dir, path))
        val limit = a.int("limit") ?: 500
        val recursive = a.bool("recursive") == true
        val out = ArrayList<Map<String, Any?>>()
        fun walk(d: DocumentFile, prefix: String, depth: Int) {
            for (f in d.listFiles()) {
                if (out.size >= limit) return
                val p = "$prefix/${f.name}"
                out += describe(f, p)
                if (recursive && f.isDirectory && depth < 8) walk(f, p, depth + 1)
            }
        }
        walk(dir, path.trimEnd('/'), 0)
        ToolResult.json(mapOf("count" to out.size, "truncated" to (out.size >= limit), "entries" to out))
    }

    private suspend fun read(a: JSONObject): ToolResult = withContext(Dispatchers.IO) {
        val path = a.reqStr("path")
        val f = resolve(path)!!
        if (!f.isFile) throw ToolException("not_a_file", "$path is a folder")
        val max = a.int("max_bytes") ?: 200_000
        val bytes = app.contentResolver.openInputStream(f.uri)?.use { input ->
            val buf = ByteArray(max)
            var n = 0
            while (n < max) { val r = input.read(buf, n, max - n); if (r < 0) break; n += r }
            buf.copyOf(n)
        } ?: throw ToolException("io_error", "Cannot open $path")
        val enc = a.str("encoding") ?: if (bytes.any { it == 0.toByte() }) "base64" else "utf8"
        ToolResult.json(mapOf("path" to path, "size" to f.length(), "returned_bytes" to bytes.size,
            "truncated" to (f.length() > bytes.size), "encoding" to enc,
            "content" to if (enc == "base64") Base64.encodeToString(bytes, Base64.NO_WRAP) else String(bytes, Charsets.UTF_8)))
    }

    private fun payload(a: JSONObject): ByteArray {
        val content = a.str("content") ?: ""
        return if (a.str("encoding") == "base64") Base64.decode(content, Base64.DEFAULT) else content.toByteArray(Charsets.UTF_8)
    }

    private suspend fun create(a: JSONObject): ToolResult = withContext(Dispatchers.IO) {
        val path = a.reqStr("path")
        val (rootName, rest) = split(path)
        if (rest.isEmpty()) throw ToolException("invalid_path", "Path must include a file name inside the root")
        var dir = root(rootName)
        for (seg in rest.dropLast(1)) {
            dir = dir.findFile(seg)?.takeIf { it.isDirectory } ?: dir.createDirectory(seg)
                ?: throw ToolException("io_error", "Cannot create folder $seg")
        }
        val name = rest.last()
        if (dir.findFile(name) != null) throw ToolException("already_exists", "$path exists. Use write_file to overwrite.")
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = a.str("mime_type") ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val f = dir.createFile(mime, name) ?: throw ToolException("io_error", "Provider refused to create $name")
        val data = payload(a)
        app.contentResolver.openOutputStream(f.uri, "w")?.use { it.write(data) } ?: throw ToolException("io_error", "Cannot write $path")
        ToolResult.ok(mapOf("path" to "$rootName/${rest.dropLast(1).plus(f.name ?: name).joinToString("/")}", "bytes" to data.size))
    }

    private suspend fun write(a: JSONObject): ToolResult = withContext(Dispatchers.IO) {
        val path = a.reqStr("path")
        val f = resolve(path)!!
        if (!f.isFile) throw ToolException("not_a_file", "$path is a folder")
        val data = payload(a)
        app.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(data) } ?: throw ToolException("io_error", "Cannot write $path")
        ToolResult.ok(mapOf("path" to path, "bytes" to data.size))
    }

    private suspend fun delete(a: JSONObject): ToolResult = withContext(Dispatchers.IO) {
        val path = a.reqStr("path")
        val (_, rest) = split(path)
        if (rest.isEmpty()) throw ToolException("invalid_path", "Refusing to delete an authorised root")
        val f = resolve(path)!!
        if (f.isDirectory && f.listFiles().isNotEmpty()) throw ToolException("not_empty", "Folder is not empty; delete files individually")
        if (!f.delete()) throw ToolException("io_error", "Delete failed for $path")
        ToolResult.ok(mapOf("deleted" to path))
    }
}
