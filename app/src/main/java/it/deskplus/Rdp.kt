package it.deskplus

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Client RDP essenziale, pensato per xrdp (Linux). Niente librerie esterne e niente dipendenze da Android.
 * Accesso cifrato con TLS oppure con la cifratura classica RDP a 128 bit, che xrdp usa quando non può leggere
 * il suo certificato (caso tipico di Ubuntu). Non gestisce l'accesso NLA.
 */
class Rdp(
    private val host: String,
    private val porta: Int,
    private val utente: String,
    private val password: String,
    private val larg: Int,
    private val alt: Int,
    /** Collegamento lento: il desktop evita sfondo e animazioni. */
    private val leggero: Boolean,
    /** Impronta del certificato già accettata ("" = prima volta). */
    private val improntaNota: String,
    private val ascolto: Remoto.Ascolto
) : Remoto {

    @Volatile override var larghezza = 0; private set
    @Volatile override var altezza = 0; private set
    @Volatile override var pixel = IntArray(0); private set
    /** Impronta del certificato di questo PC ("" con la cifratura classica). */
    @Volatile var impronta = ""; private set

    @Volatile private var presa = Socket()
    private lateinit var ing: DataInputStream
    private lateinit var usc: OutputStream
    @Volatile private var chiuso = false
    @Volatile private var muto = false
    @Volatile private var ultimoArrivo = 0L
    @Volatile private var pronto = false
    @Volatile private var visibile = true
    private val coda = LinkedBlockingQueue<() -> Unit>()

    private var utenteMcs = 0
    private var canale = 1003
    private var condivisione = 0
    private var motivoFine = 0
    @Volatile private var unicode = false

    // ------------------------------------------------------------------ piccoli mattoni

    /** Scrittura little endian (le lettere «b» finali indicano big endian). */
    private class Out {
        val m = ByteArrayOutputStream()
        fun u8(v: Int) = apply { m.write(v) }
        fun u16(v: Int) = apply { m.write(v); m.write(v shr 8) }
        fun u16b(v: Int) = apply { m.write(v shr 8); m.write(v) }
        fun u32(v: Int) = apply { u16(v); u16(v ushr 16) }
        fun dati(b: ByteArray) = apply { m.write(b, 0, b.size) }
        fun zeri(n: Int) = apply { repeat(n) { m.write(0) } }
        fun hex(s: String) = apply { s.split(' ').forEach { m.write(it.toInt(16)) } }
        fun byte(): ByteArray = m.toByteArray()
    }

    private class In(val d: ByteArray, var p: Int = 0, val fine: Int = d.size) {
        val resto: Int get() = fine - p
        fun u8(): Int { if (p >= fine) throw ErroreRemoto("Risposta del PC non valida"); return d[p++].toInt() and 255 }
        fun u16() = u8() or (u8() shl 8)
        fun u16b() = (u8() shl 8) or u8()
        fun u32() = u16() or (u16() shl 16)
        fun u32b() = (u16b() shl 16) or u16b()
        fun salta(n: Int) { if (n < 0 || n > resto) throw ErroreRemoto("Risposta del PC non valida"); p += n }
        fun dati(n: Int): ByteArray { val a = p; salta(n); return d.copyOfRange(a, p) }
        fun pezzo(n: Int): In { val a = p; salta(n); return In(d, a, p) }
    }

    // ------------------------------------------------------------------ vita del collegamento

    override fun esegui() {
        var scrittore: Thread? = null
        try {
            if (!apri(1)) { // il server non può usare TLS: cifratura classica
                presa.close(); presa = Socket()
                if (chiuso) return
                if (!apri(0)) throw ErroreRemoto("Il PC non accetta nessun tipo di accesso gestito da DeskPlus")
            }
            collegaMcs()
            if (metodo != 0) scambiaChiavi()
            mandaInfo()
            presa.soTimeout = 0
            ultimoArrivo = System.nanoTime()
            scrittore = Thread({ scrivi() }, "rdp-scrittura").apply { isDaemon = true; start() }
            while (!chiuso) ricevi()
        } catch (e: Exception) {
            if (!chiuso) throw spiega(e)
        } finally {
            chiuso = true
            scrittore?.interrupt()
            try { presa.close() } catch (_: IOException) {}
        }
    }

    override fun chiudi() {
        chiuso = true
        Thread { try { presa.close() } catch (_: IOException) {} }.start()
    }

    private fun spiega(e: Exception): IOException = when {
        muto -> ErroreRemoto("Il PC $host non risponde più.\nControlla che sia acceso e che il telefono sia in rete.")
        motivoFine != 0 -> ErroreRemoto(when (motivoFine) {
            5 -> "Il desktop è stato aperto da un altro computer"
            1, 2, 0xB, 0xC -> "La sessione sul PC è stata chiusa"
            3, 4 -> "La sessione è scaduta"
            else -> "Il PC ha chiuso il collegamento (codice ${Integer.toHexString(motivoFine)})"
        })
        e is ErroreRemoto -> e
        e is UnknownHostException -> ErroreRemoto("Indirizzo «$host» non trovato")
        e is ConnectException || e is NoRouteToHostException -> ErroreRemoto(
            "Il PC $host non accetta collegamenti sulla porta $porta.\nControlla che sia acceso e che xrdp sia avviato.")
        e is SocketTimeoutException -> ErroreRemoto("Il PC $host non risponde.\nControlla che sia acceso e che il telefono sia nella rete di casa.")
        e is SSLException -> ErroreRemoto("Collegamento sicuro non riuscito: ${e.message ?: "errore TLS"}")
        e is EOFException || e is SocketException -> ErroreRemoto("Il PC ha chiuso il collegamento")
        e is IOException -> ErroreRemoto("Collegamento interrotto")
        else -> ErroreRemoto("Errore: ${e.message ?: e.javaClass.simpleName}")
    }

    /** Apre la presa e concorda la sicurezza. false = il server rifiuta quella chiesta. */
    private fun apri(protocollo: Int): Boolean {
        presa.tcpNoDelay = true
        presa.keepAlive = true
        presa.connect(InetSocketAddress(host, porta), 7000)
        presa.soTimeout = 15000
        ing = DataInputStream(BufferedInputStream(presa.getInputStream(), 1 shl 16))
        usc = presa.getOutputStream()

        val o = Out().u8(0xE0).u16(0).u16(0).u8(0)
        val chi = utente.filter { it.code in 33..126 }.take(9)
        if (chi.isNotEmpty()) o.dati("Cookie: mstshash=$chi\r\n".toByteArray(Charsets.US_ASCII))
        o.u8(1).u8(0).u16(8).u32(protocollo)
        val c = o.byte()
        tpkt(Out().u8(c.size).dati(c).byte())

        val r = leggiTpkt()
        r.u8()
        if (r.u8() and 0xF0 != 0xD0) throw ErroreRemoto("Su $host:$porta non risponde un desktop remoto RDP")
        r.salta(5)
        var scelto = 0
        if (r.resto >= 8) {
            val t = r.u8(); r.salta(3); val v = r.u32()
            if (t == 3) {
                if (v == 5 || v == 6) throw ErroreRemoto(
                    "Il PC accetta solo l'accesso NLA, che DeskPlus non gestisce.\nCon xrdp non succede: sul PC c'è un altro server RDP (Windows o GNOME).")
                if (protocollo == 0) throw ErroreRemoto("Il PC rifiuta il collegamento (codice $v)")
                return false
            }
            if (t == 2) scelto = v
        }
        if (scelto == 1) tls()
        else if (scelto != 0) throw ErroreRemoto("Il PC chiede un tipo di accesso che DeskPlus non gestisce")
        protocolloScelto = scelto
        return true
    }

    private var protocolloScelto = 0

    private fun tls() {
        // i certificati di xrdp sono autofirmati: si controlla che restino uguali alla prima volta
        val tutti = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(tutti), SecureRandom())
        val s = ctx.socketFactory.createSocket(presa, host, porta, true) as SSLSocket
        s.useClientMode = true
        s.startHandshake()
        presa = s
        if (chiuso) throw EOFException()
        val cert = s.session.peerCertificates[0].encoded
        impronta = MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02X".format(it) }
        if (improntaNota.isNotEmpty() && improntaNota != impronta) throw ErroreCertificato(impronta)
        ing = DataInputStream(BufferedInputStream(s.inputStream, 1 shl 16))
        usc = s.outputStream
    }

    private fun tpkt(d: ByteArray) {
        val b = ByteArray(d.size + 4)
        b[0] = 3; b[2] = (b.size shr 8).toByte(); b[3] = b.size.toByte()
        System.arraycopy(d, 0, b, 4, d.size)
        usc.write(b); usc.flush()
    }

    private fun leggiTpkt(): In {
        if (ing.readUnsignedByte() != 3) throw ErroreRemoto("Su $host:$porta non risponde un desktop remoto RDP")
        ing.readUnsignedByte()
        val n = ing.readUnsignedShort() - 4
        if (n < 3) throw ErroreRemoto("Risposta del PC non valida")
        return In(ByteArray(n).also { ing.readFully(it) })
    }

    private fun dt(d: ByteArray) = tpkt(Out().u8(2).u8(0xF0).u8(0x80).dati(d).byte())
    private fun leggiDt(): In = leggiTpkt().also { it.salta(3) }

    // ------------------------------------------------------------------ canale MCS

    private fun ber(tag: Int, d: ByteArray): ByteArray {
        val o = Out()
        if (tag > 255) o.u16b(tag) else o.u8(tag)
        if (d.size < 128) o.u8(d.size) else o.u8(0x82).u16b(d.size)
        return o.dati(d).byte()
    }

    private fun intero(v: Int): ByteArray = ber(2, if (v < 128) byteArrayOf(v.toByte()) else if (v < 32768) Out().u16b(v).byte() else Out().u8(0).u16b(v).byte())
    private fun parametri(vararg v: Int): ByteArray = ber(0x30, Out().also { o -> v.forEach { o.dati(intero(it)) } }.byte())

    private fun leggiBer(i: In, tag: Int): In {
        val t = if (tag > 255) i.u16b() else i.u8()
        if (t != tag) throw ErroreRemoto("Risposta del PC non valida")
        var n = i.u8()
        if (n and 128 != 0) { val k = n and 127; n = 0; repeat(k) { n = (n shl 8) or i.u8() } }
        return i.pezzo(n)
    }

    private fun testoLargo(s: String, byte: Int): ByteArray =
        s.take(byte / 2 - 1).toByteArray(Charsets.UTF_16LE).copyOf(byte)

    private fun collegaMcs() {
        val core = Out().u16(0xC001).u16(216).u32(0x00080004).u16(larg).u16(alt).u16(0xCA01).u16(0xAA03)
            .u32(LAYOUT).u32(2600).dati(testoLargo("DeskPlus", 32)).u32(4).u32(0).u32(12).zeri(64)
            .u16(0xCA01).u16(1).u32(0).u16(24).u16(0x0F).u16(0x0003).zeri(64)
            .u8(if (leggero) 1 else 6).u8(0).u32(protocolloScelto)
        val dati = core.u16(0xC002).u16(12).u32(if (protocolloScelto == 0) 2 else 0).u32(0)
            .u16(0xC003).u16(8).u32(0).byte()
        val gcc = Out().hex("00 05 00 14 7C 00 01").u16b(0x8000 or (dati.size + 14))
            .hex("00 08 00 10 00 01 C0 00 44 75 63 61").u16b(0x8000 or dati.size).dati(dati).byte()
        dt(ber(0x7F65, Out().dati(ber(4, byteArrayOf(1))).dati(ber(4, byteArrayOf(1))).dati(ber(1, byteArrayOf(-1)))
            .dati(parametri(34, 2, 0, 1, 0, 1, 65535, 2)).dati(parametri(1, 1, 1, 1, 0, 1, 1056, 2))
            .dati(parametri(65535, 64535, 65535, 1, 0, 1, 65535, 2)).dati(ber(4, gcc)).byte()))

        val r = leggiBer(leggiDt(), 0x7F66)
        val esito = leggiBer(r, 0x0A).u8()
        if (esito != 0) throw ErroreRemoto("Il PC rifiuta il collegamento (MCS $esito)")
        leggiBer(r, 2); leggiBer(r, 0x30)
        val g = leggiBer(r, 4)
        // salta l'intestazione GCC fino alla firma «McDn» e alla lunghezza che la segue
        while (!(g.d[g.p] == 'M'.code.toByte() && g.resto > 6 && g.d[g.p + 1] == 'c'.code.toByte() && g.d[g.p + 2] == 'D'.code.toByte() && g.d[g.p + 3] == 'n'.code.toByte())) {
            g.salta(1); if (g.resto < 6) throw ErroreRemoto("Risposta del PC non valida")
        }
        g.salta(4); if (g.u8() and 128 != 0) g.u8()
        while (g.resto >= 4) {
            val t = g.u16(); val b = g.pezzo(g.u16() - 4)
            if (t == 0x0C03) canale = b.u16()
            else if (t == 0x0C02) {
                metodo = b.u32(); b.u32()
                if (metodo != 0) {
                    if (metodo != 2) throw ErroreRemoto("Il PC usa una cifratura non gestita (tipo $metodo).\nIn /etc/xrdp/xrdp.ini imposta crypt_level=high.")
                    val a = b.u32(); val c = b.u32()
                    casualeServer = b.dati(a); chiavePubblica(b.pezzo(c))
                }
            }
        }

        dt(byteArrayOf(0x04, 1, 0, 1, 0))           // Erect Domain
        dt(byteArrayOf(0x28))                       // Attach User
        val a = leggiDt()
        if (a.u8() and 0xFC != 0x2C || a.u8() != 0) throw ErroreRemoto("Il PC rifiuta il collegamento")
        utenteMcs = a.u16b()
        for (c in intArrayOf(utenteMcs + 1001, canale)) {
            dt(Out().u8(0x38).u16b(utenteMcs).u16b(c).byte())
            val k = leggiDt()
            if (k.u8() and 0xFC != 0x3C || k.u8() != 0) throw ErroreRemoto("Il PC rifiuta il collegamento")
        }
    }

    // ------------------------------------------------------------------ cifratura classica

    private var metodo = 0
    private var casualeServer = ByteArray(0)
    private var modulo = BigInteger.ZERO
    private var esponente = BigInteger.ZERO
    private var modLen = 0
    private var chiaveMac = ByteArray(0)
    private var cifraUsc: Chiave? = null
    private var cifraIng: Chiave? = null

    private fun chiavePubblica(b: In) {
        if (b.u32() and 0x7FFFFFFF == 1) {
            b.salta(12); if (b.u32() != 0x31415352) throw ErroreRemoto("Chiave del PC non valida")
            modLen = b.u32() - 8; b.salta(8)
            esponente = BigInteger.valueOf(b.u32().toLong() and 0xFFFFFFFFL)
            modulo = BigInteger(1, b.dati(modLen).reversedArray())
        } else {
            var ultimo = ByteArray(0)
            repeat(b.u32()) { ultimo = b.dati(b.u32()) }
            val k = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(ultimo)).publicKey as RSAPublicKey
            modulo = k.modulus; esponente = k.publicExponent; modLen = (modulo.bitLength() + 7) / 8
        }
    }

    private fun md5(vararg p: ByteArray): ByteArray = MessageDigest.getInstance("MD5").run { p.forEach { update(it) }; digest() }
    private fun sha1(vararg p: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").run { p.forEach { update(it) }; digest() }

    /** RC4 con il ricambio della chiave ogni 4096 pacchetti previsto da RDP. */
    private inner class Chiave(private val iniziale: ByteArray) {
        private var attuale = iniziale
        private var s = prepara(attuale)
        private var i = 0; private var j = 0; private var usi = 0

        private fun prepara(k: ByteArray): IntArray {
            val t = IntArray(256) { it }; var b = 0
            for (a in 0..255) { b = (b + t[a] + (k[a % k.size].toInt() and 255)) and 255; val x = t[a]; t[a] = t[b]; t[b] = x }
            i = 0; j = 0
            return t
        }

        private fun rc4(d: ByteArray, da: Int, n: Int) {
            for (q in da until da + n) {
                i = (i + 1) and 255; j = (j + s[i]) and 255
                val x = s[i]; s[i] = s[j]; s[j] = x
                d[q] = (d[q].toInt() xor s[(s[i] + s[j]) and 255]).toByte()
            }
        }

        fun applica(d: ByteArray, da: Int, n: Int) {
            if (usi == 4096) {
                val t = md5(iniziale, ByteArray(48) { 0x5C }, sha1(iniziale, ByteArray(40) { 0x36 }, attuale))
                s = prepara(t); rc4(t, 0, t.size)
                attuale = t; s = prepara(attuale); usi = 0
            }
            rc4(d, da, n); usi++
        }
    }

    private fun scambiaChiavi() {
        val mio = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val suo = casualeServer
        fun misto(s: ByteArray, l: String) = md5(s, sha1(l.toByteArray(Charsets.US_ASCII), s, mio, suo))
        val pre = mio.copyOf(24) + suo.copyOf(24)
        val maestro = misto(pre, "A") + misto(pre, "BB") + misto(pre, "CCC")
        chiaveMac = misto(maestro, "X")
        cifraIng = Chiave(md5(misto(maestro, "YY"), mio, suo))
        cifraUsc = Chiave(md5(misto(maestro, "ZZZ"), mio, suo))
        val c = BigInteger(1, mio.reversedArray()).modPow(esponente, modulo).toByteArray().reversedArray().copyOf(modLen)
        mcs(Out().u16(1).u16(0).u32(modLen + 8).dati(c).zeri(8).byte())
    }

    private fun firma(d: ByteArray): ByteArray =
        md5(chiaveMac, ByteArray(48) { 0x5C }, sha1(chiaveMac, ByteArray(40) { 0x36 }, Out().u32(d.size).byte(), d)).copyOf(8)

    // ------------------------------------------------------------------ invio

    private fun mcs(d: ByteArray) =
        dt(Out().u8(0x64).u16b(utenteMcs).u16b(canale).u8(0x70).u16b(0x8000 or d.size).dati(d).byte())

    /** Manda al canale principale, cifrando se serve. flag = intestazione di sicurezza (0 = nessuna con TLS). */
    @Synchronized private fun manda(d: ByteArray, flag: Int = 0) {
        val k = cifraUsc
        if (k != null) {
            val f = firma(d); val c = d.copyOf(); k.applica(c, 0, c.size)
            mcs(Out().u16(flag or 8).u16(0).dati(f).dati(c).byte())
        } else if (flag != 0) mcs(Out().u16(flag).u16(0).dati(d).byte())
        else mcs(d)
    }

    private fun mandaDati(tipo: Int, d: ByteArray) = manda(Out().u16(d.size + 18).u16(0x17).u16(utenteMcs + 1001)
        .u32(condivisione).u8(0).u8(1).u16(d.size + 4).u8(tipo).u8(0).u16(0).dati(d).byte())

    private fun mandaInfo() {
        fun t(s: String) = s.toByteArray(Charsets.UTF_16LE)
        val dom = if (utente.contains('\\')) t(utente.substringBefore('\\')) else ByteArray(0)
        val ut = t(utente.substringAfter('\\')); val pw = t(password)
        var flag = 0x1 or 0x2 or 0x10 or 0x20 or 0x40 or 0x100 or 0x80000
        if (ut.isNotEmpty() && pw.isNotEmpty()) flag = flag or 8
        val ind = t("0.0.0.0"); val dir = t("C:\\")
        val o = Out().u32(0).u32(flag).u16(dom.size).u16(ut.size).u16(pw.size).u16(0).u16(0)
            .dati(dom).u16(0).dati(ut).u16(0).dati(pw).u16(0).u16(0).u16(0)
            .u16(2).u16(ind.size + 2).dati(ind).u16(0).u16(dir.size + 2).dati(dir).u16(0).zeri(172).u32(0)
            .u32(if (leggero) 0x6F else 0x80).u16(0)
        manda(o.byte(), 0x40)
    }

    private fun scrivi() {
        var battito = System.nanoTime()
        try {
            while (!chiuso) {
                coda.poll(2, TimeUnit.SECONDS)?.invoke()
                val ora = System.nanoTime()
                if (!pronto) {
                    if (ora - ultimoArrivo > 60_000_000_000L) { muto = true; presa.close(); return }
                    continue
                }
                if (visibile && ora - battito > 10_000_000_000L) {
                    battito = ora
                    ridisegna(0, 0, 1, 1)
                    // la risposta deve arrivare: se per 45 s c'è silenzio il PC è sparito
                    if (ora - ultimoArrivo > 45_000_000_000L) { muto = true; presa.close(); return }
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: IOException) {
            try { presa.close() } catch (_: IOException) {}
        }
    }

    private fun ridisegna(x: Int, y: Int, w: Int, h: Int) =
        mandaDati(33, Out().u8(1).zeri(3).u16(x).u16(y).u16(x + w - 1).u16(y + h - 1).byte())

    override fun mostra(si: Boolean) {
        if (visibile == si) return
        ultimoArrivo = System.nanoTime()
        visibile = si
        if (pronto) coda.offer {
            if (si) {
                mandaDati(35, Out().u8(1).zeri(3).u16(0).u16(0).u16(larghezza - 1).u16(altezza - 1).byte())
                ridisegna(0, 0, larghezza, altezza)
            } else mandaDati(35, Out().u32(0).byte())
        }
    }

    private fun eventi(l: List<IntArray>) {
        if (!pronto || l.isEmpty()) return
        val o = Out().u16(l.size).u16(0)
        l.forEach { e -> o.u32(0).u16(e[0]).u16(e[1]).u16(e[2]).u16(e[3]) }
        val b = o.byte()
        coda.offer { mandaDati(28, b) }
    }

    private var bottoniPrima = 0

    override fun mouse(x: Int, y: Int, bottoni: Int) {
        if (larghezza == 0) return
        val a = x.coerceIn(0, larghezza - 1); val b = y.coerceIn(0, altezza - 1)
        val l = ArrayList<IntArray>()
        val cambiati = bottoni xor bottoniPrima
        if (cambiati == 0) l.add(intArrayOf(0x8001, 0x0800, a, b))
        for ((bit, f) in BOTTONI) if (cambiati and bit != 0)
            l.add(intArrayOf(0x8001, f or (if (bottoni and bit != 0) 0x8000 else 0), a, b))
        for ((bit, f) in ROTELLE) if (cambiati and bottoni and bit != 0) l.add(intArrayOf(0x8001, f, a, b))
        bottoniPrima = bottoni
        eventi(l)
    }

    // ------------------------------------------------------------------ tastiera

    private val giuAdesso = HashMap<Int, Int>()

    private fun scan(codice: Int, giu: Boolean) =
        intArrayOf(4, (if (codice and ESTESO != 0) 0x100 else 0) or (if (giu) 0 else 0xC000), codice and 0xFF, 0)

    private fun premuto(vararg s: Int) = s.any { giuAdesso.containsKey(it) }

    override fun tasto(sim: Int, giu: Boolean) {
        val l = ArrayList<IntArray>()
        if (!giu) {
            val c = giuAdesso.remove(sim) ?: return
            if (c != 0) l.add(scan(c, false))
            eventi(l); return
        }
        val speciale = SPECIALI[sim]
        if (speciale != null) {
            giuAdesso[sim] = speciale; l.add(scan(speciale, true)); eventi(l); return
        }
        val cp = if (sim and 0xFF000000.toInt() == 0x01000000) sim and 0xFFFFFF else sim
        var t = CARATTERI[cp]
        var maiuscole = false
        if (t == null) { // È, À, Ò…: sulla tastiera italiana si fanno con Bloc Maiusc
            t = CARATTERI[Character.toLowerCase(cp)]; maiuscole = t != null && Character.isUpperCase(cp)
            if (!maiuscole) t = null
        }
        if (t == null) {
            if (unicode) Character.toChars(cp).forEach { c ->
                l.add(intArrayOf(5, 0, c.code, 0)); l.add(intArrayOf(5, 0x8000, c.code, 0))
            }
            eventi(l); return
        }
        val codice = t shr 2
        val vuoleShift = t and 1 != 0; val vuoleAltGr = t and 2 != 0
        val haShift = premuto(Tasti.SHIFT, 0xFFE2); val haAltGr = premuto(Tasti.ALTGR)
        // Shift dalla barra + lettera minuscola resta Shift+lettera
        val lasciaShift = haShift && !vuoleShift && Character.isLetter(cp)
        val prima = ArrayList<IntArray>(); val dopo = ArrayList<IntArray>()
        fun cambia(ora: Boolean, serve: Boolean, c: Int) {
            if (ora == serve) return
            prima.add(scan(c, serve)); dopo.add(0, scan(c, ora))
        }
        if (!lasciaShift) {
            if (haShift && !vuoleShift && giuAdesso.containsKey(0xFFE2)) cambia(true, false, 0x36)
            if (!haShift || giuAdesso.containsKey(Tasti.SHIFT) || vuoleShift) cambia(haShift, vuoleShift, 0x2A)
        }
        cambia(haAltGr, vuoleAltGr, 0x38 or ESTESO)
        if (maiuscole) { l.add(scan(0x3A, true)); l.add(scan(0x3A, false)) }
        l.addAll(prima); l.add(scan(codice, true)); l.addAll(dopo)
        if (maiuscole) { l.add(scan(0x3A, true)); l.add(scan(0x3A, false)) }
        giuAdesso[sim] = codice
        eventi(l)
    }

    // ------------------------------------------------------------------ ricezione

    private var licenza = true

    private fun ricevi() {
        val a = ing.readUnsignedByte()
        ultimoArrivo = System.nanoTime()
        if (a and 3 == 0) { veloce(a); return }
        if (a != 3) throw ErroreRemoto("Risposta del PC non valida")
        ing.readUnsignedByte()
        val n = ing.readUnsignedShort() - 4
        if (n < 3) throw ErroreRemoto("Risposta del PC non valida")
        val i = In(ByteArray(n).also { ing.readFully(it) })
        i.u8(); if (i.u8() and 0xF0 == 0x80) throw EOFException(); i.u8()
        val t = i.u8()
        if (t shr 2 == 8) throw EOFException()  // fine del collegamento
        if (t shr 2 != 26) return
        i.salta(2); val can = i.u16b(); i.u8()
        val l = i.u8(); if (l and 128 != 0) i.u8()
        if (can != canale) return
        if (metodo != 0 || licenza) {
            val f = i.u16(); i.u16()
            if (metodo != 0 && f and 8 != 0) { i.salta(8); cifraIng!!.applica(i.d, i.p, i.resto) }
            if (f and 0x80 != 0) {
                val m = i.u8()
                if (m == 1) { // xrdp lo chiede sempre: basta rispondere «nessuna licenza»
                    manda(Out().u8(0xFF).u8(3).u16(16).u32(2).u32(2).u16(4).u16(0).byte(), 0x80)
                    return
                }
                if (m != 0xFF && m != 3) throw ErroreRemoto("Il PC chiede una licenza Desktop remoto, che DeskPlus non gestisce")
                licenza = false
                return
            }
            if (metodo == 0) i.p -= 4 // con TLS solo la licenza ha questa intestazione
        }
        while (i.resto >= 6) {
            val lung = i.u16()
            if (lung == 0x8000) return
            if (lung < 6) return
            val b = i.pezzo(minOf(lung - 2, i.resto))
            val tipo = b.u16() and 15
            b.u16()
            when (tipo) {
                1 -> attiva(b)
                6 -> pronto = false
                7 -> dati(b)
            }
        }
    }

    private fun dati(b: In) {
        b.salta(8)
        val tipo = b.u8(); val compr = b.u8(); b.u16()
        if (compr and 0x20 != 0) throw ErroreRemoto("Dati compressi non previsti")
        when (tipo) {
            2 -> aggiornamento(b)
            27 -> { val m = b.u16(); b.u16()
                when (m) {
                    1 -> if (b.u32() == 0) nessunCursore() else cursoreBase()
                    6 -> cursore(b, 24)
                    7 -> cursoreSalvato(b.u16())
                    8 -> cursore(b, b.u16())
                } }
            40 -> {
                pronto = true
                licenza = false
                giuAdesso.clear()
                eventi(listOf(intArrayOf(0, 0, 0, 0)))
                if (!visibile) coda.offer { mandaDati(35, Out().u32(0).byte()) }
            }
            47 -> motivoFine = b.u32()
        }
    }

    private fun attiva(b: In) {
        condivisione = b.u32()
        val s = b.u16(); b.u16(); b.salta(s)
        val n = b.u16(); b.u16()
        var w = larg; var h = alt; var bpp = 32
        repeat(n) {
            val t = b.u16(); val c = b.pezzo(b.u16() - 4)
            if (t == 2) { bpp = c.u16(); c.salta(6); w = c.u16(); h = c.u16() }
            if (t == 13) unicode = c.u16() and 0x10 != 0
        }
        if (w == 0 || h == 0 || w.toLong() * h > 64_000_000L) throw ErroreRemoto("Dimensione dello schermo non valida (${w}×$h)")

        val c = Out()
        var quante = 0
        fun cap(t: Int, d: Out) { val x = d.byte(); c.u16(t).u16(x.size + 4).dati(x); quante++ }
        cap(1, Out().u16(1).u16(3).u16(0x200).u16(0).u16(0).u16(0x0405).u16(0).u16(0).u16(0).u8(1).u8(1))
        cap(2, Out().u16(bpp).u16(1).u16(1).u16(1).u16(w).u16(h).u16(0).u16(1).u16(1).u8(0).u8(0).u16(1).u16(0))
        // nessun «ordine di disegno»: il server manda sempre immagini
        cap(3, Out().zeri(20).u16(1).u16(20).u16(0).u16(1).u16(0).u16(0x0A).zeri(32).zeri(20))
        cap(4, Out().zeri(36))
        cap(5, Out().u16(0).u16(0).u16(2).u16(2))
        cap(7, Out().zeri(8))
        cap(8, Out().u16(1).u16(CURSORI).u16(CURSORI))
        cap(9, Out().u16(0).u16(0))
        cap(10, Out().u16(6).u16(0))
        cap(12, Out().u16(0).u16(0))
        cap(13, Out().u16(0x15).u16(0).u32(LAYOUT).u32(4).u32(0).u32(12).zeri(64))
        cap(14, Out().u16(1).u16(0))
        cap(15, Out().u32(0))
        cap(16, Out().zeri(48))
        cap(17, Out().zeri(8))
        cap(20, Out().u32(0))
        cap(26, Out().u32(MAX_PEZZI))
        val caps = c.byte()
        val nome = "DeskPlus\u0000".toByteArray(Charsets.US_ASCII)
        val d = Out().u32(condivisione).u16(0x03EA).u16(nome.size).u16(caps.size + 4).dati(nome).u16(quante).u16(0).dati(caps).byte()
        manda(Out().u16(d.size + 6).u16(0x13).u16(utenteMcs + 1001).dati(d).byte())
        mandaDati(31, Out().u16(1).u16(1002).byte())
        mandaDati(20, Out().u16(4).u16(0).u32(0).byte())
        mandaDati(20, Out().u16(1).u16(0).u32(0).byte())
        mandaDati(39, Out().u16(0).u16(0).u16(3).u16(50).byte())

        if (w != larghezza || h != altezza) {
            pixel = IntArray(w * h) { 0xFF000000.toInt() }
            larghezza = w; altezza = h
            ascolto.dimensione(w, h)
        }
    }

    private val pezzi = ByteArrayOutputStream()

    /** Aggiornamenti «fast path». */
    private fun veloce(a: Int) {
        var n = ing.readUnsignedByte(); var testa = 2
        if (n and 128 != 0) { n = ((n and 127) shl 8) or ing.readUnsignedByte(); testa = 3 }
        n -= testa
        if (n < 0) throw ErroreRemoto("Risposta del PC non valida")
        val i = In(ByteArray(n).also { ing.readFully(it) })
        if (a and 0x80 != 0) { i.salta(8); cifraIng?.applica(i.d, i.p, i.resto) }
        while (i.resto >= 3) {
            val t = i.u8()
            if (t and 0xC0 != 0) i.u8().let { if (it and 0x20 != 0) throw ErroreRemoto("Dati compressi non previsti") }
            var p = i.pezzo(i.u16())
            when (t shr 4 and 3) {
                2 -> { pezzi.reset(); pezzi.write(p.d, p.p, p.resto); continue }
                3 -> { aggiungi(p); continue }
                1 -> { aggiungi(p); p = In(pezzi.toByteArray()); pezzi.reset() }
            }
            when (t and 15) {
                1 -> aggiornamento(p)
                5 -> nessunCursore()
                6 -> cursoreBase()
                9 -> cursore(p, 24)
                10 -> cursoreSalvato(p.u16())
                11 -> cursore(p, p.u16())
            }
        }
    }

    private fun aggiungi(p: In) {
        if (pezzi.size() + p.resto > MAX_PEZZI * 2) throw ErroreRemoto("Dati dello schermo non validi")
        pezzi.write(p.d, p.p, p.resto)
    }

    private fun aggiornamento(b: In) {
        if (b.u16() != 1) return
        repeat(b.u16()) {
            val x = b.u16(); val y = b.u16(); val x2 = b.u16(); val y2 = b.u16()
            val w = b.u16(); val h = b.u16(); val bpp = b.u16(); val f = b.u16()
            var n = b.u16()
            if (f and 1 != 0 && f and 0x400 == 0) { b.salta(8); n -= 8 }
            val a = b.p; b.salta(n)
            if (w == 0 || h == 0) return@repeat
            val im = when {
                f and 1 == 0 -> RdpImmagini.grezza(b.d, a, n, w, h, bpp)
                bpp == 32 -> RdpImmagini.planar(b.d, a, n, w, h)
                else -> RdpImmagini.rle(b.d, a, n, w, h, bpp)
            }
            val rw = minOf(w, x2 - x + 1, larghezza - x); val rh = minOf(h, y2 - y + 1, altezza - y)
            if (rw > 0 && rh > 0) {
                for (r in 0 until rh) System.arraycopy(im, r * w, pixel, (y + r) * larghezza + x, rw)
                ascolto.aggiornato(x, y, rw, rh)
            }
        }
    }

    // ------------------------------------------------------------------ puntatore

    private class Cur(val p: IntArray, val w: Int, val h: Int, val x: Int, val y: Int)
    private val cursori = arrayOfNulls<Cur>(CURSORI)

    private fun nessunCursore() = ascolto.cursore(IntArray(1), 1, 1, 0, 0)
    private fun cursoreBase() = ascolto.cursore(IntArray(0), 0, 0, 0, 0)
    private fun cursoreSalvato(i: Int) { cursori.getOrNull(i)?.let { ascolto.cursore(it.p, it.w, it.h, it.x, it.y) } }

    private fun cursore(b: In, bpp: Int) {
        val i = b.u16(); val hx = b.u16(); val hy = b.u16(); val w = b.u16(); val h = b.u16()
        val na = b.u16(); val nx = b.u16()
        if (w > 384 || h > 384) return
        val xo = b.pezzo(nx); val an = b.pezzo(na)
        val rx = (w * bpp + 15) / 16 * 2; val ra = (w + 15) / 16 * 2
        if (rx * h > nx || (bpp != 32 && ra * h > na)) return
        val p = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val q = xo.p + (h - 1 - y) * rx
            fun v(o: Int) = xo.d[o].toInt() and 255
            val masc = ra * h <= na && an.d[an.p + (h - 1 - y) * ra + x / 8].toInt() shr (7 - x % 8) and 1 != 0
            var alfa = 255
            val c = when (bpp) {
                1 -> if (v(q + x / 8) shr (7 - x % 8) and 1 != 0) 0xFFFFFF else 0
                15, 16 -> RdpImmagini.colore(v(q + x * 2) or (v(q + x * 2 + 1) shl 8), bpp) and 0xFFFFFF
                24 -> v(q + x * 3) or (v(q + x * 3 + 1) shl 8) or (v(q + x * 3 + 2) shl 16)
                32 -> { alfa = v(q + x * 4 + 3); v(q + x * 4) or (v(q + x * 4 + 1) shl 8) or (v(q + x * 4 + 2) shl 16) }
                else -> return
            }
            // maschera accesa + colore = punto «invertito»: si mostra nero
            p[y * w + x] = if (masc) (if (c == 0 || bpp == 32 && alfa == 0) 0 else 0xFF000000.toInt()) else (alfa shl 24) or c
        }
        if (i < CURSORI) cursori[i] = Cur(p, w, h, hx, hy)
        ascolto.cursore(p, w, h, hx, hy)
    }

    companion object {
        private const val LAYOUT = 0x0410 // tastiera italiana
        private const val CURSORI = 25
        private const val MAX_PEZZI = 0x200000
        private const val ESTESO = 0x100

        private val BOTTONI = listOf(1 to 0x1000, 4 to 0x2000, 2 to 0x4000)
        private val ROTELLE = listOf(8 to 0x0278, 16 to 0x0388, 32 to 0x0588, 64 to 0x0478)

        private val SPECIALI: Map<Int, Int> = HashMap<Int, Int>().apply {
            putAll(mapOf(
                Tasti.ESC to 0x01, Tasti.INDIETRO to 0x0E, Tasti.TAB to 0x0F, Tasti.INVIO to 0x1C, 0xFF8D to (0x1C or ESTESO),
                Tasti.CTRL to 0x1D, 0xFFE4 to (0x1D or ESTESO), Tasti.SHIFT to 0x2A, 0xFFE2 to 0x36,
                Tasti.ALT to 0x38, Tasti.ALTGR to (0x38 or ESTESO), Tasti.SUPER to (0x5B or ESTESO), 0xFFEC to (0x5C or ESTESO),
                0xFFE5 to 0x3A, Tasti.INIZIO to (0x47 or ESTESO), Tasti.SU to (0x48 or ESTESO), Tasti.PAG_SU to (0x49 or ESTESO),
                Tasti.SINISTRA to (0x4B or ESTESO), Tasti.DESTRA to (0x4D or ESTESO), Tasti.FINE to (0x4F or ESTESO),
                Tasti.GIU to (0x50 or ESTESO), Tasti.PAG_GIU to (0x51 or ESTESO), Tasti.INS to (0x52 or ESTESO),
                Tasti.CANC to (0x53 or ESTESO), 0xFF61 to (0x37 or ESTESO)))
            for (i in 0..9) put(Tasti.F1 + i, 0x3B + i)
            put(Tasti.F1 + 10, 0x57); put(Tasti.F1 + 11, 0x58)
        }

        /** Tastiera italiana: carattere → codice del tasto ×4 + (1 = Shift, 2 = AltGr). */
        private val CARATTERI: Map<Int, Int> = HashMap<Int, Int>().apply {
            fun riga(primo: Int, normali: String, shift: String) {
                normali.forEachIndexed { i, c -> put(c.code, (primo + i) shl 2) }
                shift.forEachIndexed { i, c -> put(c.code, ((primo + i) shl 2) or 1) }
            }
            riga(2, "1234567890'ì", "!\"£$%&/()=?^")
            riga(16, "qwertyuiopè+", "QWERTYUIOPé*")
            riga(30, "asdfghjklòà", "ASDFGHJKLç°")
            riga(44, "zxcvbnm,.-", "ZXCVBNM;:_")
            riga(41, "\\", "|"); riga(43, "ù", "§"); riga(86, "<", ">"); riga(57, " ", "")
            for ((c, k) in listOf('@' to 39, '#' to 40, '[' to 26, ']' to 27, '€' to 18, '`' to 12, '~' to 13)) put(c.code, (k shl 2) or 2)
            put('{'.code, (26 shl 2) or 3); put('}'.code, (27 shl 2) or 3)
        }
    }
}
