package org.ole.planet.myplanet.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "course_steps", indices = [Index("courseId")])
open class CourseStep(
    @PrimaryKey @JvmField var id: String = "",
    var courseId: String? = null,
    @ColumnInfo(defaultValue = "0") var stepIndex: Int = 0,
    var stepTitle: String? = null,
    var description: String? = null,
    var noOfResources: Int? = null,
    var passingRequired: Boolean = false
)
