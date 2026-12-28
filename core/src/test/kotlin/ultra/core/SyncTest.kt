package ultra.core

import kotlin.test.*

class SyncTest {
    /** A device with its own clock, which only changes the way the app does. */
    private class Device(var user: UserState, val clock: Long = 0) {
        fun change(at: Long, f: (UserState) -> UserState) { user = f(user).stamped(user, at + clock) }
        fun hello() = SyncHello(true, false, user.rev, user.syncSources(), user.syncPeople())
    }
    private var link = SyncLink(on = true)
    /** How many things went over, or -1 when there was nothing to say. */
    private fun sync(phone: Device, tv: Device, at: Long, between: () -> Unit = {}): Int {
        val (t, l) = phone.user.offer(link, tv.hello(), at + phone.clock) ?: return -1
        val (next, back) = tv.user.trade(t, at + tv.clock)
        tv.user = next
        between()
        val (mine, after) = phone.user.finish(l, t, back, at + phone.clock)
        phone.user = mine; link = after
        return t.packs.sumOf { it.entries.size } + back.packs.sumOf { it.entries.size }
    }

    private fun source(id: String) = Source(id, "Mine", SourceType.XTREAM, "http://tv.example", "me", "secret")
    private val phone = Device(UserState(sources = listOf(source("p"))))
    private val tv = Device(UserState(sources = listOf(source("t"))))
    private fun film(id: String) = Item(id, id, "http://tv.example/$id", Kind.MOVIE)
    private fun UserState.at(id: String) = positions[key(id)]?.at

    @Test fun goesBothWaysAndThenRests() {
        phone.change(1000) { it.toggleFavorite("a").remember(film("m"), 600_000, 6_000_000, 1000) }
        tv.change(2000) { it.toggleFavorite("b").finish(listOf("x"), true) }
        assertTrue(sync(phone, tv, 3000) > 0)
        for (d in listOf(phone, tv)) { assertTrue(d.user.isFavorite("a") && d.user.isFavorite("b") && d.user.isFinished("x")); assertEquals(600_000, d.user.at("m")) }
        assertEquals("t/m", tv.user.history.single())
        assertEquals(-1, sync(phone, tv, 4000))
        // The film goes on, on the other device.
        tv.change(5000) { it.remember(film("m"), 900_000, 6_000_000, 5000) }
        assertEquals(1, sync(phone, tv, 6000)); assertEquals(900_000, phone.user.at("m")); assertEquals(-1, sync(phone, tv, 7000))
    }

    @Test fun removalsGoOverAndTheLastChangeCounts() {
        phone.change(1000) { it.toggleFavorite("a").toggleFavorite("b").remember(film("m"), 600_000, 6_000_000, 1000) }
        sync(phone, tv, 1500)
        phone.change(2000) { it.toggleFavorite("a").finish(listOf("m"), true) }
        tv.change(3000) { it.toggleFavorite("b") }
        tv.change(2500) { it.toggleFavorite("a") }; tv.change(2600) { it.toggleFavorite("a") }
        sync(phone, tv, 4000)
        for (d in listOf(phone, tv)) { assertTrue(d.user.isFavorite("a")); assertFalse(d.user.isFavorite("b")); assertNull(d.user.at("m")); assertTrue(d.user.isFinished("m")) }
        assertEquals(-1, sync(phone, tv, 5000))
    }

    @Test fun startedAgainElsewhereIsNotFinished() {
        phone.change(1000) { it.finish(listOf("m"), true) }
        tv.change(2000) { it.remember(film("m"), 600_000, 6_000_000, 2000) }
        sync(phone, tv, 3000)
        for (d in listOf(phone, tv)) { assertFalse(d.user.isFinished("m")); assertEquals(600_000, d.user.at("m")) }
        sync(phone, tv, 4000); assertEquals(-1, sync(phone, tv, 5000))
    }

    @Test fun aWrongClockMakesNoDifference() {
        val slow = Device(tv.user, -50_000_000)
        phone.change(100_000_000) { it.remember(film("m"), 600_000, 6_000_000, 100_000_000) }
        slow.change(100_010_000) { it.remember(film("m"), 700_000, 6_000_000, 50_010_000) }
        sync(phone, slow, 100_020_000)
        assertEquals(700_000, phone.user.at("m")); assertEquals(700_000, slow.user.at("m")); assertEquals(100_010_000, phone.user.positions["p/m"]?.seen)
        assertEquals(-1, sync(phone, slow, 100_030_000))
    }

