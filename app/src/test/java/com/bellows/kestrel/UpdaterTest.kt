package com.bellows.kestrel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {

    @Test fun newerPatchVersion() {
        assertTrue(Updater.isNewer("v1.1.2", "1.1.1"))
    }

    @Test fun sameVersionDifferentPrefix() {
        assertFalse(Updater.isNewer("1.1.1", "v1.1.1"))
    }

    @Test fun numericNotLexicalCompare() {
        assertTrue(Updater.isNewer("v1.10", "1.9"))
    }

    @Test fun missingComponentsCountAsZero() {
        assertFalse(Updater.isNewer("1.1.1", "1.1.1.0"))
    }

    @Test fun parseLatestPicksArm64Asset() {
        val json = """
            {"tag_name":"v1.1.2","body":"notes","assets":[
              {"name":"Kestrel-1.1.2-arm64.apk","size":10,"browser_download_url":"https://example.com/app.apk"},
              {"name":"README.md","size":99,"browser_download_url":"https://example.com/readme"}
            ]}
        """.trimIndent()
        val info = Updater.parseLatest(json)!!
        assertEquals("1.1.2", info.version)
        assertEquals("notes", info.notes)
        assertEquals("https://example.com/app.apk", info.apkUrl)
        assertEquals(10L, info.apkSizeBytes)
    }

    @Test fun parseLatestWithoutApkIsNull() {
        val json = """{"tag_name":"v1.1.2","assets":[{"name":"README.md","size":1,"browser_download_url":"https://example.com/r"}]}"""
        assertNull(Updater.parseLatest(json))
    }

    @Test fun parseLatestMalformedIsNull() {
        assertNull(Updater.parseLatest("{bad"))
    }
}