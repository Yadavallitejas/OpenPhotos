package com.qaxlabs.openphotos.ui.util

/** Formats a byte count as a human-readable size string (KB / MB / GB). */
fun Long.formatFileSize(): String = when {
    this >= 1_073_741_824L -> "%.1f GB".format(this / 1_073_741_824.0)
    this >= 1_048_576L     -> "%.1f MB".format(this / 1_048_576.0)
    this >= 1_024L         -> "%.0f KB".format(this / 1_024.0)
    else                   -> "$this B"
}

/** Formats video duration in milliseconds to "M:SS" or "H:MM:SS". */
fun Long.formatDuration(): String {
    if (this <= 0L) return ""
    val totalSecs = this / 1_000L
    val hours = totalSecs / 3600L
    val mins = (totalSecs % 3600L) / 60L
    val secs = totalSecs % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, mins, secs)
    } else {
        "%d:%02d".format(mins, secs)
    }
}
