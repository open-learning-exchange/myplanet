package org.ole.planet.myplanet.utils

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.AppCompatRatingBar
import com.google.gson.JsonObject
import java.util.Locale
import org.ole.planet.myplanet.R

internal data class RatingDisplay(
    val averageText: String,
    val totalRatings: Int,
    val barRating: Float,
    val hasRatings: Boolean,
    val barShowsUserRating: Boolean
)

object CourseRatingUtils {
    internal fun computeRatingDisplay(
        averageRating: Float?,
        totalRatings: Int?,
        userRating: Float?
    ): RatingDisplay {
        val averageText = String.format(Locale.getDefault(), "%.2f", averageRating ?: 0f)
        val total = totalRatings ?: 0
        val barRating = userRating ?: averageRating ?: 0f
        val hasRatings = total > 0 || (averageRating ?: 0f) > 0f
        return RatingDisplay(averageText, total, barRating, hasRatings, userRating != null)
    }

    internal fun parseRating(obj: JsonObject?): Triple<Float?, Int?, Float?> {
        val averageRating = obj?.get("averageRating")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asFloat
        val totalRatings = obj?.get("total")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt
        val userRating = when {
            obj?.has("ratingByUser") == true -> obj["ratingByUser"].asFloat
            obj?.has("userRating") == true -> obj["userRating"].asFloat
            else -> null
        }
        return Triple(averageRating, totalRatings, userRating)
    }

    fun showRating(
        context: Context,
        ratingSummary: org.ole.planet.myplanet.repository.RatingSummary?,
        average: TextView?,
        ratingCount: TextView?,
        ratingBar: AppCompatRatingBar?,
        averageLabel: View? = null,
        yourRatingLabel: View? = null
    ) {
        val averageRating = ratingSummary?.averageRating
        val totalRatings = ratingSummary?.totalRatings
        val userRating = ratingSummary?.userRating?.toFloat()

        renderRating(context, averageRating, totalRatings, userRating, average, ratingCount, ratingBar, averageLabel, yourRatingLabel)
    }

    fun showRating(
        context: Context,
        obj: JsonObject?,
        average: TextView?,
        ratingCount: TextView?,
        ratingBar: AppCompatRatingBar?,
        averageLabel: View? = null,
        yourRatingLabel: View? = null
    ) {
        val (averageRating, totalRatings, userRating) = parseRating(obj)

        renderRating(context, averageRating, totalRatings, userRating, average, ratingCount, ratingBar, averageLabel, yourRatingLabel)
    }

    private fun renderRating(
        context: Context,
        averageRating: Float?,
        totalRatings: Int?,
        userRating: Float?,
        average: TextView?,
        ratingCount: TextView?,
        ratingBar: AppCompatRatingBar?,
        averageLabel: View?,
        yourRatingLabel: View?
    ) {
        val display = computeRatingDisplay(averageRating, totalRatings, userRating)
        val countVisibility = if (display.hasRatings) View.VISIBLE else View.GONE
        average?.text = if (display.hasRatings) display.averageText else context.getString(R.string.no_ratings_yet)
        ratingCount?.text = context.getString(R.string.rating_count_format, display.totalRatings)
        ratingCount?.visibility = countVisibility
        averageLabel?.visibility = countVisibility
        ratingBar?.rating = display.barRating
        yourRatingLabel?.visibility = if (display.barShowsUserRating) View.VISIBLE else View.GONE
    }
}
