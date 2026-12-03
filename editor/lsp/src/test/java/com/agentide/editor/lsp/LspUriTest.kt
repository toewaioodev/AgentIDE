package com.agentide.editor.lsp

import org.junit.Assert.assertEquals
import org.junit.Test

/** URI canonicalisation (v0.23.13): the sent URI, the echoed URI and the lookup key must agree. */
class LspUriTest {

    @Test
    fun `raw space becomes percent-encoded`() {
        assertEquals(
            "file:///work/My%20App/src/main.py",
            normalizeFileUri("file:///work/My App/src/main.py"),
        )
    }

    @Test
    fun `already-encoded URI is unchanged`() {
        assertEquals(
            "file:///work/My%20App/src/main.py",
            normalizeFileUri("file:///work/My%20App/src/main.py"),
        )
    }

    @Test
    fun `plain ASCII URI is unchanged`() {
        assertEquals(
            "file:///work/MyApp/src/main.py",
            normalizeFileUri("file:///work/MyApp/src/main.py"),
        )
    }

    @Test
    fun `file colon form normalises to file double-slash`() {
        assertEquals(
            "file:///work/My%20App/src/main.py",
            normalizeFileUri("file:/work/My App/src/main.py"),
        )
    }

    @Test
    fun `plus stays a plus and hash is encoded`() {
        assertEquals(
            "file:///work/a+b%23c.py",
            normalizeFileUri("file:///work/a+b#c.py"),
        )
    }

    @Test
    fun `non-ASCII round-trips through encode and decode`() {
        val uri = normalizeFileUri("file:///work/မြန်မာ/main.py")
        assertEquals("file:///work/%E1%80%99%E1%80%BC%E1%80%94%E1%80%BA%E1%80%99%E1%80%AC/main.py", uri)
        assertEquals(
            "/work/မြန်မာ/main.py",
            decodeUriPath(uri.removePrefix("file://")),
        )
    }

    @Test
    fun `decode turns percent-encoding back into the disk path`() {
        assertEquals(
            "/work/My App/src/main.py",
            decodeUriPath("/work/My%20App/src/main.py"),
        )
    }
}
