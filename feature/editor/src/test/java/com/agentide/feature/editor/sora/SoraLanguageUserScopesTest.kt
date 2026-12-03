package com.agentide.feature.editor.sora

import com.agentide.feature.editor.LanguagePackCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The runtime user-scope map (v0.24.0): an installed pack
 * resolves through [SoraLanguage.scopeForFileName], unknown
 * extensions stay null, and the built-ins are untouched —
 * Rust / Go are built in, so .rs/.go files must NEVER offer
 * an install (the banner stays hidden for them).
 *
 * The map is process-wide, so every test that registers a
 * pack clears it afterwards.
 */
class SoraLanguageUserScopesTest {

    @After
    fun tearDown() {
        SoraLanguage.clearUserScopesForTest()
    }

    @Test
    fun `installed lua pack resolves by extension`() {
        assertNull(SoraLanguage.scopeForFileName("x.lua"))
        SoraLanguage.registerUserPack(LanguagePackCatalog.packForId("lua")!!)
        assertEquals("source.lua", SoraLanguage.scopeForFileName("x.lua"))
        assertEquals("source.lua", SoraLanguage.scopeForFileName("src/deep/x.LUA"))
    }

    @Test
    fun `installed docker pack resolves by exact filename`() {
        assertNull(SoraLanguage.scopeForFileName("Dockerfile"))
        SoraLanguage.registerUserPack(LanguagePackCatalog.packForId("docker")!!)
        assertEquals("source.dockerfile", SoraLanguage.scopeForFileName("Dockerfile"))
        assertEquals("source.dockerfile", SoraLanguage.scopeForFileName("src/Dockerfile"))
        assertEquals("source.dockerfile", SoraLanguage.scopeForFileName("x.dockerfile"))
    }

    @Test
    fun `installed make pack resolves by exact filename`() {
        SoraLanguage.registerUserPack(LanguagePackCatalog.packForId("make")!!)
        assertEquals("source.makefile", SoraLanguage.scopeForFileName("Makefile"))
        assertEquals("source.makefile", SoraLanguage.scopeForFileName("x.mk"))
    }

    @Test
    fun `unknown extensions still resolve to null`() {
        SoraLanguage.registerUserPack(LanguagePackCatalog.packForId("lua")!!)
        assertNull(SoraLanguage.scopeForFileName("x.zzz"))
        assertNull(SoraLanguage.scopeForFileName("README"))
        assertNull(SoraLanguage.scopeForFileName("x.yaml"))
    }

    @Test
    fun `rust and go resolve to their built-in scopes`() {
        // Ko's priority languages: already in the APK assets,
        // never in the download catalog, never offered.
        assertEquals("source.rust", SoraLanguage.scopeForFileName("main.rs"))
        assertEquals("source.go", SoraLanguage.scopeForFileName("main.go"))
    }
}
