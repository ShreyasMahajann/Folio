package com.shreyas.pdfreader.lite

/** Names of the preference files and their keys. A book key is the URI of the PDF file. */
object Prefs {
    const val PROGRESS = "progress"
    const val PAGE = "page:"
    const val COUNT = "count:"
    const val TIME = "time:"
    const val MOVED = "moved:"  // the last page turn; TIME is the last look
    const val MARGINS = "margins:"
    const val MARKS = "marks:"
    const val PACE = "pace:"
    const val TURNS = "turns:"

    const val SETTINGS = "settings"
    const val ZOOM = "zoom"
    const val NIGHT = "night"  // versions before 1.2 knew only day and night
    const val THEME = "theme"
    const val TRIM = "trim"
    const val BRIGHTNESS = "brightness"
    const val BOARD = "board"
    const val SITE = "site"
    const val PASSWORD = "password"
}
