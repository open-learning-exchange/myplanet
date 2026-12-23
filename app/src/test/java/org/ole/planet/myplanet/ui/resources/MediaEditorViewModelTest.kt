package org.ole.planet.myplanet.ui.resources

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.model.MediaSourceInfo
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.PersonalsRepository
import org.ole.planet.myplanet.repository.UserReadRepository
import org.ole.planet.myplanet.services.media.MediaExporter
import org.ole.planet.myplanet.services.media.MediaProbe
import org.ole.planet.myplanet.services.media.WaveformReader
import org.ole.planet.myplanet.utils.MainDispatcherRule
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MediaEditorViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val probe = mockk<MediaProbe>()
    private val waveformReader = mockk<WaveformReader>()
    private val exporter = mockk<MediaExporter>()
    private val personalsRepository = mockk<PersonalsRepository>()
    private val userRepository = mockk<UserReadRepository>()
    private val info = MediaSourceInfo(isVideo = false, durationMs = 9_000, sizeBytes = 216_000, bitrate = 192_000)
    private lateinit var source: File

    @Before
    fun setUp() {
        MediaEditorViewModel.personalsDir(context).deleteRecursively()
        source = File(AddResourceActivity.newStagingDir(context), "talk.mp3").apply { writeText("audio") }
        coEvery { probe.read(any()) } returns info
        coEvery { waveformReader.read(any(), any(), any(), any()) } returns listOf(0f, 1f)
        coEvery { exporter.export(any(), any(), any(), any()) } answers { secondArg<File>().writeText("cut") }
        coEvery { exporter.rewrap(any(), any()) } answers { secondArg<File>().writeText("m4a") }
        coEvery { userRepository.getUserModel() } returns UserEntity(id = "u1", name = "peta")
        coEvery { personalsRepository.personalTitleExists(any(), any()) } returns false
        coEvery { personalsRepository.savePersonalResource(any(), any(), any(), any(), any()) } returns Unit
    }

    private fun personalSource() = File(MediaEditorViewModel.personalsDir(context), "picked/talk.mp3").apply {
        parentFile?.mkdirs()
        writeText("audio")
    }

    private fun personalViewModel(file: File) = viewModel(
        handle = SavedStateHandle(mapOf(MediaEditorActivity.EXTRA_PATH to file.absolutePath, MediaEditorActivity.EXTRA_PERSONAL to true))
    )

    private fun viewModel(
        file: File = source, handle: SavedStateHandle = SavedStateHandle(mapOf(MediaEditorActivity.EXTRA_PATH to file.absolutePath))
    ) = MediaEditorViewModel(
        handle, context, probe, waveformReader, exporter, personalsRepository, userRepository, TestDispatcherProvider(mainDispatcherRule.testDispatcher)
    )

    private val MediaEditorViewModel.outcome get() = uiState.value.outcome

    @Test
    fun `an untouched clip goes on without being encoded`() = runTest {
        val viewModel = viewModel()
        viewModel.export()

        assertEquals(MediaEditorOutcome.Ready(source.absolutePath), viewModel.outcome)
        assertEquals(listOf(0f, 1f), viewModel.uiState.value.waveform)
        coVerify(exactly = 0) { exporter.export(any(), any(), any(), any()) }
    }

    @Test
    fun `a trimmed clip goes on as the encoded file and is not encoded twice`() = runTest {
        val viewModel = viewModel()
        viewModel.setTrim(2_000, 10_000)
        viewModel.export()

        val path = (viewModel.outcome as MediaEditorOutcome.Ready).path
        assertEquals("talk.m4a", File(path).name)
        assertEquals("cut", File(path).readText())
        assertEquals(9_000L, viewModel.uiState.value.clip?.plan?.endMs)

        viewModel.outcomeHandled()
        viewModel.export()
        assertEquals(MediaEditorOutcome.Ready(path), viewModel.outcome)
        coVerify(exactly = 1) { exporter.export(any(), any(), any(), any()) }
    }

    @Test
    fun `a raw aac recording is edited through its rewrapped copy`() = runTest {
        val recording = File(source.parentFile, "note.aac").apply { writeText("adts") }
        val viewModel = viewModel(recording)

        assertEquals("playable.m4a", viewModel.uiState.value.clip?.playableFile?.name)
        viewModel.export()
        assertEquals(MediaEditorOutcome.Ready(recording.absolutePath), viewModel.outcome)
    }

    @Test
    fun `an unreadable file goes to the form unchanged`() = runTest {
        coEvery { probe.read(any()) } returns null

        assertEquals(MediaEditorOutcome.NotEditable(source.absolutePath), viewModel().outcome)
    }

    @Test
    fun `a failed export reports it and allows another try`() = runTest {
        coEvery { exporter.export(any(), any(), any(), any()) } throws IOException("codec")
        val viewModel = viewModel()
        viewModel.setQuality(96)
        viewModel.export()

        assertEquals(MediaEditorOutcome.Failed, viewModel.outcome)
        assertNull(viewModel.uiState.value.exportProgress)
    }

    @Test
    fun `cancelling an export returns to editing`() = runTest {
        val started = CompletableDeferred<Unit>()
        coEvery { exporter.export(any(), any(), any(), any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }
        val viewModel = viewModel()
        viewModel.setQuality(96)
        viewModel.export()
        started.await()
        assertEquals(0, viewModel.uiState.value.exportProgress)

        viewModel.cancelExport()

        assertNull(viewModel.uiState.value.exportProgress)
        assertNull(viewModel.outcome)
    }

    @Test
    fun `choices survive process death`() = runTest {
        val handle = SavedStateHandle(mapOf(MediaEditorActivity.EXTRA_PATH to source.absolutePath))
        viewModel(handle = handle).apply {
            setTrim(2_000, 6_000)
            setQuality(128)
        }

        val clip = viewModel(handle = handle).uiState.value.clip

        assertEquals(128, clip?.quality)
        assertEquals(2_000L, clip?.plan?.startMs)
        assertEquals(6_000L, clip?.plan?.endMs)
    }

    @Test
    fun `closing removes the staged source and the encoded copy`() = runTest {
        val viewModel = viewModel()
        viewModel.setQuality(96)
        viewModel.export()
        val output = File((viewModel.outcome as MediaEditorOutcome.Ready).path)
        assertTrue(output.exists())

        viewModel.deleteWorkFiles()

        assertFalse(output.exists())
        assertFalse(source.exists())
    }

    @Test
    fun `a trimmed personal outlives the editor and replaces the picked copy`() = runTest {
        val picked = personalSource()
        val path = slot<String>()
        coEvery { personalsRepository.savePersonalResource("Talk", "u1", "peta", capture(path), "Notes") } returns Unit
        val viewModel = personalViewModel(picked)
        viewModel.setTrim(2_000, 6_000)
        viewModel.saveToPersonals("Talk", "Notes")
        assertEquals(MediaEditorOutcome.SavedToPersonals, viewModel.outcome)

        viewModel.deleteWorkFiles()

        assertEquals("cut", File(path.captured).readText())
        assertEquals("talk.m4a", File(path.captured).name)
        assertFalse(picked.exists())
    }

    @Test
    fun `an untouched personal keeps the picked file`() = runTest {
        val picked = personalSource()
        val viewModel = personalViewModel(picked)
        viewModel.saveToPersonals("Talk", "")
        viewModel.deleteWorkFiles()

        assertTrue(picked.exists())
        coVerify { personalsRepository.savePersonalResource("Talk", "u1", "peta", picked.absolutePath, "") }
    }

    @Test
    fun `leaving without saving removes the picked personal but never a recording outside the app`() = runTest {
        val picked = personalSource()
        val recording = File(context.filesDir, "Music/note.mp3").apply {
            parentFile?.mkdirs()
            writeText("audio")
        }

        personalViewModel(picked).deleteWorkFiles()
        personalViewModel(recording).deleteWorkFiles()

        assertFalse(picked.exists())
        assertTrue(recording.exists())
    }

    @Test
    fun `an unreadable personal is kept for the dialog`() = runTest {
        coEvery { probe.read(any()) } returns null
        val picked = personalSource()
        val viewModel = personalViewModel(picked)

        assertEquals(MediaEditorOutcome.NotEditable(picked.absolutePath), viewModel.outcome)
        viewModel.deleteWorkFiles()
        assertTrue(picked.exists())
    }

    @Test
    fun `a used personal title is refused before encoding`() = runTest {
        coEvery { personalsRepository.personalTitleExists("Talk", "u1") } returns true
        val viewModel = personalViewModel(personalSource())
        viewModel.setQuality(96)
        viewModel.saveToPersonals("Talk", "")

        assertEquals(MediaEditorOutcome.TitleExists, viewModel.outcome)
        coVerify(exactly = 0) { exporter.export(any(), any(), any(), any()) }
    }

    @Test
    fun `a failed personal save leaves no stray file`() = runTest {
        coEvery { personalsRepository.savePersonalResource(any(), any(), any(), any(), any()) } throws IOException("db")
        val picked = personalSource()
        val viewModel = personalViewModel(picked)
        viewModel.setQuality(96)
        viewModel.saveToPersonals("Talk", "")

        assertEquals(MediaEditorOutcome.Failed, viewModel.outcome)
        assertEquals(listOf(picked.parentFile), MediaEditorViewModel.personalsDir(context).listFiles()?.toList())
    }
}
