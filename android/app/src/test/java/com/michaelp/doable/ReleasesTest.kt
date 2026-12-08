package com.michaelp.doable

import com.michaelp.doable.update.AppRelease
import com.michaelp.doable.update.Releases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private val base = "https://github.com/michael-pocock/Do-able/releases/download/v0.24.0/"

    @Test
    fun readsTheApkOfTheLatestRelease() {
        val json = """{"tag_name":"v0.24.0","assets":[
            {"name":"notes.txt","browser_download_url":"${base}notes.txt"},
            {"name":"doable-0.24.0.apk","browser_download_url":"${base}doable-0.24.0.apk","digest":"sha256:abc123"}]}"""
        assertEquals(AppRelease("0.24.0", "${base}doable-0.24.0.apk", "abc123"), Releases.parse(json))
    }

    @Test
    fun ignoresReleasesWithoutAnApkFromThisRepository() {
        assertNull(Releases.parse("""{"tag_name":"v0.24.0","assets":[]}"""))
        assertNull(Releases.parse("""{"tag_name":"v0.24.0","assets":[{"name":"x.apk","browser_download_url":"https://example.com/x.apk"}]}"""))
        assertNull(Releases.parse("""{"tag_name":"nightly","assets":[{"name":"x.apk","browser_download_url":"${base}x.apk"}]}"""))
        assertNull(Releases.parse("not json"))
    }

    @Test
    fun comparesVersionsByNumber() {
        assertTrue(Releases.isNewer("0.24.0", "0.23.0"))
        assertTrue(Releases.isNewer("0.100.0", "0.99.9"))
        assertTrue(Releases.isNewer("1.0.0", "0.99.0"))
        assertFalse(Releases.isNewer("0.23.0", "0.23.0"))
        assertFalse(Releases.isNewer("0.22.0", "0.23.0"))
        assertFalse(Releases.isNewer("junk", "0.23.0"))
    }
}
