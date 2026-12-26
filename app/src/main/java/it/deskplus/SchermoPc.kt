package it.deskplus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Mostra lo schermo del PC e traduce i gesti in mouse e la tastiera del telefono in tasti.
 *
 * Gesti: tocco = clic · doppio tocco = doppio clic · tieni premuto o tocco con due dita = clic destro ·
 * doppio tocco tenendo il secondo = trascina · due dita su/giù = rotella · pizzico = zoom.
 */
class SchermoPc(c: Context) : View(c) {

    interface Comandi {
        fun mouse(x: Int, y: Int, bottoni: Int)
        fun premi(sim: Int)
        fun tasto(sim: Int, giu: Boolean)
    }

    var comandi: Comandi? = null
    var touchpad = true
        set(v) { field = v; invalidate() }

    private val dens = resources.displayMetrics.density
    private val h = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------------ immagine

    @Volatile private var bmp: Bitmap? = null
    private var cursoreBmp: Bitmap? = null
    private var cpx = 0; private var cpy = 0
    private val pennello = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pFreccia = Paint(Paint.ANTI_ALIAS_FLAG)
    private val freccia = Path().apply {
        moveTo(0f, 0f); lineTo(0f, 17f); lineTo(4f, 13.2f); lineTo(6.8f, 19.5f); lineTo(9.4f, 18.3f)
        lineTo(6.7f, 12.2f); lineTo(12f, 12f); close()
    }

    private var scala = 1f
    private var dx = 0f
    private var dy = 0f
    private var cx = 0f // puntatore, in punti del PC
    private var cy = 0f

    /** Dal thread di rete. */
    fun nuovaDimensione(w: Int, h2: Int) {
        val b = Bitmap.createBitmap(w, h2, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.BLACK)
        b.setHasAlpha(false)
        bmp = b
        h.post { if (bmp === b) { cx = w / 2f; cy = h2 / 2f; adatta() } }
    }

    /** Dal thread di rete: copia il rettangolo cambiato nell'immagine. */
    fun aggiorna(pixel: IntArray, larg: Int, x: Int, y: Int, w: Int, alt: Int) {
        val b = bmp ?: return
        if (b.width != larg || x + w > b.width || y + alt > b.height) return
        b.setPixels(pixel, y * larg + x, larg, x, y, w, alt)
        postInvalidateOnAnimation()
    }

    /** Dal thread di rete. */
    fun nuovoCursore(p: IntArray, w: Int, alt: Int, px: Int, py: Int) {
        val visibile = w > 0 && alt > 0 && p.any { it != 0 }
        val b = if (visibile) Bitmap.createBitmap(p, w, alt, Bitmap.Config.ARGB_8888) else null
        h.post { cursoreBmp = b; cpx = px; cpy = py; invalidate() }
    }

    private fun scalaIntera(): Float {
        val b = bmp ?: return 1f
        if (width == 0 || height == 0) return 1f
        return minOf(width.toFloat() / b.width, height.toFloat() / b.height)
    }

    private fun scalaPiena(): Float {
        val b = bmp ?: return 1f
        if (width == 0 || height == 0) return 1f
        return maxOf(width.toFloat() / b.width, height.toFloat() / b.height)
    }

    /** Tutto il desktop nello schermo. */
    fun adatta() { scala = scalaIntera(); limita(); invalidate() }

    /** Alterna «tutto il desktop» e «riempi lo schermo» attorno al puntatore. */
    fun alternaZoom() {
        if (scala > scalaIntera() * 1.02f) { adatta(); return }
        val piena = scalaPiena()
        scala = if (piena > scala * 1.15f) piena else scala * 2f
        dx = width / 2f - cx * scala; dy = height / 2f - cy * scala
        limita(); invalidate()
    }

    private fun limita() {
        val b = bmp ?: return
        val w = b.width * scala; val a = b.height * scala
        dx = if (w <= width) (width - w) / 2 else dx.coerceIn(width - w, 0f)
        dy = if (a <= height) (height - a) / 2 else dy.coerceIn(height - a, 0f)
    }

