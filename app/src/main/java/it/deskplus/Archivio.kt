package it.deskplus

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Un computer salvato. */
data class Pc(
    val id: String = UUID.randomUUID().toString(),
    val nome: String = "",
    val host: String = "",
    val porta: Int = 3389,
    /** true = RDP (xrdp), false = VNC. */
    val rdp: Boolean = true,
    val utente: String = "",
    /** Password cifrata con la chiave del telefono ("" = nessuna). */
    val segreto: String = "",
    val mac: String = "",
    val leggero: Boolean = false,
    /** Misura del desktop RDP: indice in Misure. */
    val misura: Int = 0,
    /** Impronta del certificato RDP accettato. */
    val impronta: String = ""
) {
    val titolo: String get() = nome.ifBlank { host }
}

/** Misure del desktop RDP tra cui scegliere. */
object Misure {
    val nomi = listOf("Telefono orizzontale", "Telefono verticale", "1280 × 720", "1920 × 1080")

    /** lungo/corto = lati dello schermo del telefono in punti. */
    fun calcola(i: Int, lungo: Int, corto: Int): Pair<Int, Int> {
        // lato corto fisso a 720: testo leggibile e forma uguale a quella del telefono
        val l = (720f * lungo / corto.coerceAtLeast(1)).toInt().coerceIn(960, 1920) / 4 * 4
        return when (i) { 1 -> 720 to l; 2 -> 1280 to 720; 3 -> 1920 to 1080; else -> l to 720 }
    }
}

/** Computer e preferenze, solo nella memoria privata del telefono (esclusa dal backup). */
class Archivio(c: Context) {
    private val sp = c.getSharedPreferences("deskplus", Context.MODE_PRIVATE)

    fun elenco(): List<Pc> = try {
        val a = JSONArray(sp.getString("pc", "[]"))
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            // i PC salvati con la v1.0 non hanno «rdp»: erano tutti VNC
            Pc(o.getString("id"), o.optString("nome"), o.optString("host"), o.optInt("porta", 5900),
                o.optBoolean("rdp", false), o.optString("utente"), o.optString("segreto"), o.optString("mac"),
                o.optBoolean("leggero"), o.optInt("misura"), o.optString("impronta"))
        }
    } catch (e: Exception) { emptyList() }

    private fun scrivi(l: List<Pc>) {
        val a = JSONArray()
        l.forEach { p ->
            a.put(JSONObject().put("id", p.id).put("nome", p.nome).put("host", p.host).put("porta", p.porta)
                .put("segreto", p.segreto).put("mac", p.mac).put("leggero", p.leggero)
                .put("rdp", p.rdp).put("utente", p.utente).put("misura", p.misura).put("impronta", p.impronta))
        }
        sp.edit().putString("pc", a.toString()).apply()
    }

    fun trova(id: String?): Pc? = elenco().firstOrNull { it.id == id }

    fun salva(p: Pc) {
        val l = elenco().toMutableList()
        val i = l.indexOfFirst { it.id == p.id }
        if (i >= 0) l[i] = p else l.add(p)
        scrivi(l)
    }

    fun elimina(id: String) = scrivi(elenco().filter { it.id != id })

    /** true = il dito muove il puntatore come su un touchpad; false = si tocca direttamente il punto. */
    var touchpad: Boolean
        get() = sp.getBoolean("touchpad", true)
        set(v) = sp.edit().putBoolean("touchpad", v).apply()

    var gestiVisti: Boolean
        get() = sp.getBoolean("gestiVisti", false)
        set(v) = sp.edit().putBoolean("gestiVisti", v).apply()
}

/** Cifra le password con una chiave custodita dal Keystore di Android: non esce mai dal telefono. */
object Segreto {
    private const val NOME = "deskplus"

    private fun chiave(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(NOME, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(NOME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return g.generateKey()
    }

    fun cifra(t: String): String {
        if (t.isEmpty()) return ""
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, chiave())
        val d = c.doFinal(t.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(d, Base64.NO_WRAP)
    }

    /** "" se non c'è password o se non è più leggibile (in quel caso l'app la richiede). */
    fun apri(s: String): String {
        val p = s.split(":")
        if (p.size != 2) return ""
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, chiave(), GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) { "" }
    }
}
