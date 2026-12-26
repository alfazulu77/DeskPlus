package it.deskplus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Il desktop del PC a tutto schermo, con la barra dei comandi. */
class SessioneActivity : Activity(), SchermoPc.Comandi {

    private lateinit var ui: Ui
    private lateinit var archivio: Archivio
    private lateinit var pc: Pc
    private val h = Handler(Looper.getMainLooper())

    private lateinit var schermo: SchermoPc
    private lateinit var stato: TextView
    private lateinit var barra: LinearLayout
    private lateinit var tasti: HorizontalScrollView
    private lateinit var riapri: TextView
    private lateinit var btnModo: TextView

    @Volatile private var remoto: Remoto? = null
    private var password = ""
    private var daSalvare = false
    private var dialogo: AlertDialog? = null
    private var visibile = false

    /** Ctrl, Alt, Shift, Super: restano premuti fino al tasto (o clic) successivo. */
    private val modificatori = LinkedHashMap<Int, TextView>()
    private val premuti = LinkedHashSet<Int>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        ui = Ui(this)
        archivio = Archivio(this)
        pc = archivio.trova(intent.getStringExtra(ID)) ?: run { finish(); return }
        password = Segreto.apri(pc.segreto)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        costruisci()
        collega()
    }

    override fun onStart() { super.onStart(); visibile = true; remoto?.mostra(true) }

    override fun onStop() {
        super.onStop()
        visibile = false
        if (::schermo.isInitialized) { schermo.lasciaTutto(); lasciaModificatori() }
        remoto?.mostra(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        dialogo?.dismiss()
        val v = remoto; remoto = null
        v?.chiudi()
    }

    override fun onWindowFocusChanged(ha: Boolean) {
        super.onWindowFocusChanged(ha)
        if (ha) tuttoSchermo() else if (::schermo.isInitialized) schermo.lasciaTutto()
    }

    @Suppress("DEPRECATION")
    private fun tuttoSchermo() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    // ------------------------------------------------------------------ costruzione

    private fun costruisci() {
        val radice = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF000000.toInt()) }

        schermo = SchermoPc(this).apply { comandi = this@SessioneActivity; touchpad = archivio.touchpad }
        stato = TextView(this).apply {
            textSize = 16f; setTextColor(0xFFE8EEF5.toInt()); gravity = Gravity.CENTER
            setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24))
        }
        riapri = tasto("▴", "Mostra la barra") { mostraBarra(true) }.apply { visibility = View.GONE; alpha = 0.75f }
        val centro = FrameLayout(this)
        val tutto = ViewGroup.LayoutParams.MATCH_PARENT
        centro.addView(schermo, FrameLayout.LayoutParams(tutto, tutto))
        centro.addView(stato, FrameLayout.LayoutParams(tutto, tutto))
        centro.addView(riapri, FrameLayout.LayoutParams(ui.dp(48), ui.dp(40), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, ui.dp(10), ui.dp(10))
        })
        radice.addView(centro, LinearLayout.LayoutParams(tutto, 0, 1f))

        tasti = barraTasti()
        radice.addView(tasti, LinearLayout.LayoutParams(tutto, ViewGroup.LayoutParams.WRAP_CONTENT))

        btnModo = tasto("", "Modo del dito") { cambiaModo() }
        barra = LinearLayout(this).apply {
            gravity = Gravity.CENTER; setBackgroundColor(FONDO)
            setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
        }
        listOf(
            tasto("Tastiera", "Apri la tastiera") { tastiera() },
            tasto("Tasti", "Ctrl, Alt, Esc e gli altri") { tasti.visibility = if (tasti.visibility == View.VISIBLE) View.GONE else View.VISIBLE },
            btnModo,
            tasto("Zoom", "Adatta o ingrandisci") { schermo.alternaZoom() },
            tasto("?", "Gesti") { gesti() },
            tasto("▾", "Nascondi la barra") { mostraBarra(false) },
            tasto("✕", "Scollega") { chiediChiusura() }
        ).forEach { v ->
            barra.addView(v, LinearLayout.LayoutParams(0, ui.dp(44), if (v.text.length > 1 || v === btnModo) 1.7f else 1f)
                .apply { setMargins(ui.dp(2), 0, ui.dp(2), 0) })
        }
        etichettaModo()
        radice.addView(barra, LinearLayout.LayoutParams(tutto, ViewGroup.LayoutParams.WRAP_CONTENT))

        radice.setOnApplyWindowInsetsListener { v, ins -> margini(v, ins); ins }
        setContentView(radice)
        schermo.requestFocus()
    }

    @Suppress("DEPRECATION")
    private fun margini(v: View, ins: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val s = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val k = ins.getInsets(WindowInsets.Type.ime())
            v.setPadding(s.left, s.top, s.right, maxOf(s.bottom, k.bottom))
        } else v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
    }

    private fun tasto(t: String, descrizione: String, click: () -> Unit): TextView = TextView(this).apply {
        text = t; textSize = 12f; gravity = Gravity.CENTER; setTextColor(0xFFE8EEF5.toInt())
        maxLines = 1
        contentDescription = descrizione
        background = ui.tondo(TASTO, 10f)
        isClickable = true
        setOnClickListener { click() }
    }

    private fun barraTasti(): HorizontalScrollView {
        val riga = LinearLayout(this).apply { setPadding(ui.dp(4), ui.dp(4), ui.dp(4), 0) }
        fun aggiungi(v: TextView) {
            v.minWidth = ui.dp(46)
            v.setPadding(ui.dp(12), 0, ui.dp(12), 0)
            riga.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(42)).apply { setMargins(ui.dp(2), 0, ui.dp(2), 0) })
        }
        fun normale(t: String, s: Int, d: String = t) = aggiungi(tasto(t, d) { premi(s) })
        fun fisso(t: String, s: Int) {
            val v = tasto(t, t) { cambiaModificatore(s) }
            modificatori[s] = v; aggiungi(v)
        }
        normale("Esc", Tasti.ESC); normale("Tab", Tasti.TAB)
        fisso("Ctrl", Tasti.CTRL); fisso("Alt", Tasti.ALT); fisso("Shift", Tasti.SHIFT); fisso("Super", Tasti.SUPER)
        normale("←", Tasti.SINISTRA, "Freccia sinistra"); normale("↑", Tasti.SU, "Freccia su")
        normale("↓", Tasti.GIU, "Freccia giù"); normale("→", Tasti.DESTRA, "Freccia destra")
        normale("Canc", Tasti.CANC); normale("Inizio", Tasti.INIZIO); normale("Fine", Tasti.FINE)
        normale("Pag↑", Tasti.PAG_SU, "Pagina su"); normale("Pag↓", Tasti.PAG_GIU, "Pagina giù")
        for (i in 1..12) normale("F$i", Tasti.F1 + i - 1)
        return HorizontalScrollView(this).apply {
            setBackgroundColor(FONDO); isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(riga)
        }
    }

    private fun mostraBarra(si: Boolean) {
        barra.visibility = if (si) View.VISIBLE else View.GONE
        if (!si) tasti.visibility = View.GONE
        riapri.visibility = if (si) View.GONE else View.VISIBLE
    }

    private fun etichettaModo() { btnModo.text = if (schermo.touchpad) "Touchpad" else "Dito" }

    private fun cambiaModo() {
        schermo.touchpad = !schermo.touchpad
        archivio.touchpad = schermo.touchpad
        etichettaModo()
        ui.avviso(if (schermo.touchpad) "Touchpad: il dito sposta il puntatore" else "Dito: tocchi direttamente il punto")
    }

    private fun tastiera() {
        schermo.requestFocus()
        val im = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (tastieraAperta()) im.hideSoftInputFromWindow(schermo.windowToken, 0)
        else im.showSoftInput(schermo, 0)
    }

    @Suppress("DEPRECATION")
    private fun tastieraAperta(): Boolean {
        val i = schermo.rootWindowInsets ?: return false
        return if (Build.VERSION.SDK_INT >= 30) i.isVisible(WindowInsets.Type.ime()) else i.systemWindowInsetBottom > ui.dp(120)
    }

    private fun gesti() {
        dialogo?.dismiss()
        dialogo = AlertDialog.Builder(this).setTitle("Gesti").setMessage(
            "Tocco: clic\n" +
                "Doppio tocco: doppio clic\n" +
                "Tieni premuto, o tocco con due dita: clic destro\n" +
                "Doppio tocco e trascina: sposta finestre, seleziona\n" +
                "Due dita su e giù: rotella\n" +
                "Pizzico: zoom\n\n" +
                "Touchpad: il dito sposta il puntatore.\n" +
                "Dito: tocchi direttamente il punto; con lo zoom un dito sposta la vista.\n\n" +
                "Ctrl, Alt, Shift e Super restano premuti fino al tasto o al clic successivo.")
            .setPositiveButton("Ho capito", null).show()
        archivio.gestiVisti = true
    }

    // ------------------------------------------------------------------ comandi verso il PC

    override fun mouse(x: Int, y: Int, bottoni: Int) {
        remoto?.mouse(x, y, bottoni)
        if (bottoni != 0) dopoClic = true
        else if (dopoClic) { dopoClic = false; lasciaModificatori() }
    }
    private var dopoClic = false

    override fun premi(sim: Int) {
        val v = remoto ?: return
        v.tasto(sim, true); v.tasto(sim, false)
        lasciaModificatori()
    }

    override fun tasto(sim: Int, giu: Boolean) { remoto?.tasto(sim, giu) }

    private fun cambiaModificatore(s: Int) {
        if (remoto == null) return
        val giu = premuti.add(s)
        if (!giu) premuti.remove(s)
        remoto?.tasto(s, giu)
        coloraModificatore(s)
    }

    private fun lasciaModificatori() {
        if (premuti.isEmpty()) return
        val l = premuti.toList(); premuti.clear()
        l.reversed().forEach { remoto?.tasto(it, false); coloraModificatore(it) }
    }

    private fun coloraModificatore(s: Int) {
        val su = s in premuti
        modificatori[s]?.apply {
            background = ui.tondo(if (su) ACCESO else TASTO, 10f)
            setTextColor(if (su) 0xFF0B1A2B.toInt() else 0xFFE8EEF5.toInt())
        }
    }

    // ------------------------------------------------------------------ collegamento

    private fun collega() {
        premuti.clear(); modificatori.keys.forEach { coloraModificatore(it) }
        stato.text = "Collegamento a ${pc.titolo}…"
        stato.visibility = View.VISIBLE
        var v: Remoto? = null
        val ascolto = object : Remoto.Ascolto {
            private var primo = true
            override fun dimensione(w: Int, h: Int) { schermo.nuovaDimensione(w, h) }
            override fun aggiornato(x: Int, y: Int, w: Int, h: Int) {
                val c = v ?: return
                schermo.aggiorna(c.pixel, c.larghezza, x, y, w, h)
                if (primo) { primo = false; this@SessioneActivity.h.post { if (remoto === c) collegato() } }
            }
            override fun cursore(pixel: IntArray, w: Int, h: Int, px: Int, py: Int) { schermo.nuovoCursore(pixel, w, h, px, py) }
        }
        val nuovo = crea(ascolto)
        v = nuovo
        remoto = nuovo
        Thread({
            var err: Exception? = null
            try { nuovo.esegui() } catch (e: Exception) { err = e } catch (e: OutOfMemoryError) {
                err = ErroreRemoto("Lo schermo del PC è troppo grande per la memoria del telefono")
            }
            val esito = err
            h.post { if (remoto === nuovo && !isFinishing && !isDestroyed) { remoto = null; if (esito != null) caduto(esito) } }
        }, "desktop").start()
    }

    private fun crea(ascolto: Remoto.Ascolto): Remoto {
        if (!pc.rdp) return Vnc(pc.host, pc.porta, password, pc.leggero, ascolto)
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(m)
        val (w, h) = Misure.calcola(pc.misura, maxOf(m.widthPixels, m.heightPixels), minOf(m.widthPixels, m.heightPixels))
        return Rdp(pc.host, pc.porta, pc.utente, password, w, h, pc.leggero, pc.impronta, ascolto)
    }

    private fun collegato() {
        stato.visibility = View.GONE
        val i = (remoto as? Rdp)?.impronta ?: ""
        if (i.isNotEmpty() && pc.impronta.isEmpty()) { pc = pc.copy(impronta = i); archivio.salva(pc) }
        if (daSalvare) {
            daSalvare = false
            try { pc = pc.copy(segreto = Segreto.cifra(password)); archivio.salva(pc) }
            catch (e: Exception) { ui.avviso("Password non salvata su questo telefono") }
        }
        if (!visibile) remoto?.mostra(false)
        if (!archivio.gestiVisti) gesti()
    }

    private fun caduto(e: Exception) {
        schermo.lasciaTutto()
        stato.text = ""; stato.visibility = View.VISIBLE
        dialogo?.dismiss()
        if (e is ErroreCertificato) {
            dialogo = AlertDialog.Builder(this).setTitle(pc.titolo).setMessage(e.message)
                .setPositiveButton("Accetta il nuovo") { _, _ ->
                    pc = pc.copy(impronta = e.impronta); archivio.salva(pc); collega()
                }
                .setNegativeButton("Chiudi") { _, _ -> finish() }
                .setCancelable(false).show()
            return
        }
        if (e is ErrorePassword) { chiediPassword(e.message ?: ""); return }
        dialogo = AlertDialog.Builder(this).setTitle(pc.titolo).setMessage(e.message)
            .setPositiveButton("Riprova") { _, _ -> collega() }
            .setNegativeButton("Chiudi") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    private fun chiediPassword(perche: String) {
        val campo = ui.campo("Password VNC", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        campo.setTextColor(0xFFE8EEF5.toInt()); campo.setHintTextColor(0xFF93A3B5.toInt())
        campo.background = ui.tondo(0xFF101820.toInt(), 14f, 0xFF3A4757.toInt())
        val salva = android.widget.CheckBox(this).apply { text = "Ricorda la password"; isChecked = true }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(12), ui.dp(22), 0)
            addView(campo, ui.lp()); addView(salva, ui.lp(top = 8))
        }
        dialogo = AlertDialog.Builder(this).setTitle(pc.titolo).setMessage(perche).setView(box)
            .setPositiveButton("Collega") { _, _ ->
                password = campo.text.toString(); daSalvare = salva.isChecked; collega()
            }
            .setNegativeButton("Chiudi") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    private fun chiediChiusura() {
        dialogo?.dismiss()
        dialogo = AlertDialog.Builder(this).setMessage("Scollegarsi da ${pc.titolo}?" + if (pc.rdp) "\nI programmi aperti restano aperti sul PC." else "")
            .setPositiveButton("Scollega") { _, _ -> finish() }
            .setNegativeButton("Resta", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (remoto == null || stato.visibility == View.VISIBLE) finish() else chiediChiusura() }

    companion object {
        private const val ID = "id"
        private const val FONDO = 0xFF0E141B.toInt()
        private const val TASTO = 0xFF22303F.toInt()
        private const val ACCESO = 0xFFFFA866.toInt()
        fun apri(a: Activity, pc: Pc) = a.startActivity(Intent(a, SessioneActivity::class.java).putExtra(ID, pc.id))
    }
}
