package it.deskplus

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Accensione da remoto (Wake-on-LAN) e controllo «è acceso?». */
object Rete {
    /** "AA:BB:CC:DD:EE:FF" in maiuscolo, oppure null se non è un indirizzo MAC. */
    fun mac(t: String): String? {
        val s = t.trim()
        if (!Regex("[0-9A-Fa-f]{2}([:\\-. ]?[0-9A-Fa-f]{2}){5}").matches(s)) return null
        return s.filter { it.isLetterOrDigit() }.uppercase().chunked(2).joinToString(":")
    }

    fun pacchetto(mac: String): ByteArray {
        val m = mac.split(":").map { it.toInt(16).toByte() }.toByteArray()
        return ByteArray(6) { -1 } + ByteArray(96) { m[it % 6] }
    }

    /** Spedisce il pacchetto di accensione a tutta la rete locale (e alla rete del PC, utile in VPN). */
    fun accendi(mac: String, host: String) {
        val dati = pacchetto(mac)
        val a = LinkedHashSet<InetAddress>()
        a.add(InetAddress.getByName("255.255.255.255"))
        try {
            for (n in NetworkInterface.getNetworkInterfaces()) {
                if (!n.isUp || n.isLoopback) continue
                n.interfaceAddresses.forEach { i -> i.broadcast?.let { a.add(it) } }
            }
        } catch (_: Exception) {}
        try {
            val ip = InetAddress.getByName(host)
            if (ip is Inet4Address) {
                a.add(ip)
                a.add(InetAddress.getByAddress(ip.address.also { it[3] = -1 }))
            }
        } catch (_: IOException) {}
        var spediti = 0
        DatagramSocket().use { s ->
            s.broadcast = true
            repeat(3) {
                for (d in a) for (p in intArrayOf(9, 7)) try {
                    s.send(DatagramPacket(dati, dati.size, d, p)); spediti++
                } catch (_: IOException) {}
                Thread.sleep(80)
            }
        }
        if (spediti == 0) throw IOException("Nessuna rete disponibile")
    }

    /** Ping: non tocca il server VNC, che altrimenti vedrebbe accessi a vuoto. */
    fun acceso(host: String): Boolean =
        try { InetAddress.getByName(host).isReachable(1500) } catch (_: Exception) { false }
}
