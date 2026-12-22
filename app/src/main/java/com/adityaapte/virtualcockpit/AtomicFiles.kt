package com.adityaapte.virtualcockpit

import java.io.File
import java.io.IOException

/**
 * Writes the whole file or nothing: a temporary file next to it, then a rename. An app killed mid-write (or a
 * full disk) used to leave half a file that still counted as downloaded.
 */
fun File.writeBytesAtomic(bytes: ByteArray) {
    val tmp = File.createTempFile("save", ".tmp", parentFile?.apply { mkdirs() })
    try {
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(this)) throw IOException("could not save $name")
    } finally { tmp.delete() }
}

fun File.writeTextAtomic(text: String) = writeBytesAtomic(text.toByteArray())
