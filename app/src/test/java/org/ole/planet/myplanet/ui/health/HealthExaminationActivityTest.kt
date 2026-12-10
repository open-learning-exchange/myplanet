package org.ole.planet.myplanet.ui.health

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.HealthExamination
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class HealthExaminationActivityTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun testPreloadCustomDiagnosis_conditionInDiagnosisListNotAdded_conditionNotInListAdded() {
        val controller = Robolectric.buildActivity(HealthExaminationActivity::class.java)
        val activity = controller.create().get()

        val diagnosisArray = activity.resources.getStringArray(R.array.diagnosis_list)
        assertTrue("diagnosis_list array should not be empty", diagnosisArray.isNotEmpty())
        val inListCondition = diagnosisArray[0]
        val notInListCondition = "Custom Non-Existent Diagnosis"

        val examinationField = HealthExaminationActivity::class.java.getDeclaredField("examination")
        examinationField.isAccessible = true
        examinationField.set(activity, HealthExamination())

        val conditionsMapField = HealthExaminationActivity::class.java.getDeclaredField("conditionsMap")
        conditionsMapField.isAccessible = true
        conditionsMapField.set(activity, mapOf(
            inListCondition to true,
            notInListCondition to true
        ))

        val preloadMethod = HealthExaminationActivity::class.java.getDeclaredMethod("preloadCustomDiagnosis")
        preloadMethod.isAccessible = true
        preloadMethod.invoke(activity)

        val customDiagField = HealthExaminationActivity::class.java.getDeclaredField("customDiag")
        customDiagField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val customDiag = customDiagField.get(activity) as Set<String?>

        assertFalse("Condition present in diagnosis_list should NOT be added to customDiag", customDiag.contains(inListCondition))
        assertTrue("Condition NOT present in diagnosis_list with value=true SHOULD be added to customDiag", customDiag.contains(notInListCondition))
    }

    @Test
    fun removingTheLastCustomDiagnosisChip_keepsItRemoved() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        val cls = HealthExaminationActivity::class.java
        cls.getDeclaredField("examination").apply { isAccessible = true }.set(activity, HealthExamination())
        cls.getDeclaredField("conditionsMap").apply { isAccessible = true }.set(activity, mapOf("Custom Non-Existent Diagnosis" to true))
        cls.getDeclaredMethod("initExamination").apply { isAccessible = true }.invoke(activity)

        val container = activity.findViewById<android.view.ViewGroup>(R.id.container_other_diagnosis)
        assertEquals(1, container.childCount)
        (container.getChildAt(0) as com.google.android.material.chip.Chip).performCloseIconClick()

        assertEquals(0, container.childCount)
        @Suppress("UNCHECKED_CAST")
        val customDiag = cls.getDeclaredField("customDiag").apply { isAccessible = true }.get(activity) as Set<String?>
        assertTrue(customDiag.isEmpty())
    }

    @Test
    fun initExamination_loadsSavedNotesIntoEveryField() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        val key = org.ole.planet.myplanet.utils.AndroidDecrypter.generateKey()
        val iv = org.ole.planet.myplanet.utils.AndroidDecrypter.generateIv()
        val user = org.ole.planet.myplanet.model.UserEntity(id = "u1").apply { this.key = key; this.iv = iv }
        val sign = org.ole.planet.myplanet.model.Examination().apply {
            notes = "n"; diagnosis = "d"; treatments = "t"; medications = "m"; immunizations = "i"
            allergies = "a"; xrays = "x"; tests = "lab"; referrals = "r"
        }
        val exam = HealthExamination().apply {
            data = org.ole.planet.myplanet.utils.AndroidDecrypter.encrypt(
                org.ole.planet.myplanet.utils.GsonUtils.gson.toJson(sign), key, iv
            )
        }
        activity.user = user
        HealthExaminationActivity::class.java.getDeclaredField("examination").apply { isAccessible = true }.set(activity, exam)

        HealthExaminationActivity::class.java.getDeclaredMethod("initExamination").apply { isAccessible = true }.invoke(activity)

        fun text(id: Int) = activity.findViewById<android.widget.EditText>(id).text.toString()
        assertEquals("n", text(R.id.et_observation))
        assertEquals("d", text(R.id.et_diag))
        assertEquals("t", text(R.id.et_treatments))
        assertEquals("m", text(R.id.et_medications))
        assertEquals("i", text(R.id.et_immunization))
        assertEquals("a", text(R.id.et_allergies))
        assertEquals("x", text(R.id.et_xray))
        assertEquals("lab", text(R.id.et_labtest))
        assertEquals("r", text(R.id.et_referrals))
    }

    @Test
    fun saveData_keepsAnEditedExaminationsDateAgeAndSelfFlag() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        val exam = HealthExamination().apply {
            _id = "exam1"
            date = 1_600_000_000_000L
            age = 30
            isSelfExamination = true
        }
        activity.user = org.ole.planet.myplanet.model.UserEntity(id = "patient").apply { dob = "1980-01-01" }
        val cls = HealthExaminationActivity::class.java
        cls.getDeclaredField("examination").apply { isAccessible = true }.set(activity, exam)
        cls.getDeclaredField("currentUser").apply { isAccessible = true }
            .set(activity, org.ole.planet.myplanet.model.UserEntity(id = "nurse").apply { _id = "org.couchdb.user:nurse" })

        cls.getDeclaredMethod("saveData").apply { isAccessible = true }.invoke(activity)

        assertEquals(1_600_000_000_000L, exam.date)
        assertEquals(30, exam.age)
        assertTrue(exam.isSelfExamination)
        assertTrue(exam.isUpdated)
    }

    @Test
    fun seedSavedConditions_keepsTickedStandardConditionsAndLeavesCustomToTheChips() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        val standard = activity.resources.getStringArray(R.array.diagnosis_list)
        val cls = HealthExaminationActivity::class.java
        cls.getDeclaredField("conditionsMap").apply { isAccessible = true }
            .set(activity, mapOf(standard[0] to true, standard[1] to false, "Custom Condition" to true))

        cls.getDeclaredMethod("seedSavedConditions").apply { isAccessible = true }.invoke(activity)

        @Suppress("UNCHECKED_CAST")
        val mapConditions = cls.getDeclaredField("mapConditions").apply { isAccessible = true }
            .get(activity) as Map<String?, Boolean>
        assertEquals(true, mapConditions[standard[0]])
        assertEquals(false, mapConditions[standard[1]])
        assertFalse(mapConditions.containsKey("Custom Condition"))
    }

    @Test
    @Config(qualifiers = "fr")
    fun conditions_showFrenchLabelsButSaveEnglishKeys_andConvertOlderFrenchEntries() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        val keys = HealthExaminationActivity.diagnosisKeys(activity)
        val labels = activity.resources.getStringArray(R.array.diagnosis_list)
        assertEquals("Acute Otitis Media", keys[0])
        assertEquals("Otite moyenne aiguë", labels[0])
        val cls = HealthExaminationActivity::class.java
        cls.getDeclaredField("conditionsMap").apply { isAccessible = true }
            .set(activity, mapOf(labels[0] to true))

        cls.getDeclaredMethod("seedSavedConditions").apply { isAccessible = true }.invoke(activity)
        val checkbox = android.widget.CheckBox(activity).apply { text = labels[1]; tag = keys[1] }
        activity.onCheckedChanged(checkbox, true)

        @Suppress("UNCHECKED_CAST")
        val mapConditions = cls.getDeclaredField("mapConditions").apply { isAccessible = true }
            .get(activity) as Map<String?, Boolean>
        assertEquals(true, mapConditions[keys[0]])
        assertEquals(true, mapConditions[keys[1]])
        assertFalse(mapConditions.containsKey(labels[0]))
        assertFalse(mapConditions.containsKey(labels[1]))
    }

    @Test
    fun rotation_keepsEditedNotesTickedConditionsAndCustomDiagnoses() {
        val controller = Robolectric.buildActivity(HealthExaminationActivity::class.java).setup()
        val keys = HealthExaminationActivity.diagnosisKeys(controller.get())
        val cls = HealthExaminationActivity::class.java
        @Suppress("UNCHECKED_CAST")
        fun conditions(a: HealthExaminationActivity) =
            cls.getDeclaredField("mapConditions").apply { isAccessible = true }.get(a) as MutableMap<String?, Boolean>
        @Suppress("UNCHECKED_CAST")
        fun customDiag(a: HealthExaminationActivity) =
            cls.getDeclaredField("customDiag").apply { isAccessible = true }.get(a) as MutableSet<String?>

        conditions(controller.get())[keys[0]] = false
        conditions(controller.get())[keys[1]] = true
        customDiag(controller.get()).add("Custom Typed Diagnosis")
        controller.get().findViewById<android.widget.EditText>(R.id.et_diag).setText("edited diagnosis")

        controller.recreate()
        val activity = controller.get()

        val key = org.ole.planet.myplanet.utils.AndroidDecrypter.generateKey()
        val iv = org.ole.planet.myplanet.utils.AndroidDecrypter.generateIv()
        val sign = org.ole.planet.myplanet.model.Examination().apply { diagnosis = "saved diagnosis" }
        activity.user = org.ole.planet.myplanet.model.UserEntity(id = "u1").apply { this.key = key; this.iv = iv }
        cls.getDeclaredField("examination").apply { isAccessible = true }.set(activity, HealthExamination().apply {
            data = org.ole.planet.myplanet.utils.AndroidDecrypter.encrypt(
                org.ole.planet.myplanet.utils.GsonUtils.gson.toJson(sign), key, iv
            )
        })
        cls.getDeclaredField("conditionsMap").apply { isAccessible = true }
            .set(activity, mapOf(keys[0] to true, "Saved Custom" to true))
        cls.getDeclaredMethod("initExamination").apply { isAccessible = true }.invoke(activity)

        assertEquals("edited diagnosis", activity.findViewById<android.widget.EditText>(R.id.et_diag).text.toString())
        val boxes = activity.findViewById<android.view.ViewGroup>(R.id.container_checkbox)
        assertFalse((boxes.getChildAt(0) as android.widget.CheckBox).isChecked)
        assertTrue((boxes.getChildAt(1) as android.widget.CheckBox).isChecked)
        assertEquals(setOf("Custom Typed Diagnosis"), customDiag(activity).toSet())
        assertEquals(1, activity.findViewById<android.view.ViewGroup>(R.id.container_other_diagnosis).childCount)
    }

    @Test
    fun leavingAnEmptyForm_closesWithoutAskingToDiscard() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()

        activity.finish()

        assertTrue(activity.isFinishing)
        assertEquals(null, org.robolectric.shadows.ShadowDialog.getLatestDialog())
    }

    @Test
    fun leavingAFormWithTypedInput_asksBeforeDiscarding() {
        val activity = Robolectric.buildActivity(HealthExaminationActivity::class.java).create().get()
        activity.findViewById<android.widget.EditText>(R.id.et_allergies).setText("peanuts")

        activity.finish()

        assertFalse(activity.isFinishing)
        assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    @Test
    fun leavingALoadedExamination_asksOnlyOnceItWasEdited() {
        val cls = HealthExaminationActivity::class.java
        val untouched = Robolectric.buildActivity(cls).create().get()
        untouched.findViewById<android.widget.EditText>(R.id.et_vision).setText("20/20")
        cls.getDeclaredField("loadedForm").apply { isAccessible = true }
            .set(untouched, cls.getDeclaredMethod("formSnapshot").apply { isAccessible = true }.invoke(untouched))

        untouched.finish()
        assertTrue(untouched.isFinishing)

        val edited = Robolectric.buildActivity(cls).create().get()
        edited.findViewById<android.widget.EditText>(R.id.et_vision).setText("20/20")
        cls.getDeclaredField("loadedForm").apply { isAccessible = true }
            .set(edited, cls.getDeclaredMethod("formSnapshot").apply { isAccessible = true }.invoke(edited))
        edited.findViewById<android.widget.EditText>(R.id.et_vision).setText("20/40")

        edited.finish()
        assertFalse(edited.isFinishing)
    }
}
