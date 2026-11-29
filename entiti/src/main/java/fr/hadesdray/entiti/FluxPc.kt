package fr.hadesdray.entiti

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Lecteur d'un flux d'images (MJPEG) : écran d'un PC « Entiti PC », caméra réseau ou tout flux HTTP du même genre. */
class FluxPc(private val url: String, private val surImage: () -> Unit) {
    @Volatile var image: Bitmap? = null
    @Volatile var enLigne = false
    @Volatile private var actif = true
    @Volatile var reduction = 1   // 2 ou 4 sur une tablette faible : images plus petites, plus légères
    @Volatile var minimum = 1     // imposé quand les effets sont allégés sur cette tablette

    init { Thread({ boucle() }, "flux-pc").apply { isDaemon = true }.start() }

    fun arreter() { actif = false }

    private fun boucle() {
        while (actif) {
            var c: HttpURLConnection? = null
            try {
                c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 4000; c.readTimeout = 5000   // 5 s sans image : on se reconnecte
                val e = BufferedInputStream(c.inputStream, 1 shl 16)
                var derniere = System.currentTimeMillis()
                while (actif) {
                    val jpg = lireImage(e) ?: break
                    val t = System.currentTimeMillis()
                    // tablette en retard : on saute le décodage de certaines images plutôt que de prendre du retard
                    if (t - derniere < 25 && reduction > 1) continue
                    val o = BitmapFactory.Options().apply { inSampleSize = reduction; inPreferredConfig = Bitmap.Config.RGB_565 }
                    val bm = BitmapFactory.decodeByteArray(jpg, 0, jpg.size, o) ?: continue
                    if (image == null) android.util.Log.i("MaisonMur", "flux image : première image reçue " + bm.width + "x" + bm.height)
                    image = bm; enLigne = true; derniere = t
                    surImage()
                    val coute = System.currentTimeMillis() - t
                    reduction = Math.max(minimum, if (coute > 90 && reduction < 4) reduction * 2 else if (coute < 25 && reduction > 1) reduction / 2 else reduction)
                }
            } catch (x: Exception) {
            } finally { enLigne = false; try { c?.disconnect() } catch (x: Exception) { } }
            if (actif) try { Thread.sleep(1500) } catch (x: InterruptedException) { }
        }
    }

    /** Lit une image JPEG dans un flux « multipart » : repère le début (FFD8) puis la fin (FFD9) de chaque image. */
    private fun lireImage(e: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream(1 shl 17)
        var prec = -1
        var dedans = false
        while (actif) {
            val b = e.read()
            if (b < 0) return null
            if (!dedans) { if (prec == 0xFF && b == 0xD8) { dedans = true; out.write(0xFF); out.write(0xD8) } }
            else {
                out.write(b)
                if (prec == 0xFF && b == 0xD9 && e.available() >= 0) {
                    // un FFD9 peut apparaître dans une miniature intégrée : on valide en vérifiant que la suite est un séparateur
                    e.mark(8)
                    val a = e.read(); val d = e.read()
                    e.reset()
                    if (a == '\r'.code || a == '\n'.code || a == '-'.code || a < 0 || d < 0) return out.toByteArray()
                }
                if (out.size() > 8_000_000) return null
            }
            prec = b
        }
        return null
    }
}

/** Recherche des PC qui partagent leur écran (programme « Entiti PC ») : appel en diffusion UDP sur le réseau de la maison. */
object FluxPcRecherche {
    class Trouve(val nom: String, val url: String)

    fun chercher(ctx: android.content.Context, delaiMs: Int = 1800): List<Trouve> {
        val res = LinkedHashMap<String, Trouve>()
        try {
            val d = DatagramSocket(); d.broadcast = true; d.soTimeout = 500
            val q = "ENTITI-PC?".toByteArray(Charsets.UTF_8)
            for (a in MurProto.diffusions(ctx)) try { d.send(DatagramPacket(q, q.size, a, 47915)) } catch (e: Exception) { }
            val buf = ByteArray(256)
            val fin = System.currentTimeMillis() + delaiMs
            while (System.currentTimeMillis() < fin) {
                val p = DatagramPacket(buf, buf.size)
                try { d.receive(p) } catch (e: Exception) { continue }
                val t = String(p.data, 0, p.length, Charsets.UTF_8).split("|")
                if (t.size >= 3 && t[0] == "ENTITI-PC!") {
                    val h = p.address.hostAddress ?: continue
                    res[h] = Trouve(t[2], "http://$h:${t[1]}/flux")
                }
            }
            d.close()
        } catch (e: Exception) { }
        // adresses saisies à la main (autre PC, caméra réseau) : « adresse » ou « nom=adresse », séparées par des espaces
        val manuel = ctx.getSharedPreferences("entiti", android.content.Context.MODE_PRIVATE).getString("flux_manuels", "") ?: ""
        for (m in manuel.split(Regex("[\\s;,]+")).filter { it.isNotBlank() }) {
            val (nom, adr) = if (m.contains("=")) m.substringBefore("=") to m.substringAfter("=") else m to m
            val u = if (adr.startsWith("http")) adr else "http://$adr:47914/flux"
            res[u] = Trouve(nom, u)
        }
        return res.values.toList()
    }
}
