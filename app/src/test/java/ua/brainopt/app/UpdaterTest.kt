package ua.brainopt.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdaterTest {
    @Test fun versionsCompareNumerically() {
        assertTrue(Updater.isNewer("1.10", "1.9"))
        assertTrue(Updater.isNewer("1.1", "1.0"))
        assertTrue(Updater.isNewer("2", "1.9.9"))
        assertFalse(Updater.isNewer("1.1", "1.1"))
        assertFalse(Updater.isNewer("1.0", "1.0.1"))
    }

    @Test fun readsApkAssetFromRelease() {
        val r = Updater.parse(JSONObject("""{"tag_name":"v1.2","body":" Що нового ","draft":false,"prerelease":false,
            "assets":[{"name":"notes.txt","browser_download_url":"x"},
            {"name":"OptZamovlennya-1.2.apk","size":1500000,"browser_download_url":"https://github.com/a.apk",
             "digest":"sha256:${"ab".repeat(32)}"}]}"""))!!
        assertEquals("1.2", r.version); assertEquals("Що нового", r.notes)
        assertEquals("https://github.com/a.apk", r.apkUrl); assertEquals("ab".repeat(32), r.sha256)
    }

    @Test fun ignoresReleaseWithoutApkOrPrerelease() {
        assertNull(Updater.parse(JSONObject("""{"tag_name":"v2","assets":[]}""")))
        assertNull(Updater.parse(JSONObject("""{"tag_name":"v2","prerelease":true,"assets":[{"name":"a.apk"}]}""")))
    }

    @Test fun updateNeedsTheSameKeyOrItsConfirmedSuccessor() {
        fun ok(installed: Set<String>, update: Set<String>, history: Set<String> = update) = Updater.sameSigner(installed, update, history)
        assertTrue(ok(setOf("a"), setOf("a"))); assertFalse(ok(setOf("a"), setOf("b")))
        assertTrue(ok(setOf("a"), setOf("b"), setOf("a", "b"))); assertFalse(ok(setOf("c"), setOf("b"), setOf("a", "b")))
        assertFalse(ok(setOf("a", "b"), setOf("a"))); assertFalse(ok(setOf("a"), setOf("a", "b"), emptySet()))
        // Підпис не прочитано: вирішує системний інсталятор.
        assertTrue(ok(setOf("a"), emptySet()))
    }
}
