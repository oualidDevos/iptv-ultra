package ultra.core

import kotlin.test.*

class CopiesTest {
    private var n = 0
    private fun ch(name: String, group: String = "FR | GENERAL", epg: String = "") = Item("i${n++}", name, "http://h/$n", group = group, epgId = epg)
    private fun copies(all: List<Item>, i: Int = 0) = Copies(all).of(all[i]).map { it.name }

    @Test fun findsOtherQualitiesClosestFirst() {
        val all = listOf(ch("FR: TF1 FHD"), ch("FR: TF1 SD"), ch("FR: TF1 HD"), ch("FR: TF1 ᶠᴴᴰ"), ch("FR: TF1 HEVC FHD"), ch("FR: TF1"), ch("FR: TF1 4K"), ch("FR: TF1 Séries Films HD"), ch("BE: TF1 HD"), ch("FR: TF1+1 HD"))
        assertEquals(listOf("FR: TF1 ᶠᴴᴰ", "FR: TF1 HEVC FHD", "FR: TF1 HD", "FR: TF1", "FR: TF1 SD"), copies(all))
        // From the lightest, the heavier ones come last.
        assertEquals("FR: TF1", copies(all, 1).first())
    }

    @Test fun keepsChannelsApart() {
        for ((a, b) in listOf("beIN Sports 1 HD" to "beIN Sports 2 HD", "Canal+ HD" to "Canal HD", "BBC One" to "BBC One +1", "Sky UHD 1" to "Sky 1", "HD" to "FHD", "### 4K ###" to "*** HD ***", "Sport TV 1" to "Sport TV 11", "Film4" to "Film"))
            assertEquals(emptyList(), copies(listOf(ch(a), ch(b))), "$a, $b")
        assertEquals(listOf("beIN SPORTS FHD 1"), copies(listOf(ch("beIN Sports HD 1"), ch("beIN SPORTS FHD 1"), ch("beIN Sports HD 2"))))
        assertEquals(listOf("TF1HD"), copies(listOf(ch("TF1 H.265 50 FPS"), ch("TF1HD"))))
    }

    @Test fun mindsTheCountry() {
        assertEquals(emptyList(), copies(listOf(ch("Sky Sport 1 HD", "Germany"), ch("Sky Sport 1 FHD", "Italy"))))
        assertEquals(emptyList(), copies(listOf(ch("Sky Sport 1 HD", "Sport", "SkySport1.de"), ch("Sky Sport 1 FHD", "Sport", "SkySport1.it"))))
        assertEquals(emptyList(), copies(listOf(ch("TNT Sports HD", "UK Sport"), ch("TNT Sports FHD", "BR Sport"))))
        assertEquals(1, copies(listOf(ch("Sky Sport 1 HD", "A", "SkySport1.de"), ch("Sky Sport 1 FHD", "B", "SkySport1HD.de"))).size)
        assertEquals(1, copies(listOf(ch("TF1 HD", "France HD"), ch("TF1 FHD", "France FHD"))).size)
        assertEquals(1, copies(listOf(ch("TF1 HD", "FR SPORT"), ch("TF1 FHD", "FR | GENERAL"))).size)
        // 4K only when the guide says it is the same.
        assertEquals(1, copies(listOf(ch("TF1 HD", epg = "TF1.fr"), ch("TF1 4K", epg = "TF1.fr"))).size)
    }

    @Test fun ignoresTheSameStream() { val a = ch("TF1 HD"); assertEquals(emptyList(), copies(listOf(a, ch("TF1 FHD").copy(url = a.url)))) }
}
