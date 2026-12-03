package com.agentide.feature.editor

import com.agentide.core.common.settings.AppSettings
import com.agentide.core.database.EditorTabEntity
import com.agentide.core.database.ProjectEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Markdown preview (v0.25.0, Ko): detection + the per-file
 * Edit / Preview toggle. Markwon rendering itself needs
 * Android, so there is deliberately no JVM test for it — the
 * composable falls back to raw text on a parse failure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MarkdownPreviewTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var service: FakeWorkspaceService
    private lateinit var settings: FakeSettingsRepository
    private lateinit var projectDao: FakeProjectDao
    private lateinit var tabDao: FakeEditorTabDao

    private val project = ProjectEntity(
        id = "p1", name = "Test", rootPath = "/fake/Test", createdAtMs = 0, lastOpenedAtMs = 0,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        service = FakeWorkspaceService()
        settings = FakeSettingsRepository(AppSettings(currentProjectId = "p1", autoSave = false))
        projectDao = FakeProjectDao()
        projectDao.seed(listOf(project))
        tabDao = FakeEditorTabDao()
        service.files["README.md"] = "# Hello\n\nSome text."
        service.files["NOTES.markdown"] = "# Notes"
        service.files["main.kt"] = "fun main() {}"
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm(vararg tabs: EditorTabEntity) =
        EditorViewModel(
            projectDao, tabDao, settings, service, EditorNavigation(),
            FakeCodeFormatter(), FakeLspProcessFactory(),
            LanguagePackStore(
                packsDir = java.nio.file.Files.createTempDirectory("langpacks-md-test").toFile(),
                downloader = { com.agentide.core.common.Result.Failure(com.agentide.core.common.AppError.Unknown("No network in tests.")) },
                registrar = { _, _ -> },
            ),
        ).also { tabDao.seed(tabs.toList()) }

    private fun tab(path: String) = EditorTabEntity(
        id = "p1:$path", projectId = "p1", filePath = path, isActive = true,
    )

    @Test
    fun `md and markdown extensions are detected`() {
        assertTrue(isMarkdownFile("README.md"))
        assertTrue(isMarkdownFile("NOTES.markdown"))
        assertTrue(isMarkdownFile("docs/Guide.MD"))
        assertFalse(isMarkdownFile("main.kt"))
        assertFalse(isMarkdownFile("README.mdx"))
        assertFalse(isMarkdownFile("README.md.bak"))
        assertFalse(isMarkdownFile("noext"))
    }

    @Test
    fun `toggle flips preview for a markdown file`() = runTest(testDispatcher) {
        val vm = createVm(tab("README.md"))
        advanceUntilIdle()
        assertEquals("# Hello\n\nSome text.", vm.text.value)
        assertFalse(vm.markdownPreview.value)

        vm.toggleMarkdownPreview()
        assertTrue(vm.markdownPreview.value)

        vm.toggleMarkdownPreview()
        assertFalse(vm.markdownPreview.value)
    }

    @Test
    fun `toggle is a no-op for a non-markdown file`() = runTest(testDispatcher) {
        val vm = createVm(tab("main.kt"))
        advanceUntilIdle()
        assertEquals("fun main() {}", vm.text.value)

        vm.toggleMarkdownPreview()
        assertFalse(vm.markdownPreview.value)
    }

    @Test
    fun `preview mode is remembered per file`() = runTest(testDispatcher) {
        val vm = createVm(tab("README.md"))
        advanceUntilIdle()
        vm.toggleMarkdownPreview()
        assertTrue(vm.markdownPreview.value)

        // Switch to another markdown file: it starts in Edit.
        vm.openFile("NOTES.markdown")
        advanceUntilIdle()
        assertEquals("# Notes", vm.text.value)
        assertFalse(vm.markdownPreview.value)

        // Back to the first file: its Preview mode is restored.
        vm.openFile("README.md")
        advanceUntilIdle()
        assertTrue(vm.markdownPreview.value)
    }
}
