@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.documentfile.provider
import android.content.Context
import android.net.Uri
abstract class DocumentFile {
    abstract val uri: Uri; abstract val name: String?; abstract val type: String?
    abstract val isDirectory: Boolean; abstract val isFile: Boolean
    abstract fun lastModified(): Long; abstract fun length(): Long; abstract fun canRead(): Boolean
    abstract fun listFiles(): Array<DocumentFile>; abstract fun findFile(n: String): DocumentFile?
    abstract fun createDirectory(n: String): DocumentFile?; abstract fun createFile(mime: String, n: String): DocumentFile?
    abstract fun delete(): Boolean
    companion object { @JvmStatic fun fromTreeUri(c: Context, u: Uri): DocumentFile? = null }
}
