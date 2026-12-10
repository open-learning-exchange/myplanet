package org.ole.planet.myplanet.ui.components

import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import com.google.android.material.behavior.HideBottomViewOnScrollBehavior

fun View.setSortFilterBarVisible(visible: Boolean) {
    val wasShown = visibility == View.VISIBLE
    visibility = if (visible) View.VISIBLE else View.GONE
    if (visible && !wasShown) {
        @Suppress("UNCHECKED_CAST")
        ((layoutParams as? CoordinatorLayout.LayoutParams)?.behavior as? HideBottomViewOnScrollBehavior<View>)
            ?.slideUp(this, false)
    }
}