    /** Sposta la vista perché il puntatore resti visibile, con un po' di margine. */
    private fun segui() {
        val mx = width * 0.12f; val my = height * 0.12f
        val sx = cx * scala + dx; val sy = cy * scala + dy
        if (sx < mx) dx += mx - sx else if (sx > width - mx) dx -= sx - (width - mx)
        if (sy < my) dy += my - sy else if (sy > height - my) dy -= sy - (height - my)
        limita()
    }

    override fun onSizeChanged(w: Int, h2: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h2, ow, oh)
        val b = bmp ?: return
        // si apre la tastiera (cambia solo l'altezza): lo zoom resta e si tiene in vista il puntatore
        if (w == ow && oh > 0) { segui(); return }
        val eraIntera = ow == 0 || oh == 0 || scala <= minOf(ow.toFloat() / b.width, oh.toFloat() / b.height) * 1.02f
        if (eraIntera) adatta() else { scala = maxOf(scala, scalaIntera()); segui() }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val b = bmp ?: return
        c.save()
        c.translate(dx, dy); c.scale(scala, scala)
        pennello.isFilterBitmap = abs(scala - 1f) > 0.001f
        c.drawBitmap(b, 0f, 0f, pennello)
        c.restore()

        // puntatore: quello del PC, mai più piccolo di quanto si riesca a vedere
        c.save()
        c.translate(cx * scala + dx, cy * scala + dy)
        val cur = cursoreBmp
        if (cur != null) {
            val s = maxOf(scala, dens * 0.55f)
            c.scale(s, s)
            pennello.isFilterBitmap = true
            c.drawBitmap(cur, -cpx.toFloat(), -cpy.toFloat(), pennello)
        } else if (touchpad) {
            c.scale(dens * 0.8f, dens * 0.8f)
            pFreccia.style = Paint.Style.FILL; pFreccia.color = Color.WHITE
            c.drawPath(freccia, pFreccia)
            pFreccia.style = Paint.Style.STROKE; pFreccia.strokeWidth = 1.3f; pFreccia.color = Color.BLACK
            c.drawPath(freccia, pFreccia)
        }
        c.restore()
    }

    // ------------------------------------------------------------------ gesti

    private var inizioX = 0f; private var inizioY = 0f
    private var ultimoX = 0f; private var ultimoY = 0f
    private var mosso = false
    private var trascina = false
    private var secondoTocco = false
    private var fatto = false          // gesto già concluso: ignora il resto fino a dita alzate
    private var dueDita = false
    private var gestoDue = 0           // 0 da decidere, 1 rotella, 2 zoom
    private var ultimoTocco = 0L
    private var toccoX = 0f; private var toccoY = 0f
    private var dist0 = 0f; private var distUlt = 0f
    private var medX = 0f; private var medY = 0f
    private var med0X = 0f; private var med0Y = 0f
    private var tempoDue = 0L
    private var ruotaX = 0f; private var ruotaY = 0f

    private val lungo = Runnable {
        if (!mosso && !dueDita && !fatto) {
            fatto = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (secondoTocco) { fatto = false; iniziaTrascinamento() } else { punta(inizioX, inizioY); clic(DESTRO) }
        }
    }

    /** Con «dito» il puntatore salta sotto il dito; col touchpad resta dov'è. */
    private fun punta(sx: Float, sy: Float) {
        if (touchpad) return
        portaA((sx - dx) / scala, (sy - dy) / scala)
    }

    private fun portaA(x: Float, y: Float) {
        val b = bmp ?: return
        cx = x.coerceIn(0f, b.width - 1f); cy = y.coerceIn(0f, b.height - 1f)
        invalidate()
    }

    private fun invia(bottoni: Int) { comandi?.mouse(cx.toInt(), cy.toInt(), bottoni) }
    private fun clic(b: Int) { invia(0); invia(b); invia(0) }

    private fun iniziaTrascinamento() {
        trascina = true
        punta(inizioX, inizioY)
        invia(0); invia(SINISTRO)
    }

    private fun lasciaTrascinamento() {
        if (trascina) { trascina = false; invia(0) }
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (bmp == null) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                inizioX = e.x; inizioY = e.y; ultimoX = e.x; ultimoY = e.y
                mosso = false; fatto = false; dueDita = false; trascina = false
                secondoTocco = e.eventTime - ultimoTocco < 300 && hypot(e.x - toccoX, e.y - toccoY) < 48 * dens
                h.postDelayed(lungo, 450)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                h.removeCallbacks(lungo)
                if (trascina) return true
                if (e.pointerCount == 2 && !fatto) {
                    dueDita = true; gestoDue = 0; tempoDue = e.eventTime
                    misura(e)
                    dist0 = distUlt; med0X = medX; med0Y = medY; ruotaX = 0f; ruotaY = 0f
                } else fatto = true
            }
            MotionEvent.ACTION_MOVE -> when {
                fatto -> {}
                dueDita -> if (e.pointerCount >= 2) muoviDue(e)
                else -> muoviUno(e)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (dueDita && !fatto && gestoDue == 0 && e.eventTime - tempoDue < 350) {
                    punta(med0X, med0Y); clic(DESTRO)
                }
                if (!trascina) fatto = true
                else if (e.actionIndex == 0 && e.pointerCount > 1) { ultimoX = e.getX(1); ultimoY = e.getY(1) }
            }
            MotionEvent.ACTION_UP -> {
                h.removeCallbacks(lungo)
                if (trascina) lasciaTrascinamento()
                else if (!mosso && !fatto && !dueDita) {
                    // il doppio clic parte dallo stesso punto del primo, anche se il dito si è spostato un po'
                    if (!secondoTocco) punta(e.x, e.y)
                    clic(SINISTRO)
                    ultimoTocco = if (secondoTocco) 0 else e.eventTime
                    toccoX = e.x; toccoY = e.y
                }
            }
            MotionEvent.ACTION_CANCEL -> { h.removeCallbacks(lungo); lasciaTrascinamento(); fatto = true }
        }
        return true
    }

    private fun muoviUno(e: MotionEvent) {
        if (!mosso) {
            if (hypot(e.x - inizioX, e.y - inizioY) < 8 * dens) return
            h.removeCallbacks(lungo)
            mosso = true
            if (secondoTocco && !trascina) iniziaTrascinamento()
            ultimoX = e.x; ultimoY = e.y
            return
        }
        val mx = e.x - ultimoX; val my = e.y - ultimoY
        ultimoX = e.x; ultimoY = e.y
        when {
            touchpad -> {
                // movimenti lenti precisi, veloci più lunghi
                val k = (0.9f + hypot(mx, my) / dens / 14f).coerceAtMost(2.4f) / scala.coerceAtLeast(0.25f * dens / 2f)
                portaA(cx + mx * k, cy + my * k)
                segui()
                invia(if (trascina) SINISTRO else 0)
            }
            trascina -> { portaA((e.x - dx) / scala, (e.y - dy) / scala); invia(SINISTRO) }
            else -> { dx += mx; dy += my; limita(); invalidate() }
        }
    }

    private fun misura(e: MotionEvent) {
        distUlt = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
        medX = (e.getX(0) + e.getX(1)) / 2; medY = (e.getY(0) + e.getY(1)) / 2
    }

    private fun muoviDue(e: MotionEvent) {
        val dPrima = distUlt; val xPrima = medX; val yPrima = medY
        misura(e)
        if (gestoDue == 0) {
            val apre = abs(distUlt - dist0); val scorre = hypot(medX - med0X, medY - med0Y)
            if (apre > 22 * dens && apre > scorre) gestoDue = 2
            else if (scorre > 14 * dens) { gestoDue = 1; punta(med0X, med0Y) }
            return
        }
        if (gestoDue == 2) {
            val min = scalaIntera()
            val nuova = (scala * distUlt / dPrima.coerceAtLeast(1f)).coerceIn(min, maxOf(min * 2, 6f))
            val r = nuova / scala
            dx = medX - (xPrima - dx) * r; dy = medY - (yPrima - dy) * r
            scala = nuova
            limita(); invalidate()
        } else {
            val passo = 20 * dens
            ruotaY += medY - yPrima; ruotaX += medX - xPrima
            while (abs(ruotaY) >= passo) { val giu = ruotaY < 0; clic(if (giu) RUOTA_GIU else RUOTA_SU); ruotaY += if (giu) passo else -passo }
            while (abs(ruotaX) >= passo) { val de = ruotaX < 0; clic(if (de) RUOTA_DE else RUOTA_SI); ruotaX += if (de) passo else -passo }
        }
    }

    /** Mouse vero collegato al telefono: muove, rotella e tasto destro. */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> { portaA((e.x - dx) / scala, (e.y - dy) / scala); invia(0); return true }
            MotionEvent.ACTION_SCROLL -> {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (v != 0f) clic(if (v > 0) RUOTA_SU else RUOTA_GIU)
                return true
            }
        }
        return super.onGenericMotionEvent(e)
    }

    // ------------------------------------------------------------------ tastiera del telefono

    init { isFocusable = true; isFocusableInTouchMode = true }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(o: EditorInfo): InputConnection {
        // «password visibile» evita correttore e suggerimenti: ogni lettera arriva subito
        o.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        o.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        o.initialSelStart = 0; o.initialSelEnd = 0
        return Scrittura()
    }

    private inner class Scrittura : BaseInputConnection(this, false) {
        /** Testo provvisorio già mandato al PC da tastiere che compongono la parola. */
        private var provvisorio = ""

        private fun sostituisci(t: String) {
            var uguali = 0
            while (uguali < t.length && uguali < provvisorio.length && t[uguali] == provvisorio[uguali]) uguali++
            // non spezzare un carattere fatto di due unità (emoji)
            if (uguali > 0 && Character.isHighSurrogate(t[uguali - 1])) uguali--
            repeat(provvisorio.codePointCount(uguali, provvisorio.length)) { comandi?.premi(Tasti.INDIETRO) }
            scrivi(t.substring(uguali))
        }

        private fun scrivi(t: String) {
            var i = 0
            while (i < t.length) {
                val cp = t.codePointAt(i)
                comandi?.premi(Tasti.carattere(cp))
                i += Character.charCount(cp)
            }
        }

        override fun setComposingText(t: CharSequence, pos: Int): Boolean { sostituisci(t.toString()); provvisorio = t.toString(); return true }
        override fun commitText(t: CharSequence, pos: Int): Boolean { sostituisci(t.toString()); provvisorio = ""; return true }
        override fun finishComposingText(): Boolean { provvisorio = ""; return true }
        override fun setComposingRegion(a: Int, b: Int) = true

        override fun deleteSurroundingText(prima: Int, dopo: Int): Boolean {
            repeat(prima.coerceIn(0, 200)) { comandi?.premi(Tasti.INDIETRO) }
            repeat(dopo.coerceIn(0, 200)) { comandi?.premi(Tasti.CANC) }
            return true
        }

        override fun performEditorAction(a: Int): Boolean { comandi?.premi(Tasti.INVIO); return true }
    }

    private val giuAdesso = HashMap<Int, Int>()

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        if (diSistema(k)) return super.onKeyDown(k, e)
        val s = Tasti.daEvento(e)
        if (s == 0) return super.onKeyDown(k, e)
        // tastiera a schermo: tasto premuto e lasciato, così valgono anche Ctrl/Alt della barra
        if (e.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0) comandi?.premi(s)
        else { giuAdesso[k] = s; comandi?.tasto(s, true) }
        return true
    }

    override fun onKeyUp(k: Int, e: KeyEvent): Boolean {
        val s = giuAdesso.remove(k) ?: return if (diSistema(k)) super.onKeyUp(k, e) else true
        comandi?.tasto(s, false)
        return true
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onKeyMultiple(k: Int, n: Int, e: KeyEvent): Boolean {
        val t = e.characters
        if (k == KeyEvent.KEYCODE_UNKNOWN && t != null) {
            t.forEach { comandi?.premi(Tasti.carattere(it.code)) }
            return true
        }
        return super.onKeyMultiple(k, n, e)
    }

    /** Lascia i tasti rimasti premuti (es. si cambia app con Alt+Tab). */
    fun lasciaTutto() {
        giuAdesso.values.forEach { comandi?.tasto(it, false) }
        giuAdesso.clear()
        h.removeCallbacks(lungo)
        lasciaTrascinamento()
    }

    private fun diSistema(k: Int) = when (k) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> true
        else -> false
    }

    companion object {
        const val SINISTRO = 1
        const val DESTRO = 4
        const val RUOTA_SU = 8
        const val RUOTA_GIU = 16
        const val RUOTA_SI = 32
        const val RUOTA_DE = 64
    }
}
