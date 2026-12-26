package it.deskplus

/** Decompressione delle immagini RDP: «Interleaved RLE» (15/16/24 bit) e «Planar» (32 bit). */
internal object RdpImmagini {
    private const val NERO = 0xFF000000.toInt()

    private fun rotta(): Nothing = throw ErroreRemoto("Dati dello schermo non validi")

    fun colore(v: Int, bpp: Int): Int = when (bpp) {
        16 -> { val r = v shr 11 and 31; val g = v shr 5 and 63; val b = v and 31
            NERO or ((r shl 3 or (r shr 2)) shl 16) or ((g shl 2 or (g shr 4)) shl 8) or (b shl 3 or (b shr 2)) }
        15 -> { val r = v shr 10 and 31; val g = v shr 5 and 31; val b = v and 31
            NERO or ((r shl 3 or (r shr 2)) shl 16) or ((g shl 3 or (g shr 2)) shl 8) or (b shl 3 or (b shr 2)) }
        else -> NERO or v
    }

    /** Righe non compresse, dal basso verso l'alto, allineate a 4 byte. Risultato dall'alto, ARGB. */
    fun grezza(d: ByteArray, o: Int, n: Int, w: Int, h: Int, bpp: Int): IntArray {
        val by = (bpp + 7) / 8
        val riga = (w * by + 3) / 4 * 4
        if (by !in 2..4 || riga * h > n) rotta()
        val r = IntArray(w * h)
        for (y in 0 until h) {
            var s = o + (h - 1 - y) * riga
            for (x in 0 until w) {
                var v = (d[s].toInt() and 255) or ((d[s + 1].toInt() and 255) shl 8)
                if (by > 2) v = v or ((d[s + 2].toInt() and 255) shl 16)
                r[y * w + x] = colore(v, bpp); s += by
            }
        }
        return r
    }

    fun rle(d: ByteArray, da: Int, n: Int, w: Int, h: Int, bpp: Int): IntArray {
        val tre = bpp == 24
        if (!tre && bpp != 16 && bpp != 15) rotta()
        val tot = w * h
        val u = IntArray(tot) // valori grezzi, dal basso verso l'alto
        var s = da; val fine = da + n
        val bianco = if (tre) 0xFFFFFF else if (bpp == 16) 0xFFFF else 0x7FFF
        var fg = bianco
        var p = 0
        var inserisci = false
        var primaRiga = true
        fun b(): Int { if (s >= fine) rotta(); return d[s++].toInt() and 255 }
        fun b2(): Int = b() or (b() shl 8)
        fun col(): Int = if (tre) b2() or (b() shl 16) else b2()
        fun sopra(): Int = if (p >= w) u[p - w] else 0
        fun metti(v: Int) { if (p >= tot) rotta(); u[p++] = v }
        fun maschera(m: Int, k: Int) { for (i in 0 until k) metti(if (m shr i and 1 != 0) sopra() xor fg else sopra()) }

        while (s < fine && p < tot) {
            if (primaRiga && p >= w) { primaRiga = false; inserisci = false }
            val t = b()
            // tipo: 0 sfondo, 1 primo piano, 2 maschera, 3 colore ripetuto, 4 colori, 5 due colori alternati
            var tipo = -1; var l = 0; var nuovoFg = false
            when {
                t < 0xA0 -> {
                    tipo = t shr 5; l = t and 31
                    l = if (tipo == 2) (if (l == 0) b() + 1 else l * 8) else if (l == 0) b() + 32 else l
                }
                t in 0xC0..0xEF -> {
                    l = t and 15
                    when (t shr 4) {
                        0xC -> { tipo = 1; nuovoFg = true; if (l == 0) l = b() + 16 }
                        0xD -> { tipo = 2; nuovoFg = true; l = if (l == 0) b() + 1 else l * 8 }
                        else -> { tipo = 5; if (l == 0) l = b() + 16 }
                    }
                }
                t == 0xF9 -> { maschera(0x03, 8); inserisci = false; continue }
                t == 0xFA -> { maschera(0x05, 8); inserisci = false; continue }
                t == 0xFD -> { metti(bianco); inserisci = false; continue }
                t == 0xFE -> { metti(0); inserisci = false; continue }
                t in 0xF0..0xF8 && t != 0xF5 -> {
                    l = b2()
                    when (t) {
                        0xF6 -> { tipo = 1; nuovoFg = true }
                        0xF7 -> { tipo = 2; nuovoFg = true }
                        0xF8 -> tipo = 5
                        else -> tipo = t - 0xF0
                    }
                }
                else -> rotta()
            }
            if (nuovoFg) fg = col()
            when (tipo) {
                0 -> {
                    if (inserisci && l > 0) { metti(sopra() xor fg); l-- }
                    repeat(l) { metti(sopra()) }
                }
                1 -> repeat(l) { metti(sopra() xor fg) }
                2 -> { while (l > 0) { val k = minOf(8, l); maschera(b(), k); l -= k } }
                3 -> { val c = col(); repeat(l) { metti(c) } }
                4 -> repeat(l) { metti(col()) }
                5 -> { val c1 = col(); val c2 = col(); repeat(l) { metti(c1); metti(c2) } }
            }
            inserisci = tipo == 0
        }
        val r = IntArray(tot)
        for (y in 0 until h) { val q = (h - 1 - y) * w; for (x in 0 until w) r[y * w + x] = colore(u[q + x], bpp) }
        return r
    }

    fun planar(d: ByteArray, da: Int, n: Int, w: Int, h: Int): IntArray {
        var s = da; val fine = da + n
        fun b(): Int { if (s >= fine) rotta(); return d[s++].toInt() and 255 }
        val t = b()
        if (t and 7 != 0) rotta() // perdita di colore: non dichiarata tra le nostre capacità
        val compressa = t and 0x10 != 0
        val r = IntArray(w * h) { NERO }
        val riga = IntArray(w)
        val piani = if (t and 0x20 != 0) intArrayOf(16, 8, 0) else intArrayOf(-1, 16, 8, 0)
        for (sposta in piani) {
            riga.fill(0)
            for (y in h - 1 downTo 0) {
                if (!compressa) for (x in 0 until w) riga[x] = b()
                else {
                    val prima = y == h - 1
                    var x = 0; var ultimo = 0
                    while (x < w) {
                        val c = b()
                        var run = c and 15; var raw = c shr 4
                        if (run == 1) { run = raw + 16; raw = 0 } else if (run == 2) { run = raw + 32; raw = 0 }
                        if (x + raw + run > w || raw + run == 0) rotta()
                        repeat(raw) {
                            val v = b()
                            ultimo = if (prima) v else if (v and 1 != 0) -((v shr 1) + 1) else v shr 1
                            riga[x] = if (prima) ultimo else riga[x] + ultimo and 255; x++
                        }
                        repeat(run) { riga[x] = if (prima) ultimo else riga[x] + ultimo and 255; x++ }
                    }
                }
                if (sposta >= 0) { val o = y * w; for (x in 0 until w) r[o + x] = r[o + x] or (riga[x] shl sposta) }
            }
        }
        return r
    }
}
