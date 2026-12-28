package ultra.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A device that was paired with this one. [key] is known to these two only. */
@Serializable
data class Paired(val id: String, val name: String, val key: String, /** Where a TV was last found. */ val address: String = "", /** What is kept the same on both. */ val sync: SyncLink = SyncLink())

/** What the phone asks of the TV. [session] and [n] make sure that nothing is done twice when somebody sends it again. */
@Serializable
data class RemoteAsk(val act: String, val text: String = "", val session: String = "", val n: Long = 0)

/** The text field that has the focus on the TV. What is typed in a secret one stays there. */
@Serializable
data class RemoteField(val id: Int, val label: String, val text: String = "", val secret: Boolean = false)

/** What is on the TV. */
@Serializable
data class RemoteView(
    val session: String = "", val done: Boolean = true,
    /** The highest number this phone has used, when the ask was refused. */
    val n: Long = 0,
    /** Of the TV, when it has just been paired, with the key to use from then on. */
    val key: String = "",
    val id: String = "", val name: String = "",
    val title: String = "", val under: String = "", val playing: Boolean = false, val plays: Boolean = false, val live: Boolean = false,
    val volume: Boolean = false, val field: RemoteField? = null,
    /** What belongs to sharing (Sync.kt). */
    val data: String = "",
)

/** Closes messages so that only the other device can read or make them. */
object Seal {
    private val random = SecureRandom()
    private val url = Base64.getUrlEncoder().withoutPadding()
    fun newKey(): String = url.encodeToString(ByteArray(16).also(random::nextBytes))
    fun isKey(s: String) = Regex("[A-Za-z0-9_-]{22}").matches(s)

    private fun cipher(mode: Int, key: String, label: String, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(Base64.getUrlDecoder().decode(key), "AES"), GCMParameterSpec(128, iv)); updateAAD(label.toByteArray())
    }

    /** [label] says what the message is for, so that it can't be passed off as another kind. */
    fun close(key: String, label: String, text: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        return url.encodeToString(iv + cipher(Cipher.ENCRYPT_MODE, key, label, iv).doFinal(text.toByteArray()))
    }

    /** Null when it was made with another key or for something else. */
    fun open(key: String, label: String, sealed: String): String? = try {
        val b = Base64.getUrlDecoder().decode(sealed)
        if (b.size < 28) null else cipher(Cipher.DECRYPT_MODE, key, label, b.copyOf(12)).doFinal(b, 12, b.size - 12).decodeToString()
    } catch (e: GeneralSecurityException) { null } catch (e: IllegalArgumentException) { null }
}

/** A code that is short enough to type: the last number of the TV's address, and 52 bits by which both sides make the same key. */
class ShortCode private constructor(val text: String, val last: Int) {
    /** Takes a moment on purpose, so that trying all codes takes too long for anybody who listens in. */
    fun key(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(javax.crypto.spec.PBEKeySpec(text.toCharArray(), "iptvultra pair".toByteArray(), 100_000, 128)).encoded)
    /** In groups, for reading. */
    val shown get() = text.chunked(4).joinToString(" ")

    companion object {
        // Without I, L, O and U, which are taken for others.
        private const val SIGNS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        fun of(address: String): ShortCode? {
            val last = address.substringAfterLast('.').toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            val n = (last.toLong() shl 52) or (SecureRandom().nextLong() and ((1L shl 52) - 1))
            return ShortCode((11 downTo 0).map { SIGNS[(n shr it * 5 and 31).toInt()] }.joinToString(""), last)
        }
        /** Null while it isn't complete. Small letters, spaces and signs that look alike don't matter. */
        fun read(typed: String): ShortCode? {
            val t = typed.uppercase().filter { it.isLetterOrDigit() }.replace('O', '0').replace('I', '1').replace('L', '1')
            if (t.length != 12 || t.any { it !in SIGNS }) return null
            return ShortCode(t, t.fold(0L) { n, c -> n * 32 + SIGNS.indexOf(c) }.shr(52).toInt())
        }
    }
}

private val json = Json { ignoreUnknownKeys = true }
private fun <T> read(s: kotlinx.serialization.KSerializer<T>, text: String): T? = try { json.decodeFromString(s, text) } catch (e: IllegalArgumentException) { null }

/** The side of the TV: does what paired phones ask, and nothing else. */
class RemoteDesk(private val phones: () -> List<Paired>, private val onPair: (Paired) -> RemoteView, private val act: (Paired, RemoteAsk) -> RemoteView) {
    private val session = Seal.newKey()
    private val last = HashMap<String, Long>()
    /** The key in the code on screen, while a phone may be paired. It works once. */
    @Volatile var offer: String? = null
    /** The same for the code that can be typed. */
    @Volatile var typed: String? = null

    /** The answer to what was sent to [id], or null when it isn't from a paired phone. [id] is empty for pairing. */
    fun answer(id: String, body: String): String? {
        if (id.isEmpty()) {
            val key = synchronized(this) {
                listOfNotNull(offer, typed).firstNotNullOfOrNull { k -> Seal.open(k, "pair", body)?.let { k to it } }?.also { offer = null; typed = null }
            } ?: return null
            val asked = read(Paired.serializer(), key.second) ?: return null
            val phone = Paired(Seal.newKey(), asked.name.take(60), Seal.newKey())
            return Seal.close(key.first, "paired", json.encodeToString(RemoteView.serializer(), onPair(phone).copy(session = phone.id, key = phone.key)))
        }
        val phone = phones().firstOrNull { it.id == id } ?: return null
        val ask = Seal.open(phone.key, "ask", body)?.let { read(RemoteAsk.serializer(), it) } ?: return null
        val fresh = ask.session == session && synchronized(last) { (ask.n > (last[id] ?: 0)).also { if (it) last[id] = ask.n } }
        val view = (if (fresh) act(phone, ask) else RemoteView(done = false, n = synchronized(last) { last[id] ?: 0 })).copy(session = session)
        return Seal.close(phone.key, "view ${ask.n}", json.encodeToString(RemoteView.serializer(), view))
    }
}

/** The side of the phone. [send] gives a body to an address with a path, and returns what came back. */
class RemoteLine(private val send: (String, String) -> String) {
    private var session = ""
    private var n = 0L

    /** Pairs with the TV at [to], whose code held [key]. Null when what answers isn't that TV. */
    fun pair(to: String, key: String, name: String): Paired? {
        val back = Seal.open(key, "paired", send("$to/pair", Seal.close(key, "pair", json.encodeToString(Paired.serializer(), Paired("", name, ""))))) ?: return null
        val tv = read(RemoteView.serializer(), back) ?: return null
        return Paired("${tv.session}/${tv.id}", tv.name, tv.key, to.substringBefore('/'))
    }

    /** Null when what answers isn't the TV. */
    fun ask(tv: Paired, act: String, text: String = ""): RemoteView? {
        repeat(2) {
            val mine = ++n
            val body = Seal.close(tv.key, "ask", json.encodeToString(RemoteAsk.serializer(), RemoteAsk(act, text, session, mine)))
            val view = Seal.open(tv.key, "view $mine", send("${tv.address}/r/${tv.id.substringBefore('/')}", body))?.let { read(RemoteView.serializer(), it) } ?: return null
            if (view.done) return view
            // The TV was started again since, or this app was.
            session = view.session; n = maxOf(n, view.n)
        }
        return null
    }
}

/** The part of [Paired.id] by which a phone finds its TV again on the network. */
val Paired.tvId get() = id.substringAfter('/', "")
