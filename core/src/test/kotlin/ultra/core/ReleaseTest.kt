package ultra.core

import kotlin.test.*

class ReleaseTest {
    private fun page(asset: String) = """{"tag_name":"v0.15","name":"x","body":null,"draft":false,"assets":[{"name":"notes.txt","size":1,"digest":null,"browser_download_url":"https://github.com/n"},$asset]}"""

    @Test fun readsARelease() {
        val r = Release.read(page("""{"name":"iptv-ultra-0.15.apk","size":17,"digest":"sha256:ABCD","browser_download_url":"https://github.com/a.apk"}"""))
        assertEquals(Release("0.15", "", "https://github.com/a.apk", 17, "abcd"), r)
        // What can't be checked is not offered.
        assertNull(Release.read(page("""{"name":"a.apk","size":17,"digest":null,"browser_download_url":"https://github.com/a.apk"}""")))
        assertNull(Release.read(page("""{"name":"a.apk","size":17,"digest":"sha256:ab","browser_download_url":"http://github.com/a.apk"}""")))
    }

    @Test fun comparesVersions() {
        fun newer(a: String, b: String) = Release(a, "", "", 0, "").isNewerThan(b)
        assertTrue(newer("0.15", "0.14") && newer("0.100", "0.99") && newer("1.0", "0.14") && newer("0.14.1", "0.14"))
        assertFalse(newer("0.14", "0.14") || newer("0.9", "0.14") || newer("0.14.0", "0.14") || newer("", "0.14"))
    }
}
