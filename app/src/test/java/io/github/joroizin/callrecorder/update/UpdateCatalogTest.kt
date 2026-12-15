package io.github.joroizin.callrecorder.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCatalogTest {
    @Test fun `historical and draft releases are ignored and prereleases are supported`() {
        val legacy = JSONObject().put("draft", false).put("assets", JSONArray())
        val draft = release("v100", 100).put("draft", true)
        val seen = mutableListOf<String>()
        val releases = JSONArray().put(legacy).put(draft).put(release("v6", 6))
        val options = readReleasePage(releases) { seen += it; marker(6).toString() }
        assertEquals(1, seen.size)
        assertEquals(6L, selectUpdate(options, 5)?.code)
        assertNull(selectUpdate(options, 6))
    }

    @Test fun `highest code wins regardless of sorting or tag`() {
        val releases = JSONArray().put(release("v999", 6)).put(release("v1", 7))
        val options = readReleasePage(releases) { marker(if ("/v999/" in it) 6 else 7).toString() }
        assertEquals("v1", selectUpdate(options, 5)?.tag)
        assertNull(selectUpdate(options, 8))
    }

    @Test(expected = BadUpdate::class) fun `duplicate codes are rejected`() {
        val releases = JSONArray().put(release("v6", 6)).put(release("v7", 6))
        selectUpdate(readReleasePage(releases) { marker(6).toString() }, 5)
    }

    @Test(expected = BadUpdate::class) fun `wrong package is rejected`() {
        readReleasePage(JSONArray().put(release("v6", 6))) { marker(6).put("packageName", "another.app").toString() }
    }

    @Test(expected = BadUpdate::class) fun `digest mismatch is rejected`() {
        readReleasePage(JSONArray().put(release("v6", 6))) { marker(6).put("sha256", "b".repeat(64)).toString() }
    }

    @Test(expected = BadUpdate::class) fun `URLs outside the fork are rejected before requesting them`() {
        val release = release("v6", 6)
        release.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://other.example/$MARKER")
        readReleasePage(JSONArray().put(release)) { error("must not fetch") }
    }

    private fun release(tag: String, code: Int): JSONObject {
        fun asset(name: String, size: Long) = JSONObject().put("name", name).put("size", size)
            .put("state", "uploaded").put("browser_download_url", "https://github.com/$FORK_REPO/releases/download/$tag/$name")
        return JSONObject().put("draft", false).put("prerelease", true).put("tag_name", tag)
            .put("assets", JSONArray().put(asset(MARKER, 200)).put(asset("call-recorder-fork-$code.apk", 99).put("digest", "sha256:$digest")))
    }

    private fun marker(code: Int) = JSONObject().put("schema", 1).put("packageName", FORK_PACKAGE)
        .put("versionCode", code).put("versionName", "1.3-fork.$code").put("asset", "call-recorder-fork-$code.apk")
        .put("sha256", digest).put("size", 99)

    private val digest = "a".repeat(64)
}
