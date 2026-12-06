package io.github.soulteary.farpad

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** A display profile can also be provisioned by ADB in the external files directory. */
internal class DisplayModeFile(app: Context, name: String?) {
    private val external: File?
    private val internalFile: File?

    init {
        val encoded = if (name == null || name.length > 240) "" else Uri.encode(name)
        val filename = encoded.takeIf { it.isNotEmpty() && it.length <= 240 }?.let { "$it.mode" }
        val dir = try {
            app.getExternalFilesDir(DIR)
        } catch (e: RuntimeException) {
            Log.w(TAG, "External display profile directory unavailable", e)
            null
        }
        external = if (dir != null && filename != null) File(dir, filename) else null
        internalFile = filename?.let { File(File(app.filesDir, DIR), it) }
    }

    fun read(): String? {
        // The fallback can be newer if the external directory was previously unavailable.
        return if (modified(internalFile) > modified(external)) {
            read(internalFile) ?: read(external)
        } else {
            read(external) ?: read(internalFile)
        }
    }

    fun write(value: String) = write(external, value) || write(internalFile, value)

    private fun modified(file: File?) = try {
        file?.lastModified() ?: 0L
    } catch (e: SecurityException) {
        0L
    }

    private fun checked(file: File): AtomicFile {
        val dir = file.parentFile ?: throw IOException("Missing profile directory")
        val parent = dir.parentFile ?: throw IOException("Missing profile parent")
        val expected = File(parent.canonicalFile, DIR)
        if (dir.canonicalFile != expected) throw IOException("Unexpected profile directory")
        // AtomicFile also accesses these siblings during writes and recovery.
        for (suffix in listOf("", ".bak", ".new")) {
            val path = File(expected, file.name + suffix)
            if (path != path.canonicalFile || (path.exists() && !path.isFile)) {
                throw IOException("Unexpected profile path")
            }
        }
        return AtomicFile(File(expected, file.name))
    }

    private fun read(file: File?): String? {
        if (file == null) return null
        try {
            checked(file).openRead().use { input ->
                if (input.channel.size() > MAX_LINE + 2) return null
                val line = ByteArrayOutputStream()
                var next = input.read()
                while (next != -1 && next != '\n'.code) {
                    if (line.size() == MAX_LINE) return null
                    line.write(next)
                    next = input.read()
                }
                return line.toString("UTF-8").trim { it <= ' ' }
            }
        } catch (missing: FileNotFoundException) {
            return null
        } catch (e: IOException) {
            Log.w(TAG, "Could not read display profile", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not read display profile", e)
        }
        return null
    }

    private fun write(file: File?, value: String): Boolean {
        if (file == null) return false
        try {
            val atomic = checked(file)
            val output = atomic.startWrite()
            try {
                output.write((value + "\n").toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (e: IOException) {
                atomic.failWrite(output)
                throw e
            } catch (e: RuntimeException) {
                atomic.failWrite(output)
                throw e
            }
            // Android logs some rename failures without throwing. Verify the committed record.
            return value == read(file)
        } catch (e: IOException) {
            Log.w(TAG, "Could not save display profile", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not save display profile", e)
        }
        return false
    }

    private companion object {
        const val DIR = "display-modes"
        const val TAG = "FarPadModes"
        const val MAX_LINE = 128
    }
}
