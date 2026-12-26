package it.deskplus

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView

/** Elenco dei computer salvati. */
class MainActivity : Activity() {

    private enum class Stato { IGNOTO, ACCESO, SPENTO }

    private lateinit var ui: Ui
    private lateinit var archivio: Archivio
    private lateinit var lista: LinearLayout
    private val h = Handler(Looper.getMainLooper())

    private val stati = HashMap<String, Stato>()
    private val righe = HashMap<String, TextView>()
    /** PC in accensione → ora (ms) entro cui aspettarlo. */
    private val attese = HashMap<String, Long>()

    private val versione: String by lazy {
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
    }

    private val giro = object : Runnable {
        override fun run() { controlla(); h.postDelayed(this, 5000) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        ui = Ui(this)
        archivio = Archivio(this)
        costruisci()
    }

    override fun onResume() { super.onResume(); aggiorna(); h.post(giro) }
    override fun onPause() { super.onPause(); h.removeCallbacks(giro) }

    // ------------------------------------------------------------------ elenco

    private fun costruisci() {
        val radice = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ui.sfondo) }
        val titoli = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.testo("DeskPlus", 22f, ui.testo, true))
            addView(ui.testo(versione, 12f, ui.tenue))
        }
        radice.addView(ui.riga(
            ui.peso(titoli),
            ui.spazio(ui.bottone("Guida") { guida() }, 8),
            ui.spazio(ui.bottone("Aggiungi", true) { modifica(null) }, 8)
        ).apply { setPadding(ui.dp(18), ui.dp(12), ui.dp(14), ui.dp(10)) })
        lista = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(24))
        }
        radice.addView(ScrollView(this).apply { addView(lista) }, LinearLayout.LayoutParams(-1, 0, 1f))
        radice.setOnApplyWindowInsetsListener { v, ins -> margini(v, ins); ins }
        setContentView(radice)
    }

    @Suppress("DEPRECATION")
    private fun margini(v: View, ins: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val s = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(s.left, s.top, s.right, s.bottom)
        } else v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
    }

    private fun aggiorna() {
        lista.removeAllViews(); righe.clear()
        val pc = archivio.elenco()
        if (pc.isEmpty()) {
            lista.addView(ui.scheda(null).apply {
                addView(ui.testo("Nessun computer salvato", 17f, ui.testo, true))
                addView(ui.testo("Prima prepara il PC Linux con la guida, poi aggiungi qui il suo indirizzo.", 14f, ui.tenue), ui.lp(top = 6))
                addView(ui.riga(
                    ui.peso(ui.bottone("Apri la guida") { guida() }),
                    ui.peso(ui.bottone("Aggiungi PC", true) { modifica(null) }, 10)
                ), ui.lp(top = 14))
            }, ui.lp(top = 8))
            return
        }
        pc.forEach { lista.addView(scheda(it), ui.lp(top = 10)) }
    }

    private fun scheda(p: Pc): View {
        val st = ui.testo("", 13f, ui.tenue)
        righe[p.id] = st
        mostraStato(p)
        val nomi = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.testo(p.titolo, 18f, ui.testo, true))
            addView(ui.testo((if (p.rdp) "RDP · " else "VNC · ") + p.host + (if (p.porta == (if (p.rdp) 3389 else 5900)) "" else ":${p.porta}"), 13f, ui.tenue))
            addView(st)
        }
        val altro = ui.icona("⋮") {}
        altro.contentDescription = "Altro per ${p.titolo}"
        altro.setOnClickListener {
            PopupMenu(this, altro).apply {
                menu.add("Modifica").setOnMenuItemClickListener { modifica(p); true }
                menu.add("Elimina").setOnMenuItemClickListener { elimina(p); true }
                show()
            }
        }
        val azioni = LinearLayout(this)
        if (p.mac.isNotEmpty()) azioni.addView(ui.peso(ui.bottone("Accendi", false, ui.arancio) { accendi(p) }))
        azioni.addView(ui.peso(ui.bottone("Collega", true) { SessioneActivity.apri(this, p) }, if (p.mac.isNotEmpty()) 10 else 0))
        return ui.scheda(null).apply {
            addView(ui.riga(ui.peso(nomi), altro))
            addView(azioni, ui.lp(top = 12))
            isClickable = true
            setOnClickListener { SessioneActivity.apri(this@MainActivity, p) }
        }
    }

    private fun mostraStato(p: Pc) {
        val v = righe[p.id] ?: return
        val (t, c) = when {
            attese.containsKey(p.id) -> "● In accensione…" to ui.arancio
            stati[p.id] == Stato.ACCESO -> "● Acceso" to ui.verde
            stati[p.id] == Stato.SPENTO -> "○ Non risponde" to ui.grigio
            else -> "○ Controllo…" to ui.grigio
        }
        v.text = t; v.setTextColor(c)
    }

    private val inCorso = HashSet<String>()

    private fun controlla() {
        archivio.elenco().forEach { p ->
            if (!inCorso.add(p.id)) return@forEach
            Lavoro.fai(this, { Rete.acceso(p.host) }) { su, _ ->
                inCorso.remove(p.id)
                stati[p.id] = if (su == true) Stato.ACCESO else Stato.SPENTO
                val fine = attese[p.id]
                if (fine != null) {
                    if (su == true) { attese.remove(p.id); ui.avviso("${p.titolo} è acceso") }
                    else if (System.currentTimeMillis() > fine) { attese.remove(p.id); nonAcceso(p) }
                }
                mostraStato(p)
            }
        }
    }

    private fun accendi(p: Pc) {
        if (stati[p.id] == Stato.ACCESO) { ui.avviso("${p.titolo} è già acceso"); return }
        Lavoro.fai(this, { Rete.accendi(p.mac, p.host) }) { _, err ->
            if (err != null) ui.avvisoLungo("Accensione non inviata: ${err.message ?: "rete non disponibile"}")
            else { attese[p.id] = System.currentTimeMillis() + 120_000; mostraStato(p) }
        }
    }

    private fun nonAcceso(p: Pc) {
        AlertDialog.Builder(this).setTitle("${p.titolo} non risponde")
            .setMessage("Dopo 2 minuti non è ancora raggiungibile. Controlla che:\n\n" +
                "• nel BIOS sia attivo Wake-on-LAN\n" +
                "• il PC sia collegato con il cavo di rete\n" +
                "• il MAC sia quello della scheda via cavo\n" +
                "• il telefono sia sul Wi-Fi di casa: in VPN l'accensione di solito non passa\n\n" +
                "Alcuni PC non rispondono al controllo anche da accesi: prova comunque «Collega».")
            .setPositiveButton("Ho capito", null).show()
    }

    private fun elimina(p: Pc) {
        AlertDialog.Builder(this).setMessage("Eliminare ${p.titolo} dall'elenco?")
            .setPositiveButton("Elimina") { _, _ -> archivio.elimina(p.id); aggiorna() }
            .setNegativeButton("Annulla", null).show()
    }

    // ------------------------------------------------------------------ aggiungi / modifica

    private fun modifica(vecchio: Pc?) {
        val p = vecchio ?: Pc()
        val uri = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val nome = ui.campo("Es. PC mansarda", p.nome, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val host = ui.campo("Es. 192.168.1.20", p.host, uri)
        val porta = ui.campo("Porta", p.porta.toString(), InputType.TYPE_CLASS_NUMBER)
        val utente = ui.campo("Es. mario", p.utente, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        var rdp = p.rdp
        var misura = p.misura
        val pw = ui.campo(if (p.segreto.isEmpty()) "Password" else "Lascia vuoto per non cambiarla", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val mac = ui.campo("Es. AA:BB:CC:DD:EE:FF", p.mac, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val leggero = CheckBox(this).apply { text = "Collegamento lento"; isChecked = p.leggero; setTextColor(ui.testo) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(8))
            fun voce(t: String, v: View) { addView(ui.testo(t, 13f, ui.tenue), ui.lp(top = 10)); addView(v, ui.lp(top = 4)) }
            val soloRdp = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val soloRdp2 = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val tipi = ArrayList<TextView>()
            fun tipo(si: Boolean) {
                // la porta segue il tipo, ma solo se era quella solita
                val solita = if (rdp) "3389" else "5900"
                if (si != rdp && porta.text.toString() in listOf("", solita)) porta.setText(if (si) "3389" else "5900")
                rdp = si
                ui.imposta(tipi[0], si); ui.imposta(tipi[1], !si)
                soloRdp.visibility = if (si) View.VISIBLE else View.GONE; soloRdp2.visibility = soloRdp.visibility
            }
            tipi.add(ui.chip("RDP (come da Windows)", rdp) { tipo(true) })
            tipi.add(ui.chip("VNC", !rdp) { tipo(false) })
            voce("Tipo", ui.riga(tipi[0], ui.spazio(tipi[1], 8)))
            voce("Nome", nome)
            voce("Indirizzo del PC", host)
            voce("Porta", porta)
            soloRdp.addView(ui.testo("Utente del PC", 13f, ui.tenue), ui.lp(top = 10)); soloRdp.addView(utente, ui.lp(top = 4))
            addView(soloRdp)
            voce("Password", pw)
            soloRdp2.addView(ui.testo("Forma del desktop", 13f, ui.tenue), ui.lp(top = 10))
            val forme = ArrayList<TextView>()
            Misure.nomi.forEachIndexed { i, n ->
                forme.add(ui.chip(n, misura == i) { misura = i; forme.forEachIndexed { j, v -> ui.imposta(v, i == j) } })
            }
            for (i in 0 until forme.size step 2) soloRdp2.addView(ui.riga(ui.peso(forme[i]), ui.peso(forme[i + 1], 8)), ui.lp(top = 6))
            addView(soloRdp2)
            tipo(rdp)
            voce("Indirizzo MAC, per accenderlo (facoltativo)", mac)
            addView(leggero, ui.lp(top = 10))
        }
        val d = AlertDialog.Builder(this)
            .setTitle(if (vecchio == null) "Aggiungi PC" else "Modifica PC")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Salva", null).setNegativeButton("Annulla", null).create()
        d.show()
        // il controllo tiene aperta la finestra se qualcosa non va
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            var ind = host.text.toString().trim().removePrefix("vnc://").removePrefix("rdp://").trimEnd('/')
            var np = porta.text.toString().trim().ifEmpty { if (rdp) "3389" else "5900" }.toIntOrNull()
            Regex("([^:]+):(\\d+)").matchEntire(ind)?.let { m -> ind = m.groupValues[1]; np = m.groupValues[2].toIntOrNull() }
            val tm = mac.text.toString().trim()
            val m = if (tm.isEmpty()) "" else Rete.mac(tm)
            val n = np
            when {
                ind.isEmpty() || ind.contains(' ') -> { host.error = "Scrivi l'indirizzo del PC"; host.requestFocus() }
                n == null || n !in 1..65535 -> { porta.error = "Porta da 1 a 65535"; porta.requestFocus() }
                m == null -> { mac.error = "Servono 6 coppie, es. AA:BB:CC:DD:EE:FF"; mac.requestFocus() }
                else -> {
                    val t = pw.text.toString()
                    val s = try { if (t.isEmpty()) p.segreto else Segreto.cifra(t) } catch (e: Exception) {
                        ui.avvisoLungo("Password non salvata: l'app la chiederà al collegamento"); ""
                    }
                    archivio.salva(p.copy(nome = nome.text.toString().trim(), host = ind, porta = n, rdp = rdp, utente = utente.text.toString().trim(), misura = misura,
                        impronta = if (ind == p.host && n == p.porta) p.impronta else "", segreto = s, mac = m, leggero = leggero.isChecked))
                    if (ind != p.host) stati.remove(p.id)
                    d.dismiss(); aggiorna(); controlla()
                }
            }
        }
    }

    // ------------------------------------------------------------------ guida

    private fun guida() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(8))
        }
        fun titolo(t: String) = box.addView(ui.testo(t, 16f, ui.accento, true), ui.lp(top = 16))
        fun testo(t: String) = box.addView(ui.testo(t, 14f), ui.lp(top = 6))
        fun comando(t: String) = box.addView(ui.testo(t, 13f).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            background = ui.tondo(ui.accentoChiaro, 10f)
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            gravity = Gravity.START
            contentDescription = "Copia il comando $t"
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("comando", t))
                ui.avviso("Comando copiato")
            }
        }, ui.lp(top = 6))

        titolo("RDP: se ti colleghi già da Windows")
        testo("Se dal PC Windows usi «Connessione Desktop remoto» e vedi la finestra xrdp, sul mini PC non serve altro: scegli RDP e " +
            "scrivi indirizzo, utente e password. Se li lasci vuoti compare la finestra di accesso.")
        testo("Se xrdp non c'è ancora:")
        comando("sudo apt install xrdp")
        testo("Con xrdp di solito non puoi usare lo stesso utente anche davanti al monitor del PC nello stesso momento.")
        titolo("VNC: per vedere lo schermo acceso sul monitor")
        testo("Serve un server VNC. Quale, dipende dal tipo di sessione. Per scoprirlo, nel terminale del PC:")
        comando("echo \$XDG_SESSION_TYPE \$XDG_CURRENT_DESKTOP")
        titolo("Risponde «x11» (Mint, XFCE, MATE…)")
        comando("sudo apt install x11vnc")
        comando("mkdir -p ~/.vnc && x11vnc -storepasswd ~/.vnc/passwd")
        comando("x11vnc -display :0 -forever -shared -rfbauth ~/.vnc/passwd")
        testo("L'ultimo comando avvia la condivisione: aggiungilo alle applicazioni d'avvio.")
        titolo("Risponde «wayland» con KDE")
        testo("Installa Krfb (Condivisione del desktop), attiva la condivisione e l'accesso non sorvegliato con una password.")
        titolo("Risponde «wayland» con GNOME (Ubuntu)")
        testo("La condivisione integrata usa un RDP con accesso NLA, che DeskPlus non gestisce. Serve TigerVNC 1.16 o più recente:")
        comando("mkdir -p ~/.vnc && vncpasswd ~/.vnc/passwd")
        comando("w0vncserver -SecurityTypes VncAuth -PasswordFile ~/.vnc/passwd -RememberDisplayChoice Always")
        testo("La prima volta conferma sul PC quale schermo condividere.")
        titolo("Indirizzo e MAC del PC")
        comando("ip -br addr; ip -br link")
        testo("VNC non cifra il traffico e della password conta solo i primi 8 caratteri. Con RDP e con VNC collegati solo in casa " +
            "o attraverso la VPN: non aprire le porte 3389 e 5900 sul router.")
        AlertDialog.Builder(this).setTitle("Prepara il PC Linux")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Chiudi", null).show()
    }
}