    @Test fun whatIsOlderThanSyncingIsJoined() {
        phone.user = phone.user.copy(favorites = setOf("p/a"), positions = mapOf("p/m" to Position(film("m"), 5, 100, 10)))
        tv.user = tv.user.copy(favorites = setOf("t/b"), positions = mapOf("t/m" to Position(film("m"), 9, 100, 20)))
        sync(phone, tv, 1000)
        assertEquals(setOf("p/a", "p/b"), phone.user.favorites); assertEquals(setOf("t/b", "t/a"), tv.user.favorites)
        assertEquals(9, phone.user.at("m")); assertEquals(9, tv.user.at("m"))
    }

    @Test fun changesDuringAnExchangeAreNotLost() {
        phone.change(1000) { it.toggleFavorite("a") }
        sync(phone, tv, 2000) { phone.change(2001) { it.toggleFavorite("c") }; tv.change(2001) { it.toggleFavorite("d") } }
        sync(phone, tv, 3000)
        for (d in listOf(phone, tv)) assertEquals(3, d.user.favorites.size)
        assertEquals(-1, sync(phone, tv, 4000))
    }

    @Test fun onlySharedPlaylistsAndNoRecordings() {
        phone.user = phone.user.copy(sources = phone.user.sources + Source("q", "Other", SourceType.M3U_URL, "http://other.example/list"))
        phone.change(1000) { it.copy(favorites = setOf("p/a", "q/z"), positions = mapOf("p/rec|1" to Position(film("rec|1"), 5, 100, 10))) }
        assertEquals(1, sync(phone, tv, 2000)); assertEquals(setOf("t/a"), tv.user.favorites); assertTrue(tv.user.positions.isEmpty())
        // Removing the playlist on one device takes nothing away on the other. Having it on both later brings all.
        tv.change(3000) { it.without("t") }
        assertNull(phone.user.offer(link, tv.hello(), 3500)); assertEquals(setOf("p/a", "q/z"), phone.user.favorites)
        tv.change(4000) { it.copy(sources = listOf(source("n"))) }
        sync(phone, tv, 5000); assertEquals(setOf("n/a"), tv.user.favorites)
        assertFalse(phone.user.syncSources().toString().contains("secret"))
    }

    @Test fun everybodyMeetsTheirOwnMatch() {
        val people = { a: String, b: String -> { u: UserState -> u.add(Profile(b + "2", b), Profile(a + "1", a)) } }
        phone.change(1000) { it.toggleFavorite("a") }; phone.change(1100, people("Sara", "Omar")); phone.change(1200) { it.switchTo("Omar2").toggleFavorite("o") }
        tv.change(1300, people("omar", "Kids")); tv.change(1400) { it.toggleFavorite("t") }
        sync(phone, tv, 2000)
        assertEquals(setOf("p/o", "p/t"), phone.user.favorites); assertEquals(setOf("t/o", "t/t"), tv.user.favorites)
        assertEquals(setOf("p/a"), phone.user.profiles.first { it.name == "Sara" }.data.favorites)
        assertTrue(tv.user.profiles.first { it.name == "Kids" }.data.favorites.isEmpty())
        val sara = phone.user.switchTo("Sara1")
        assertTrue(sara.mustChoose(link, tv.user.syncPeople())); assertFalse(phone.user.mustChoose(link, tv.user.syncPeople()))
        // After choosing, everything of that person goes over, from the start.
        link = link.copy(picked = mapOf("Sara1" to "Kids2"))
        sync(phone, tv, 3000); assertEquals(setOf("t/a"), tv.user.profiles.first { it.name == "Kids" }.data.favorites)
        // Without profiles on one side, somebody has to say who it is.
        val alone = UserState(sources = listOf(source("t")))
        assertTrue(alone.matches(SyncLink(on = true), phone.user.syncPeople()).isEmpty())
        assertTrue(UserState().matches(SyncLink(), emptyList()).size == 1)
    }

    @Test fun aFullListOrANewDeviceTakesNothingAway() {
        phone.change(1000) { u -> (1..200).fold(u) { s, i -> s.remember(film("m$i"), 600_000, 6_000_000, i.toLong()) } }
        sync(phone, tv, 2000)
        phone.change(3000) { it.remember(film("new"), 600_000, 6_000_000, 3000) }
        assertTrue(phone.user.marks.none { it.value.off })
        sync(phone, tv, 4000); assertEquals(phone.user.positions.size, tv.user.positions.size); assertEquals(600_000, tv.user.at("new")); assertNull(tv.user.at("m1"))
        // The app was installed again on the TV.
        tv.user = UserState(sources = listOf(source("t")))
        sync(phone, tv, 5000); assertEquals(200, tv.user.positions.size); assertEquals(200, phone.user.positions.size)
    }
}
