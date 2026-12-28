package ultra.core

import kotlin.test.*

class TmdbTest {
    private val sent = ArrayList<Pair<String, Map<String, String>>>()
    private fun tmdb(key: String = "k", language: String = "fr", answer: (String) -> String?) = Tmdb(key, language) { _, url, h, _ -> sent += url to h; answer(url)?.let { Answer(200, it) } ?: Answer(401, "") }
    private fun results(vararg r: String) = """{"results":[${r.joinToString(",")}]}"""

    @Test fun findsTheRightFilm() {
        val t = tmdb { url ->
            when {
                "/search/" in url -> results("""{"id":1,"title":"Matrix Fans","release_date":"1999-01-01"}""", """{"id":2,"title":"Matrix","original_title":"The Matrix","release_date":"1999-03-30"}""")
                "language=en-US" in url -> """{"id":2,"overview":"In English"}"""
                else -> """{"id":2,"overview":"","runtime":136,"vote_average":8.2,"genres":[{"name":"Action"}],"poster_path":"/p.jpg","backdrop_path":null,
"credits":{"cast":[{"name":"A","character":"Neo","profile_path":null}],"crew":[{"job":"Writer","name":"X"},{"job":"Director","name":"D"}]},
"videos":{"results":[{"site":"Vimeo","type":"Trailer","key":"no"},{"site":"YouTube","type":"Trailer","key":"en","iso_639_1":"en"},{"site":"YouTube","type":"Trailer","key":"fr","iso_639_1":"fr"}]},
"recommendations":{"results":[{"title":"Inception","original_title":"Inception"},{"title":"Le Prestige","original_title":"The Prestige"}]}}"""
            }
        }
        val e = t.find("FR - The Matrix (1999) [4K]", false)
        assertEquals(Extra(2, "In English", "Action", listOf(Person("A", "Neo")), "D", "", "8.2", "2 h 16 min", "https://image.tmdb.org/t/p/w500/p.jpg", "", "fr", listOf("Inception", "Le Prestige", "The Prestige")), e)
        assertTrue("query=The+Matrix" in sent[0].first && "year=1999" in sent[0].first && "language=fr-FR" in sent[0].first && "api_key=k" in sent[0].first)
        val d = Details(about = "x", genre = "y", tmdb = 2) + e
        assertEquals(listOf("In English", "Action", "A", "D", "fr"), listOf(d.about, d.genre, d.cast, d.director, d.trailer))
        assertEquals(Details("x"), Details("x") + Extra())
    }

    @Test fun ratherNothingThanTheWrongTitle() {
        assertEquals(0, tmdb { results("""{"id":1,"title":"Something Else","release_date":"2010-01-01"}""") }.find("Our Holiday (2022)", false).id)
        assertEquals(0, tmdb { results("""{"id":1,"title":"Something Else"}""") }.find("Our Holiday", false).id)
        assertEquals(0, tmdb { results() }.find("Our Holiday", false).id)
    }

    @Test fun looksUpSeriesAndUsesALongKey() {
        val long = "e".repeat(200)
        val e = tmdb(long, "ar") { url -> if ("/search/tv" in url) results("""{"id":9,"name":"Dark","first_air_date":"2017-12-01"}""") else """{"id":9,"overview":"نص","first_air_date":"2017-12-01","created_by":[{"name":"B"}]}""" }.find("DE - Dark S02", true)
        assertEquals("نص" to "B", e.about to e.director)
        assertTrue("query=Dark&" in sent[0].first && long !in sent[0].first); assertEquals("Bearer $long", sent[0].second["Authorization"])
        assertTrue("/tv/7?" in sent.apply { clear(); tmdb { """{"id":7}""" }.find("Any", true, 7) }.first().first)
        assertFailsWith<LoginException> { tmdb { null }.check() }
    }

    @Test fun findsRecommendedTitlesInTheList() {
        fun t(id: String, name: String) = Title(id, name, "", "", 0f)
        val taste = Taste(listOf(t("a", "FR - Le Prestige (2006)"), t("b", "EN - The Prestige"), t("c", "FR | Inception 4K"), t("d", "FR - Inception"), t("x", "FR - Matrix")))
        assertEquals(listOf("c", "a"), taste.named(listOf("Inception", "Le Prestige", "The Prestige"), "x"))
        assertEquals(listOf(3, 2), Taste.newest(listOf(1, 2, 3, 0), { it.toLong() }, { "n$it" }, 2))
    }
}
