package org.privatenav.core.reports

/** "Reported 12 min ago. Last confirmed 4 min ago." — the second sentence is left out when they're the same. */
fun reportAgeText(createdMinute: Long, lastConfirmedMinute: Long, nowMinute: Long): String {
    val reported = "Reported ${ago(nowMinute - createdMinute)}."
    if (lastConfirmedMinute <= createdMinute) return reported
    return "$reported Last confirmed ${ago(nowMinute - lastConfirmedMinute)}."
}

private fun ago(minutes: Long): String = when {
    minutes <= 0 -> "just now"
    minutes < 60 -> "$minutes min ago"
    minutes % 60 == 0L -> "${minutes / 60} h ago"
    else -> "${minutes / 60} h ${minutes % 60} min ago"
}
