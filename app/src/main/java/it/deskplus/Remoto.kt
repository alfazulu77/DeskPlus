package it.deskplus

import java.io.IOException

/** Errore con un messaggio già pronto da mostrare. */
open class ErroreRemoto(m: String) : IOException(m)

/** Il PC chiede una password (mancante o sbagliata). */
class ErrorePassword(m: String) : ErroreRemoto(m)

/** Il PC si presenta con un certificato diverso da quello della prima volta. */
class ErroreCertificato(val impronta: String) : ErroreRemoto(
    "Il PC si presenta con un certificato diverso da quello già salvato.\n\n" +
        "È normale se hai reinstallato il sistema o xrdp. Se non hai cambiato nulla, non continuare.")

/** Un collegamento a un desktop, qualunque sia il protocollo. */
interface Remoto {
    /** Tutte le chiamate arrivano dal thread di rete. */
    interface Ascolto {
        fun dimensione(w: Int, h: Int)
        fun aggiornato(x: Int, y: Int, w: Int, h: Int)
        fun cursore(pixel: IntArray, w: Int, h: Int, px: Int, py: Int)
    }

    val larghezza: Int
    val altezza: Int
    /** Schermo del PC, un intero ARGB per punto. */
    val pixel: IntArray

    /** Collega e resta in ascolto: ritorna solo dopo chiudi(), altrimenti lancia un errore. */
    fun esegui()
    fun chiudi()
    /** In secondo piano non servono immagini. */
    fun mostra(si: Boolean)
    /** Bottoni: 1 sinistro, 2 centrale, 4 destro, 8/16 rotella su/giù, 32/64 rotella sinistra/destra. */
    fun mouse(x: Int, y: Int, bottoni: Int)
    /** sim = codice X11 del tasto (vedi Tasti). */
    fun tasto(sim: Int, giu: Boolean)
}
