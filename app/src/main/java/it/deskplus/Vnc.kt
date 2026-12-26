package it.deskplus

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Errore con un messaggio già pronto da mostrare. */
open class VncErrore(m: String) : IOException(m)

/** Il PC chiede una password (mancante o sbagliata). */
class VncPassword(m: String) : VncErrore(m)

/**
 * Client VNC (protocollo RFB 3.3 / 3.7 / 3.8) senza librerie esterne e senza dipendenze da Android.
 * Accessi: nessuna password o password VNC. Codifiche: ZRLE, Hextile, RRE, CopyRect, Raw.
 */
class Vnc(
    private val host: String,
    private val porta: Int,
    private val password: String,
    private val leggero: Boolean,
    private val ascolto: Ascolto
) {
    /** Tutte le chiamate arrivano dal thread di rete. */
    interface Ascolto {
        fun dimensione(w: Int, h: Int)
        fun aggiornato(x: Int, y: Int, w: Int, h: Int)
        fun cursore(pixel: IntArray, w: Int, h: Int, px: Int, py: Int)
    }

    @Volatile var larghezza = 0; private set
    @Volatile var altezza = 0; private set
    @Volatile var nome = ""; private set
    /** Schermo del PC, un intero ARGB per punto. */
    @Volatile var pixel = IntArray(0); private set

    private val presa = Socket()
    private lateinit var ing: DataInputStream
    private lateinit var usc: DataOutputStream
    private val coda = LinkedBlockingQueue<ByteArray>()
    @Volatile private var chiuso = false

    private val blocco = Any()
    private var attivo = true
    private var sospesa = false

    // ------------------------------------------------------------------ vita del collegamento

    /** Collega e resta in ascolto: ritorna solo dopo chiudi(), altrimenti lancia un errore. */
    fun esegui() {
        var scrittore: Thread? = null
        try {
            presa.tcpNoDelay = true
            presa.keepAlive = true
            presa.connect(InetSocketAddress(host, porta), 7000)
            presa.soTimeout = 15000
            ing = DataInputStream(BufferedInputStream(presa.getInputStream(), 1 shl 16))
            usc = DataOutputStream(presa.getOutputStream())
            accedi()
            inizia()
            presa.soTimeout = 30000
            scrittore = Thread({ scrivi() }, "vnc-scrittura").apply { isDaemon = true; start() }
            chiedi(false)
            while (!chiuso) messaggio()
        } catch (e: Exception) {
            if (!chiuso) throw spiega(e)
        } finally {
            chiuso = true
            scrittore?.interrupt()
            try { presa.close() } catch (_: IOException) {}
            zlib.end()
        }
    }

    fun chiudi() {
        chiuso = true
        // la chiusura della presa può toccare la rete: mai sul thread dell'interfaccia
        Thread { try { presa.close() } catch (_: IOException) {} }.start()
    }

    private fun spiega(e: Exception): IOException = when (e) {
        is VncErrore -> e
        is UnknownHostException -> VncErrore("Indirizzo «$host» non trovato")
        is ConnectException, is NoRouteToHostException -> VncErrore(
            "Il PC $host non accetta collegamenti sulla porta $porta.\nControlla che sia acceso e che il server VNC sia avviato.")
        is SocketTimeoutException -> VncErrore("Il PC $host non risponde.\nControlla che sia acceso e che il telefono sia nella rete di casa.")
        is EOFException -> VncErrore("Il PC ha chiuso il collegamento")
        is DataFormatException -> VncErrore("Dati dello schermo non validi")
        is IOException -> VncErrore("Collegamento interrotto")
        else -> VncErrore("Errore: ${e.message ?: e.javaClass.simpleName}")
    }

    // ------------------------------------------------------------------ accesso

    private fun accedi() {
        val b = ByteArray(12)
        ing.readFully(b)
        val v = String(b, Charsets.ISO_8859_1)
        if (!Regex("RFB \\d{3}\\.\\d{3}\n").matches(v)) throw VncErrore("Su $host:$porta non risponde un server VNC")
        val maggiore = v.substring(4, 7).toInt(); val minore = v.substring(8, 11).toInt()
        val vers = if (maggiore > 3 || minore >= 8) 8 else if (minore == 7) 7 else 3
        usc.write("RFB 003.00$vers\n".toByteArray(Charsets.ISO_8859_1))

        val tipo: Int
        if (vers == 3) {
            tipo = ing.readInt()
            if (tipo == 0) throw VncErrore("Il PC rifiuta il collegamento: ${motivo()}")
            if (tipo != 1 && tipo != 2) throw nonGestito(listOf(tipo))
        } else {
            val n = ing.readUnsignedByte()
            if (n == 0) throw VncErrore("Il PC rifiuta il collegamento: ${motivo()}")
            val offerti = List(n) { ing.readUnsignedByte() }
            tipo = when {
                2 in offerti && password.isNotEmpty() -> 2
                1 in offerti -> 1
                2 in offerti -> 2
                else -> throw nonGestito(offerti)
            }
            if (tipo == 2 && password.isEmpty()) throw VncPassword("Il PC chiede la password VNC")
            usc.writeByte(tipo)
        }
        if (tipo == 2) {
            if (password.isEmpty()) throw VncPassword("Il PC chiede la password VNC")
            val sfida = ByteArray(16)
            ing.readFully(sfida)
            usc.write(rispostaPassword(sfida, password))
        }
        if (tipo == 2 || vers == 8) {
            if (ing.readInt() != 0) {
                val perche = if (vers == 8) motivo() else ""
                if (tipo == 2 && !perche.contains("too many", true))
                    throw VncPassword("Password VNC non corretta")
                throw VncErrore("Accesso rifiutato dal PC" + if (perche.isEmpty()) "" else ": $perche")
            }
        }
    }

    private fun motivo(): String {
        val n = ing.readInt()
        if (n < 0 || n > 4096) return ""
        return ByteArray(n).also { ing.readFully(it) }.toString(Charsets.UTF_8)
    }

    private fun nonGestito(t: List<Int>) = VncErrore(
        "Il server VNC del PC usa solo un tipo di accesso che DeskPlus non gestisce (${t.joinToString()}).\n" +
            "Sul PC attiva l'accesso con password VNC («VncAuth»): vedi la guida nell'app.")

    private fun inizia() {
        usc.writeByte(1) // schermo condiviso: non scollega gli altri
        val w = ing.readUnsignedShort(); val h = ing.readUnsignedShort()
        salta(16)
        val n = ing.readInt()
        if (n < 0 || n > 65536) throw VncErrore("Risposta del PC non valida")
        nome = ByteArray(n).also { ing.readFully(it) }.toString(Charsets.UTF_8)

        val m = ByteArrayOutputStream(); val o = DataOutputStream(m)
        // formato dei colori: 24 bit (o 16 bit per i collegamenti lenti), little endian
        o.writeByte(0); o.write(ByteArray(3))
        if (leggero) {
            o.writeByte(16); o.writeByte(16); o.writeByte(0); o.writeByte(1)
            o.writeShort(31); o.writeShort(63); o.writeShort(31)
            o.writeByte(11); o.writeByte(5); o.writeByte(0)
        } else {
            o.writeByte(32); o.writeByte(24); o.writeByte(0); o.writeByte(1)
            o.writeShort(255); o.writeShort(255); o.writeShort(255)
            o.writeByte(16); o.writeByte(8); o.writeByte(0)
        }
        o.write(ByteArray(3))
        val cod = intArrayOf(ZRLE, COPYRECT, HEXTILE, RRE, RAW, CURSORE, DIM_ESTESA, DIMENSIONE, ULTIMO)
        o.writeByte(2); o.writeByte(0); o.writeShort(cod.size)
        cod.forEach { o.writeInt(it) }
        usc.write(m.toByteArray())
        ridimensiona(w, h)
    }

    // ------------------------------------------------------------------ invio

    private fun scrivi() {
        var ultimoBattito = System.nanoTime()
        try {
            while (!chiuso) {
                coda.poll(2, TimeUnit.SECONDS)?.let { usc.write(it) }
                // un punto ogni 8 s: se il PC sparisce, la lettura scade e ce ne accorgiamo
                if (System.nanoTime() - ultimoBattito > 8_000_000_000L) {
                    ultimoBattito = System.nanoTime()
                    usc.write(richiesta(false, 0, 0, 1, 1))
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: IOException) {
            try { presa.close() } catch (_: IOException) {}
        }
    }

    private fun richiesta(incrementale: Boolean, x: Int, y: Int, w: Int, h: Int) = byteArrayOf(
        3, if (incrementale) 1 else 0, (x shr 8).toByte(), x.toByte(), (y shr 8).toByte(), y.toByte(),
        (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte())

    private fun chiedi(incrementale: Boolean) { coda.offer(richiesta(incrementale, 0, 0, larghezza, altezza)) }

    /** In secondo piano non si chiedono più immagini (niente dati e batteria sprecati). */
    fun mostra(si: Boolean) = synchronized(blocco) {
        attivo = si
        if (si && sospesa) { sospesa = false; chiedi(true) }
    }

    /** Bottoni: 1 sinistro, 2 centrale, 4 destro, 8/16 rotella su/giù, 32/64 rotella sinistra/destra. */
    fun mouse(x: Int, y: Int, bottoni: Int) {
        if (larghezza == 0 || altezza == 0) return
        val a = x.coerceIn(0, larghezza - 1); val b = y.coerceIn(0, altezza - 1)
        coda.offer(byteArrayOf(5, bottoni.toByte(), (a shr 8).toByte(), a.toByte(), (b shr 8).toByte(), b.toByte()))
    }

    fun tasto(sim: Int, giu: Boolean) {
        coda.offer(byteArrayOf(4, if (giu) 1 else 0, 0, 0,
            (sim shr 24).toByte(), (sim shr 16).toByte(), (sim shr 8).toByte(), sim.toByte()))
    }

    // ------------------------------------------------------------------ ricezione

    private fun messaggio() {
        when (val t = ing.readUnsignedByte()) {
            0 -> schermo()
            1 -> { salta(3); salta(ing.readUnsignedShort() * 6) }
            2 -> {}
            3 -> { salta(3); salta(Math.abs(ing.readInt())) }
            else -> throw VncErrore("Messaggio del PC non riconosciuto ($t)")
        }
    }

    private fun schermo() {
        salta(1)
        val quanti = ing.readUnsignedShort()
        var i = 0
        var nuovaDim = false
        while (i < quanti) {
            i++
            val x = ing.readUnsignedShort(); val y = ing.readUnsignedShort()
            val w = ing.readUnsignedShort(); val h = ing.readUnsignedShort()
            val c = ing.readInt()
            when (c) {
                ULTIMO -> { i = quanti; continue }
                CURSORE -> { leggiCursore(x, y, w, h); continue }
                DIMENSIONE -> { ridimensiona(w, h); nuovaDim = true; continue }
                DIM_ESTESA -> {
                    val n = ing.readUnsignedByte(); salta(3 + n * 16)
                    if ((x != 1 || y == 0) && (w != larghezza || h != altezza)) { ridimensiona(w, h); nuovaDim = true }
                    continue
                }
            }
            if (x + w > larghezza || y + h > altezza) throw VncErrore("Dati dello schermo non validi")
            when (c) {
                RAW -> raw(x, y, w, h)
                COPYRECT -> copia(x, y, w, h)
                RRE -> rre(x, y, w, h)
                HEXTILE -> hextile(x, y, w, h)
                ZRLE -> zrle(x, y, w, h)
                else -> throw VncErrore("Codifica dello schermo non gestita ($c)")
            }
            if (w > 0 && h > 0) ascolto.aggiornato(x, y, w, h)
        }
        synchronized(blocco) { if (attivo) chiedi(!nuovaDim) else sospesa = true }
    }

    private fun ridimensiona(w: Int, h: Int) {
        if (w == 0 || h == 0 || w.toLong() * h > 64_000_000L) throw VncErrore("Dimensione dello schermo non valida (${w}×$h)")
        pixel = IntArray(w * h) { NERO }
        larghezza = w; altezza = h
        ascolto.dimensione(w, h)
    }

    private fun salta(n: Int) {
        var r = n
        while (r > 0) {
            val k = ing.skipBytes(r)
            if (k > 0) r -= k else { ing.readUnsignedByte(); r-- }
        }
    }

    private val bpp = if (leggero) 2 else 4
    private var buf = ByteArray(1 shl 16)
    private fun leggi(n: Int): ByteArray {
        if (buf.size < n) buf = ByteArray(n)
        ing.readFully(buf, 0, n)
        return buf
    }

    private fun colore(b: ByteArray, o: Int): Int =
        if (leggero) da16((b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8))
        else NERO or (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16)

    private fun da16(v: Int): Int {
        val r = v shr 11 and 31; val g = v shr 5 and 63; val b = v and 31
        return NERO or ((r shl 3 or (r shr 2)) shl 16) or ((g shl 2 or (g shr 4)) shl 8) or (b shl 3 or (b shr 2))
    }

    private fun raw(x: Int, y: Int, w: Int, h: Int) {
        for (r in 0 until h) {
            val b = leggi(w * bpp)
            var d = (y + r) * larghezza + x; var o = 0
            for (k in 0 until w) { pixel[d++] = colore(b, o); o += bpp }
        }
    }

    private fun copia(x: Int, y: Int, w: Int, h: Int) {
        val sx = ing.readUnsignedShort(); val sy = ing.readUnsignedShort()
        if (sx + w > larghezza || sy + h > altezza) throw VncErrore("Dati dello schermo non validi")
        val righe = if (sy < y) (h - 1 downTo 0) else (0 until h)
        for (r in righe) System.arraycopy(pixel, (sy + r) * larghezza + sx, pixel, (y + r) * larghezza + x, w)
    }

    private fun riempi(x: Int, y: Int, w: Int, h: Int, c: Int) {
        for (r in y until y + h) pixel.fill(c, r * larghezza + x, r * larghezza + x + w)
    }

    private fun dentro(x: Int, y: Int, w: Int, h: Int, mw: Int, mh: Int) {
        if (x < 0 || y < 0 || x + w > mw || y + h > mh) throw VncErrore("Dati dello schermo non validi")
    }

    private fun rre(x: Int, y: Int, w: Int, h: Int) {
        val n = ing.readInt()
        riempi(x, y, w, h, colore(leggi(bpp), 0))
        for (i in 0 until n) {
            val c = colore(leggi(bpp), 0)
            val a = ing.readUnsignedShort(); val b = ing.readUnsignedShort()
            val l = ing.readUnsignedShort(); val m = ing.readUnsignedShort()
            dentro(a, b, l, m, w, h)
            riempi(x + a, y + b, l, m, c)
        }
    }

    private fun hextile(x: Int, y: Int, w: Int, h: Int) {
        var fondo = NERO; var primo = NERO
        for (ty in y until y + h step 16) for (tx in x until x + w step 16) {
            val tw = minOf(16, x + w - tx); val th = minOf(16, y + h - ty)
            val f = ing.readUnsignedByte()
            if (f and 1 != 0) { raw(tx, ty, tw, th); continue }
            if (f and 2 != 0) fondo = colore(leggi(bpp), 0)
            if (f and 4 != 0) primo = colore(leggi(bpp), 0)
            riempi(tx, ty, tw, th, fondo)
            if (f and 8 != 0) for (i in 0 until ing.readUnsignedByte()) {
                val c = if (f and 16 != 0) colore(leggi(bpp), 0) else primo
                val p = ing.readUnsignedByte(); val d = ing.readUnsignedByte()
                val a = p shr 4; val b = p and 15; val l = (d shr 4) + 1; val m = (d and 15) + 1
                dentro(a, b, l, m, tw, th)
                riempi(tx + a, ty + b, l, m, c)
            }
        }
    }

    // --- ZRLE: riquadri 64×64 compressi in un unico flusso zlib

    private val zlib = Inflater()
    private val zb = ByteArray(1 shl 16)
    private var zp = 0
    private var zn = 0
    private val tavolozza = IntArray(128)

    private fun zu8(): Int {
        if (zp == zn) {
            zn = zlib.inflate(zb); zp = 0
            if (zn == 0) throw VncErrore("Dati dello schermo non validi")
        }
        return zb[zp++].toInt() and 255
    }

    private fun zcolore(): Int =
        if (leggero) da16(zu8() or (zu8() shl 8)) else NERO or zu8() or (zu8() shl 8) or (zu8() shl 16)

    private fun zlungo(): Int {
        var n = 1; var b: Int
        do { b = zu8(); n += b } while (b == 255)
        return n
    }

    private fun zrle(x: Int, y: Int, w: Int, h: Int) {
        val n = ing.readInt()
        if (n < 0 || n > 256 * 1024 * 1024) throw VncErrore("Dati dello schermo non validi")
        zlib.setInput(leggi(n), 0, n)
        zp = 0; zn = 0
        for (ty in y until y + h step 64) for (tx in x until x + w step 64)
            riquadro(tx, ty, minOf(64, x + w - tx), minOf(64, y + h - ty))
        // consuma l'eventuale coda del flusso, così il prossimo riquadro parte pulito
        while (!zlib.needsInput() && !zlib.finished()) if (zlib.inflate(zb) == 0) break
    }

    private fun riquadro(tx: Int, ty: Int, tw: Int, th: Int) {
        val t = zu8()
        val nt = t and 127
        for (i in 0 until nt) tavolozza[i] = zcolore()
        val lw = larghezza; val px = pixel
        when {
            t == 0 -> for (r in 0 until th) { var d = (ty + r) * lw + tx; for (k in 0 until tw) px[d++] = zcolore() }
            t == 1 -> riempi(tx, ty, tw, th, tavolozza[0])
            t < 128 -> {
                val bit = if (nt == 2) 1 else if (nt <= 4) 2 else if (nt <= 16) 4 else throw VncErrore("Dati dello schermo non validi")
                val masc = (1 shl bit) - 1
                for (r in 0 until th) {
                    var d = (ty + r) * lw + tx; var b = 0; var resto = 0
                    for (k in 0 until tw) {
                        if (resto == 0) { b = zu8(); resto = 8 }
                        resto -= bit
                        px[d++] = tavolozza[b shr resto and masc]
                    }
                }
            }
            else -> { // sequenze (con o senza tavolozza)
                var k = 0; val tot = tw * th
                while (k < tot) {
                    val c: Int; val l: Int
                    if (nt == 0) { c = zcolore(); l = zlungo() }
                    else { val i = zu8(); c = tavolozza[i and 127]; l = if (i and 128 != 0) zlungo() else 1 }
                    if (k + l > tot) throw VncErrore("Dati dello schermo non validi")
                    var r = l
                    while (r > 0) {
                        val col = k % tw; val q = minOf(r, tw - col)
                        val d = (ty + k / tw) * lw + tx + col
                        px.fill(c, d, d + q)
                        k += q; r -= q
                    }
                }
            }
        }
    }

    private fun leggiCursore(px: Int, py: Int, w: Int, h: Int) {
        if (w > 512 || h > 512) throw VncErrore("Puntatore non valido")
        val c = IntArray(w * h)
        val b = leggi(w * h * bpp)
        for (i in c.indices) c[i] = colore(b, i * bpp)
        val passo = (w + 7) / 8
        val m = leggi(passo * h)
        for (r in 0 until h) for (k in 0 until w)
            if (m[r * passo + k / 8].toInt() shr (7 - k % 8) and 1 == 0) c[r * w + k] = 0
        ascolto.cursore(c, w, h, px, py)
    }

    companion object {
        private const val NERO = 0xFF000000.toInt()
        private const val RAW = 0
        private const val COPYRECT = 1
        private const val RRE = 2
        private const val HEXTILE = 5
        private const val ZRLE = 16
        private const val DIMENSIONE = -223
        private const val ULTIMO = -224
        private const val CURSORE = -239
        private const val DIM_ESTESA = -308

        /** La password VNC è una chiave DES di 8 caratteri con i bit di ogni byte rovesciati. */
        fun rispostaPassword(sfida: ByteArray, password: String): ByteArray {
            val p = password.toByteArray(Charsets.ISO_8859_1)
            val k = ByteArray(8) { i -> if (i < p.size) (Integer.reverse(p[i].toInt()) ushr 24).toByte() else 0 }
            val c = Cipher.getInstance("DES/ECB/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "DES"))
            return c.doFinal(sfida)
        }
    }
}
