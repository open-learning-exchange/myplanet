package org.ole.planet.myplanet.ui.feedback

import androidx.fragment.app.Fragment

object FeedbackStateResolver {
    private const val UI_PACKAGE = "org.ole.planet.myplanet.ui."

    private val SECTION_STATES = mapOf(
        "courses" to "courses",
        "resources" to "resources",
        "viewer" to "resources",
        "teams" to "teams",
        "enterprises" to "enterprises",
        "community" to "community",
        "voices" to "community",
        "surveys" to "surveys",
        "chat" to "chat",
    )

    fun stateFor(fragment: Fragment?): String? = stateForClassName(fragment?.javaClass?.name)

    internal fun stateForClassName(className: String?): String? {
        if (className == null || !className.startsWith(UI_PACKAGE)) return null
        return SECTION_STATES[className.removePrefix(UI_PACKAGE).substringBefore('.')]
    }
}
