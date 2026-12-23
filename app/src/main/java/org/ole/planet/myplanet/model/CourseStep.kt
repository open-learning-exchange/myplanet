package org.ole.planet.myplanet.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.security.MessageDigest
import java.util.Locale

@Entity(tableName = "course_steps", indices = [Index("courseId")])
open class CourseStep(
    @PrimaryKey @JvmField var id: String = "",
    var courseId: String? = null,
    @ColumnInfo(defaultValue = "0") var stepIndex: Int = 0,
    var stepTitle: String? = null,
    var description: String? = null,
    var noOfResources: Int? = null,
    var passingRequired: Boolean = false
) {
    companion object {
        fun idFor(courseId: String, stepJson: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("$courseId\n$stepJson".toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
