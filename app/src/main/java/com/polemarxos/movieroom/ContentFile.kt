package com.polemarxos.movieroom

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.polemarxos.movieroom.core.MediaFile
import java.io.FileInputStream
import java.io.InputStream

/** A movie picked with the system file picker (works for files on the phone, SD card and cloud folders). */
class ContentFile(private val context: Context, val uri: Uri, override val name: String, override val size: Long) : MediaFile {
    override fun openAt(offset: Long): InputStream {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException("Can't open $name")
        val s = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        try {
            s.channel.position(offset)
        } catch (e: Exception) {
            // not seekable (rare providers): skip ahead
            var left = offset
            while (left > 0) {
                val n = s.skip(left)
                if (n <= 0) break
                left -= n
            }
        }
        return s
    }

    companion object {
        fun from(context: Context, uri: Uri): ContentFile? {
            var name = uri.lastPathSegment ?: "movie"
            var size = -1L
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            } catch (_: Exception) {}
            if (size < 0) {
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { size = it.statSize }
                } catch (_: Exception) {}
            }
            if (size <= 0) return null
            return ContentFile(context, uri, name, size)
        }
    }
}

