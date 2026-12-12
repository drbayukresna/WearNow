package com.wearos.ancsbridge.ota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaUpdateManagerTest {

    @Test
    fun `versionCode comparison prefers higher remote versionCode`() {
        assertTrue(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 1,
                currentVersionName = "1.0.0",
                remoteVersionCode = 2,
                remoteVersionName = "1.0.0"
            )
        )
        assertFalse(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 5,
                currentVersionName = "1.0.0",
                remoteVersionCode = 5,
                remoteVersionName = "2.0.0"
            )
        )
        assertFalse(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 5,
                currentVersionName = "1.2.0",
                remoteVersionCode = 3,
                remoteVersionName = "2.0.0"
            )
        )
    }

    @Test
    fun `semver fallback compares dotted segments correctly`() {
        assertTrue(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 1,
                currentVersionName = "1.0.0",
                remoteVersionCode = null,
                remoteVersionName = "v1.1.0"
            )
        )
        assertTrue(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 1,
                currentVersionName = "v1.9",
                remoteVersionCode = null,
                remoteVersionName = "v1.10"
            )
        )
        assertFalse(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 1,
                currentVersionName = "1.2.0",
                remoteVersionCode = null,
                remoteVersionName = "v1.2.0-beta"
            )
        )
        assertFalse(
            OtaUpdateManager.isRemoteNewer(
                currentVersionCode = 1,
                currentVersionName = "2.0.0",
                remoteVersionCode = null,
                remoteVersionName = "1.9.9"
            )
        )
    }

    @Test
    fun `parseManifestJson handles valid and partial manifests`() {
        val fullJson = """
            {
              "versionCode": 4,
              "versionName": "1.3.0",
              "apkAssetName": "wearnow-wearos-v1.3.0.apk",
              "sha256": "abc123",
              "changelog": "Perbaikan OTA"
            }
        """.trimIndent()
        val full = OtaUpdateManager.parseManifestJson(fullJson)
        assertNotNull(full)
        assertEquals(4, full!!.versionCode)
        assertEquals("1.3.0", full.versionName)
        assertEquals("wearnow-wearos-v1.3.0.apk", full.apkAssetName)
        assertEquals("abc123", full.sha256)
        assertEquals("Perbaikan OTA", full.changelog)

        val partialJson = """{"versionName":"1.1.0"}"""
        val partial = OtaUpdateManager.parseManifestJson(partialJson)
        assertNotNull(partial)
        assertNull(partial!!.versionCode)
        assertEquals("1.1.0", partial.versionName)
        assertNull(partial.sha256)

        assertNull(OtaUpdateManager.parseManifestJson("not-json"))
    }
}
