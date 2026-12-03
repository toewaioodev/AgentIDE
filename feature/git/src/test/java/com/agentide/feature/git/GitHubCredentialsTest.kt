package com.agentide.feature.git

import com.agentide.core.common.Result
import com.agentide.core.common.settings.AppSettings
import com.agentide.runtime.manager.ProcessResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GitHub credentials (v0.25.0, Ko). No real token anywhere in
 * this file — the "tokens" are obviously fake strings.
 */
class GitHubCredentialsTest {

    @Test
    fun `unreserved characters pass through unencoded`() {
        assertEquals(
            "ghp_AbC123-._~",
            encodeUserInfoComponent("ghp_AbC123-._~"),
        )
    }

    @Test
    fun `space encodes as percent-20 not plus`() {
        assertEquals("a%20b", encodeUserInfoComponent("a b"))
    }

    @Test
    fun `userinfo metacharacters are encoded`() {
        // :, /, @, ?, #, %, + would all break (or leak through)
        // the https://user:token@github.com line unencoded.
        assertEquals(
            "ghp_A%2FB%40C%3FD%23E%25F%2BG%3AH",
            encodeUserInfoComponent("ghp_A/B@C?D#E%F+G:H"),
        )
    }

    @Test
    fun `non-ascii encodes as utf-8 percent triples`() {
        assertEquals("%C3%A9", encodeUserInfoComponent("é"))
    }

    @Test
    fun `credentials line is plain for plain values`() {
        assertEquals(
            "https://kotoe:ghp_faketoken123@github.com",
            buildGitCredentialsLine("kotoe", "ghp_faketoken123"),
        )
    }

    @Test
    fun `credentials line encodes a token with special characters`() {
        assertEquals(
            "https://user:ghp_A%2FB%40C@github.com",
            buildGitCredentialsLine("user", "ghp_A/B@C"),
        )
    }

    @Test
    fun `write script uses the env var and chmod 600`() {
        val script = gitCredentialsWriteScript()
        assertTrue(script.contains("\$$GIT_CREDENTIALS_ENV_VAR"))
        assertTrue(script.contains(GIT_CREDENTIALS_FILE))
        assertTrue(script.contains("chmod 600"))
    }

    @Test
    fun `configure writes credentials through env never argv`() = runTest {
        val runner = FakeGitRunner { ok("") }
        val repo = GitRepository(runner, FakeSettingsRepository())
        val result = repo.configureGitHubCredentials("kotoe", "ghp_A/B@C")
        assertTrue(result is Result.Success)
        // First: the store helper is configured globally.
        assertEquals(
            listOf("git", "config", "--global", "credential.helper", "store"),
            runner.commands[0],
        )
        // Then: the file is written by sh from the env var.
        val write = runner.commands[1]
        assertEquals("sh", write[0])
        assertEquals("-c", write[1])
        assertTrue(write[2].contains(GIT_CREDENTIALS_FILE))
        val env = runner.envs[1]
        assertEquals(
            "https://kotoe:ghp_A%2FB%40C@github.com",
            env[GIT_CREDENTIALS_ENV_VAR],
        )
        // The token appears nowhere in any argv.
        assertFalse(runner.commands.flatten().any { it.contains("ghp_") })
    }

    @Test
    fun `configure with a blank token removes the credentials file`() = runTest {
        val runner = FakeGitRunner { ok("") }
        val repo = GitRepository(runner, FakeSettingsRepository())
        val result = repo.configureGitHubCredentials("kotoe", "   ")
        assertTrue(result is Result.Success)
        assertTrue(runner.commands.any { command ->
            command.any { arg -> arg.contains("rm -f") && arg.contains(GIT_CREDENTIALS_FILE) }
        })
        assertFalse(runner.envs.any { it.containsKey(GIT_CREDENTIALS_ENV_VAR) })
    }

    @Test
    fun `identity is set only where it is empty`() = runTest {
        val runner = FakeGitRunner { command ->
            when {
                // user.name is unset (git exits 1, empty output)…
                command == listOf("git", "config", "--global", "user.name") ->
                    ProcessResult(1, "", "")
                // …but user.email is already set.
                command == listOf("git", "config", "--global", "user.email") ->
                    ok("existing@example.com\n")
                else -> ok("")
            }
        }
        val repo = GitRepository(runner, FakeSettingsRepository())
        val result = repo.ensureGitIdentity("Ko Toe", "ko@example.com")
        assertTrue(result is Result.Success)
        assertTrue(
            "unset name must be set",
            runner.commands.contains(listOf("git", "config", "--global", "user.name", "Ko Toe")),
        )
        assertFalse(
            "existing email must not be overwritten",
            runner.commands.any { it.contains("ko@example.com") },
        )
    }

    @Test
    fun `blank identity fields issue no commands`() = runTest {
        val runner = FakeGitRunner { ok("") }
        val repo = GitRepository(runner, FakeSettingsRepository())
        assertTrue(repo.ensureGitIdentity("", "  ") is Result.Success)
        assertTrue(runner.commands.isEmpty())
    }

    @Test
    fun `a config read failure fails honestly`() = runTest {
        val runner = FakeGitRunner { failed("fatal: bad config") }
        val repo = GitRepository(runner, FakeSettingsRepository())
        assertTrue(repo.ensureGitIdentity("Ko Toe", "") is Result.Failure)
    }

    @Test
    fun `commit applies the saved identity first when missing`() = runTest {
        val settings = FakeSettingsRepository(
            AppSettings(gitUserName = "Ko Toe", gitUserEmail = "ko@example.com"),
        )
        val runner = FakeGitRunner { command ->
            when {
                command == listOf("git", "config", "--global", "user.name") ->
                    ProcessResult(1, "", "")
                command == listOf("git", "config", "--global", "user.email") ->
                    ProcessResult(1, "", "")
                else -> ok("")
            }
        }
        val repo = GitRepository(runner, settings)
        val result = repo.commit("/fake/Test", "first commit")
        assertTrue(result is Result.Success)
        val commitIndex = runner.commands.indexOfFirst { it.contains("commit") }
        val nameSetIndex = runner.commands.indexOfFirst {
            it == listOf("git", "config", "--global", "user.name", "Ko Toe")
        }
        val emailSetIndex = runner.commands.indexOfFirst {
            it == listOf("git", "config", "--global", "user.email", "ko@example.com")
        }
        assertTrue(commitIndex > 0)
        assertTrue(nameSetIndex in 0..<commitIndex)
        assertTrue(emailSetIndex in 0..<commitIndex)
    }
}
