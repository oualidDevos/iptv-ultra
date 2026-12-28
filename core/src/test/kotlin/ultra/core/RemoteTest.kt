package ultra.core

import kotlin.test.*

class RemoteTest {
    private var phones = emptyList<Paired>()
    private val done = ArrayList<String>()
    private fun desk() = RemoteDesk({ phones }, { phones += it; RemoteView(id = "tv1", name = "Living room") }) { _, it -> done += "${it.act} ${it.text}"; RemoteView(title = "News", field = RemoteField(1, "Search", "a")) }
    private var tv = desk()
    private val sent = ArrayList<Pair<String, String>>()
    private fun line() = RemoteLine { to, body ->
        sent += to to body
        val path = to.substringAfter('/')
        tv.answer(if (path.endsWith("pair")) "" else path.removePrefix("r/"), body) ?: "no"
    }

    @Test fun pairsAndControls() {
        val key = Seal.newKey(); assertTrue(Seal.isKey(key))
        val line = line()
        assertNull(line.pair("192.168.1.5:8898/abcde", key, "Phone")) // no code on screen
        tv.offer = key
        assertNull(line.pair("192.168.1.5:8898/abcde", Seal.newKey(), "Phone")) // another code
        val me = assertNotNull(line.pair("192.168.1.5:8898/abcde", key, "Phone"))
        assertEquals(listOf("Living room", "tv1", "192.168.1.5:8898"), listOf(me.name, me.tvId, me.address)); assertEquals("Phone", phones.single().name)
        assertNotEquals(key, me.key) // the one in the code is of no use any more
        assertNull(line().pair("192.168.1.5:8898/abcde", key, "Other")) // it works once
        assertEquals("News", line.ask(me, "key", "up")?.title); line.ask(me, "type", "é ok")
        assertEquals(listOf("key up", "type é ok"), done)
        assertTrue(sent.none { "Phone" in it.second || "type" in it.second })
    }

    @Test fun aCodeCanBeTyped() {
        val c = assertNotNull(ShortCode.of("192.168.1.237")); assertEquals(237, c.last)
        assertTrue(Regex("(\\w{4} ){2}\\w{4}").matches(c.shown))
        val same = assertNotNull(ShortCode.read(" " + c.shown.lowercase().replace('0', 'o').replace('1', 'l')))
        assertEquals(237, same.last); assertEquals(c.key(), same.key()); assertTrue(Seal.isKey(c.key()))
        assertNull(ShortCode.read(c.text.drop(1))); assertNull(ShortCode.read("UUUUUUUUUUUU")); assertNull(ShortCode.of("fe80::1"))
        tv.offer = Seal.newKey(); tv.typed = c.key()
        assertNotNull(line().pair("192.168.1.237:8898", same.key(), "Phone"))
        assertNull(tv.offer); assertNull(tv.typed)
    }

    @Test fun refusesOthersAndRepeats() {
        tv.offer = Seal.newKey(); val line = line()
        val me = line.pair("x/abcde", tv.offer!!, "Phone")!!
        line.ask(me, "key", "ok")
        val (to, body) = sent.last()
        // The same message again does nothing, also after the TV was started again.
        tv.answer(to.substringAfter("r/"), body); tv = desk(); tv.answer(to.substringAfter("r/"), body)
        assertEquals(listOf("key ok"), done)
        // The phone notices the new start by itself, and so does a phone that was started again.
        assertNotNull(line.ask(me, "key", "up")); assertNotNull(line().ask(me, "key", "down")); assertEquals(listOf("key ok", "key up", "key down"), done)
        assertNull(line.ask(me.copy(key = Seal.newKey()), "key", "ok")); assertNull(tv.answer("nobody", body)); assertNull(tv.answer(me.id.substringBefore('/'), "junk?"))
        phones = emptyList(); assertNull(line.ask(me, "key", "ok")); assertEquals(3, done.size)
    }
}
