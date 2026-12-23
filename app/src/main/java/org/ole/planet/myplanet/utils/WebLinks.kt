package org.ole.planet.myplanet.utils

import java.net.MalformedURLException
import java.net.URL

fun String.isValidWebLink(): Boolean {
    val toCheck = when {
        startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true) -> this
        else -> "http://$this"
    }
    return try {
        URL(toCheck).host.contains(".")
    } catch (_: MalformedURLException) {
        false
    }
}

internal fun normalizeWebLink(link: String): String? {
    val scheme = link.substringBefore(":", missingDelimiterValue = "").lowercase()
    return when {
        scheme == "http" || scheme == "https" -> link
        scheme.isEmpty() && !link.startsWith("/") && !link.startsWith("#") &&
            link.substringBefore("/").contains(".") -> "https://$link"
        else -> null
    }
}
