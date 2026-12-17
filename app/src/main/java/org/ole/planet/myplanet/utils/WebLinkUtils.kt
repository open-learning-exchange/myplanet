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
