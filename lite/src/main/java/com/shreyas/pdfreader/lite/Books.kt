package com.shreyas.pdfreader.lite

import android.os.Environment
import java.io.File

/** Finds the PDF files on the storage. */
object Books {
    private const val MAX_DEPTH = 6
    // System folders with no books. "Android" holds the data of other apps.
    private val SKIPPED_FOLDERS = setOf("Android", "asec", "obb", "secure", "LOST.DIR", "DCIM")

    /** Where books from other devices go. */
    val folder get() = File(Environment.getExternalStorageDirectory(), "Books")

    fun find(): List<File> {
        val found = ArrayList<File>()
        val seen = HashSet<String>()
        for (root in listOf(Environment.getExternalStorageDirectory(), File("/mnt"), File("/storage"))) {
            search(root, MAX_DEPTH, seen, found)
        }
        return found
    }

    private fun search(folder: File, depth: Int, seen: MutableSet<String>, found: MutableList<File>) {
        // The canonical path stops a second visit through a link such as /sdcard.
        if (!seen.add(folder.canonicalPath)) return
        for (file in folder.listFiles() ?: return) {
            when {
                file.name.startsWith(".") -> Unit
                file.isDirectory -> if (depth > 0 && file.name !in SKIPPED_FOLDERS) search(file, depth - 1, seen, found)
                file.name.endsWith(".pdf", ignoreCase = true) -> found.add(file)
            }
        }
    }
}
