package it.deskplus

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** Lavori di rete fuori dal thread principale, con risultato riportato sull'interfaccia. */
object Lavoro {
    private val ex = Executors.newFixedThreadPool(4)
    private val h = Handler(Looper.getMainLooper())

    fun <T> fai(a: Activity, blocco: () -> T, fine: (T?, Exception?) -> Unit) {
        ex.execute {
            var r: T? = null
            var e: Exception? = null
            try { r = blocco() } catch (x: Exception) { e = x }
            h.post { if (!a.isFinishing && !a.isDestroyed) fine(r, e) }
        }
    }
}

/** Piccoli mattoncini grafici costruiti da codice (niente librerie esterne). */
class Ui(private val a: Activity) {
    val scuro = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val sfondo = if (scuro) 0xFF0E141B.toInt() else 0xFFF3F6FA.toInt()
    val scheda = if (scuro) 0xFF18212C.toInt() else Color.WHITE
    val testo = if (scuro) 0xFFE8EEF5.toInt() else 0xFF14202E.toInt()
    val tenue = if (scuro) 0xFF93A3B5.toInt() else 0xFF5E6E80.toInt()
    val accento = if (scuro) 0xFF7DB8F0.toInt() else 0xFF1F5FA8.toInt()
    val accentoChiaro = if (scuro) 0xFF1E3248.toInt() else 0xFFE1ECF8.toInt()
    val suAccento = if (scuro) 0xFF0B1A2B.toInt() else Color.WHITE
    val verde = if (scuro) 0xFF5DD9A0.toInt() else 0xFF14895A.toInt()
    val arancio = if (scuro) 0xFFFFA866.toInt() else 0xFFD9661F.toInt()
    val giallo = if (scuro) 0xFFFFCF5C.toInt() else 0xFFB7791F.toInt()
    val rosso = if (scuro) 0xFFFF7A7A.toInt() else 0xFFC53030.toInt()
    val grigio = if (scuro) 0xFF7D8A99.toInt() else 0xFF8494A6.toInt()
    val linea = if (scuro) 0xFF263241.toInt() else 0xFFE3E9F0.toInt()

    fun dp(v: Int): Int = (v * a.resources.displayMetrics.density).toInt()
    fun dpf(v: Float): Float = v * a.resources.displayMetrics.density

    fun tondo(colore: Int, raggio: Float = 18f, bordo: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(colore); cornerRadius = dpf(raggio)
            if (bordo != null) setStroke(dp(1), bordo)
        }

    fun testo(t: String, size: Float = 15f, colore: Int = testo, grassetto: Boolean = false): TextView =
        TextView(a).apply {
            text = t; textSize = size; setTextColor(colore)
            if (grassetto) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(0f, 1.1f)
        }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    fun scheda(titolo: String?): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = tondo(scheda, 20f)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        elevation = if (scuro) 0f else dpf(1.5f)
        if (titolo != null) addView(this@Ui.testo(titolo, 12f, accento, true).apply {
            letterSpacing = 0.06f; isAllCaps = true
        })
    }

    /** Pulsante a pillola. pieno = colore pieno, altrimenti tenue. */
    fun bottone(t: String, pieno: Boolean = false, colore: Int = accento, click: () -> Unit): TextView = TextView(a).apply {
        text = t; textSize = 14f; gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (pieno) suAccento else colore)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        val base = tondo(if (pieno) colore else accentoChiaro, 30f)
        background = RippleDrawable(ColorStateList.valueOf(0x33000000), base, null)
        isClickable = true
        setOnClickListener { click() }
    }

    /** Pillola selezionabile (filtri). */
    fun chip(t: String, scelto: Boolean, click: () -> Unit): TextView = TextView(a).apply {
        text = t; textSize = 13f; gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        imposta(this, scelto)
        isClickable = true
        setOnClickListener { click() }
    }

    fun imposta(v: TextView, scelto: Boolean) {
        v.setTextColor(if (scelto) suAccento else testo)
        val base = tondo(if (scelto) accento else scheda, 30f, if (scelto) null else linea)
        v.background = RippleDrawable(ColorStateList.valueOf(0x33000000), base, null)
    }

    /** Pulsante-icona rotondo con un simbolo testuale. */
    fun icona(simbolo: String, click: () -> Unit): TextView = TextView(a).apply {
        text = simbolo; textSize = 18f; gravity = Gravity.CENTER; setTextColor(testo)
        background = RippleDrawable(ColorStateList.valueOf(0x33000000), null, tondo(Color.WHITE, 30f))
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        isClickable = true
        setOnClickListener { click() }
    }

    fun campo(suggerimento: String, valore: String = "", tipo: Int = InputType.TYPE_CLASS_TEXT): EditText = EditText(a).apply {
        hint = suggerimento; setText(valore); inputType = tipo
        textSize = 15f; setTextColor(testo); setHintTextColor(tenue)
        background = tondo(if (scuro) 0xFF101820.toInt() else 0xFFF3F6FA.toInt(), 14f, linea)
        setPadding(dp(14), dp(11), dp(14), dp(11))
    }

    fun riga(vararg viste: View): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        viste.forEach { addView(it) }
    }

    fun peso(v: View, sinistra: Int = 0): View {
        v.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(sinistra) }
        return v
    }

    fun spazio(v: View, sinistra: Int): View {
        v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(sinistra) }
        return v
    }

    fun separatore(): View = View(a).apply {
        setBackgroundColor(linea)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(8); bottomMargin = dp(8)
        }
    }

    fun avviso(t: String) = Toast.makeText(a, t, Toast.LENGTH_SHORT).show()
    fun avvisoLungo(t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()
}
