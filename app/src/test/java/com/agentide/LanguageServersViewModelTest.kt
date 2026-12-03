package com.agentide

import com.agentide.core.common.AppError
import com.agentide.core.common.Result
import com.agentide.editor.lsp.LspOneShotResult
import com.agentide.editor.lsp.LspServerRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Language Servers page (v0.25.0, Ko): status mapping + registry shape. */
class LanguageServersViewModelTest {

    @Test
    fun `exit 0 means installed`() {
        assertEquals(
            ServerInstallStatus.INSTALLED,
            installStatusOf(Result.Success(LspOneShotResult(0, "/usr/local/bin/pyright", ""))),
        )
    }

    @Test
    fun `non-zero exit means not installed`() {
        assertEquals(
            ServerInstallStatus.NOT_INSTALLED,
            installStatusOf(Result.Success(LspOneShotResult(1, "", ""))),
        )
    }

    @Test
    fun `a failed check means unknown never guessed`() {
        assertEquals(
            ServerInstallStatus.UNKNOWN,
            installStatusOf(Result.Failure(AppError.Unknown("runtime down"))),
        )
    }

    @Test
    fun `the registry lists nine servers`() {
        assertEquals(9, LspServerRegistry.all.size)
    }

    @Test
    fun `every server has an install check`() {
        for (definition in LspServerRegistry.all) {
            assertEquals(
                "which",
                definition.installCheck.first(),
            )
        }
    }
}
