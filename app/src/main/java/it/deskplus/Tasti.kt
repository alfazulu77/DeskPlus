package it.deskplus

import android.view.KeyEvent

/** Codici dei tasti usati da VNC (keysym X11). */
object Tasti {
    const val INDIETRO = 0xFF08
    const val TAB = 0xFF09
    const val INVIO = 0xFF0D
    const val ESC = 0xFF1B
    const val CANC = 0xFFFF
    const val INIZIO = 0xFF50
    const val SINISTRA = 0xFF51
    const val SU = 0xFF52
    const val DESTRA = 0xFF53
    const val GIU = 0xFF54
    const val PAG_SU = 0xFF55
    const val PAG_GIU = 0xFF56
    const val FINE = 0xFF57
    const val INS = 0xFF63
    const val F1 = 0xFFBE
    const val SHIFT = 0xFFE1
    const val CTRL = 0xFFE3
    const val ALT = 0xFFE9
    const val ALTGR = 0xFE03
    const val SUPER = 0xFFEB

    /** Carattere Unicode → tasto. */
    fun carattere(cp: Int): Int = when (cp) {
        10, 13 -> INVIO
        9 -> TAB
        8 -> INDIETRO
        else -> if (cp in 0x20..0x7E || cp in 0xA0..0xFF) cp else 0x01000000 or cp
    }

    private val speciali = mapOf(
        KeyEvent.KEYCODE_DEL to INDIETRO, KeyEvent.KEYCODE_FORWARD_DEL to CANC,
        KeyEvent.KEYCODE_TAB to TAB, KeyEvent.KEYCODE_ENTER to INVIO, KeyEvent.KEYCODE_NUMPAD_ENTER to 0xFF8D,
        KeyEvent.KEYCODE_ESCAPE to ESC, KeyEvent.KEYCODE_INSERT to INS,
        KeyEvent.KEYCODE_MOVE_HOME to INIZIO, KeyEvent.KEYCODE_MOVE_END to FINE,
        KeyEvent.KEYCODE_PAGE_UP to PAG_SU, KeyEvent.KEYCODE_PAGE_DOWN to PAG_GIU,
        KeyEvent.KEYCODE_DPAD_UP to SU, KeyEvent.KEYCODE_DPAD_DOWN to GIU,
        KeyEvent.KEYCODE_DPAD_LEFT to SINISTRA, KeyEvent.KEYCODE_DPAD_RIGHT to DESTRA,
        KeyEvent.KEYCODE_SHIFT_LEFT to SHIFT, KeyEvent.KEYCODE_SHIFT_RIGHT to 0xFFE2,
        KeyEvent.KEYCODE_CTRL_LEFT to CTRL, KeyEvent.KEYCODE_CTRL_RIGHT to 0xFFE4,
        KeyEvent.KEYCODE_ALT_LEFT to ALT, KeyEvent.KEYCODE_ALT_RIGHT to ALTGR,
        KeyEvent.KEYCODE_META_LEFT to SUPER, KeyEvent.KEYCODE_META_RIGHT to 0xFFEC,
        KeyEvent.KEYCODE_CAPS_LOCK to 0xFFE5, KeyEvent.KEYCODE_SYSRQ to 0xFF61, KeyEvent.KEYCODE_BREAK to 0xFF13
    )

    /** Tasto di una tastiera vera (o di una tastiera a schermo che manda tasti) → keysym, 0 se non serve. */
    fun daEvento(e: KeyEvent): Int {
        speciali[e.keyCode]?.let { return it }
        if (e.keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) return F1 + e.keyCode - KeyEvent.KEYCODE_F1
        // Ctrl, Alt sinistro e Super viaggiano come tasti a parte: qui serve solo la lettera
        val via = KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_META_MASK
        var meta = e.metaState and via.inv()
        if (meta and KeyEvent.META_ALT_RIGHT_ON == 0) meta = meta and KeyEvent.META_ALT_ON.inv()
        val u = e.getUnicodeChar(meta)
        // accenti «morti» (es. tastiera internazionale): si manda il segno da solo
        val cp = if (u and android.view.KeyCharacterMap.COMBINING_ACCENT != 0) u and android.view.KeyCharacterMap.COMBINING_ACCENT_MASK else u
        return if (cp == 0) 0 else carattere(cp)
    }
}
