package ultra.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A version of the app that can be downloaded. */
data class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String) {
    fun isNewerThan(other: String): Boolean {
        val a = parts(version)
        val b = parts(other)
        for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 }); if (d != 0) return d > 0 }
        return false
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private fun parts(v: String) = v.trim().removePrefix("v").split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

        /** Reads GitHub's description of a release. Null when there is no app in it, or no way to check that app. */
        fun read(text: String): Release? {
            val r = json.decodeFromString(Page.serializer(), text)
            val file = r.assets.firstOrNull { it.name.endsWith(".apk") && it.url.startsWith("https://") && it.digest.startsWith("sha256:") } ?: return null
            return Release(r.tag.trim().removePrefix("v"), r.body.replace("\r", "").trim(), file.url, file.size, file.digest.removePrefix("sha256:").lowercase())
        }
    }

    @Serializable
    private class Page(@SerialName("tag_name") val tag: String, val body: String = "", val assets: List<Asset> = emptyList())
    @Serializable
    private class Asset(val name: String = "", val size: Long = 0, val digest: String = "", @SerialName("browser_download_url") val url: String = "")
}
