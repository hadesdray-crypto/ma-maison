package fr.hadesdray.mamaison

import android.app.ActivityManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader

/** Une console de jeux rétro : son nom, les cœurs RetroArch légers à utiliser, les fichiers de jeu, sa lourdeur. */
class Console(
    val id: String,
    val nom: String,
    val noyaux: List<String>,
    val ext: Set<String>,
    /** 0 = léger (tout appareil), 1 = demande 2 Go de mémoire, 2 = demande 3 Go ou plus */
    val poids: Int = 0,
    val alias: List<String> = emptyList()
)

object Consoles {
    val liste = listOf(
        Console("nes", "Nintendo NES", listOf("fceumm", "nestopia"), setOf("nes", "unf", "unif", "fds", "zip"), 0, listOf("famicom", "fds")),
        Console("snes", "Super Nintendo", listOf("snes9x2010", "snes9x"), setOf("sfc", "smc", "fig", "swc", "zip"), 0, listOf("sfc", "superfamicom")),
        Console("megadrive", "Mega Drive", listOf("genesis_plus_gx", "picodrive"), setOf("md", "gen", "smd", "32x", "zip"), 0, listOf("genesis", "md", "sega32x", "32x", "segacd", "megacd")),
        Console("mastersystem", "Master System", listOf("genesis_plus_gx", "picodrive"), setOf("sms", "zip"), 0, listOf("sms")),
        Console("gamegear", "Game Gear", listOf("genesis_plus_gx", "picodrive"), setOf("gg", "zip"), 0, listOf("gg")),
        Console("gb", "Game Boy", listOf("gambatte", "mgba"), setOf("gb", "zip"), 0, listOf("gameboy")),
        Console("gbc", "Game Boy Color", listOf("gambatte", "mgba"), setOf("gbc", "zip"), 0, listOf("gameboycolor")),
        Console("gba", "Game Boy Advance", listOf("mgba", "gpsp"), setOf("gba", "zip"), 0, listOf("gameboyadvance")),
        Console("pcengine", "PC Engine", listOf("mednafen_pce_fast", "mednafen_pce"), setOf("pce", "sgx", "zip"), 0, listOf("tg16", "pcenginecd", "supergrafx", "tg-16")),
        Console("neogeo", "Neo Geo", listOf("fbneo", "mame2003_plus"), setOf("zip", "7z"), 0, listOf("neo-geo")),
        Console("arcade", "Arcade", listOf("fbneo", "mame2003_plus"), setOf("zip", "7z"), 0, listOf("mame", "fbneo", "fba", "cps1", "cps2", "cps3", "mame-libretro", "fbalpha")),
        Console("atari2600", "Atari 2600", listOf("stella2014", "stella"), setOf("a26", "bin", "zip"), 0, listOf("atari-2600")),
        Console("atari7800", "Atari 7800", listOf("prosystem"), setOf("a78", "zip"), 0, emptyList()),
        Console("lynx", "Atari Lynx", listOf("handy", "mednafen_lynx"), setOf("lnx", "zip"), 0, emptyList()),
        Console("ngp", "Neo Geo Pocket", listOf("mednafen_ngp"), setOf("ngp", "ngc", "zip"), 0, listOf("ngpc")),
        Console("wswan", "WonderSwan", listOf("mednafen_wswan"), setOf("ws", "wsc", "zip"), 0, listOf("wswanc", "wonderswan", "wonderswancolor")),
        Console("colecovision", "ColecoVision", listOf("bluemsx"), setOf("col", "zip"), 0, emptyList()),
        Console("msx", "MSX", listOf("bluemsx", "fmsx"), setOf("rom", "mx1", "mx2", "dsk", "zip"), 0, listOf("msx1", "msx2")),
        Console("psx", "PlayStation", listOf("pcsx_rearmed"), setOf("cue", "chd", "pbp", "iso", "m3u", "ccd", "img"), 0, listOf("ps1", "psone")),
        Console("nds", "Nintendo DS", listOf("melonds", "desmume"), setOf("nds", "zip"), 1, listOf("ds")),
        Console("n64", "Nintendo 64", listOf("mupen64plus_next", "parallel_n64"), setOf("n64", "z64", "v64", "zip"), 2, emptyList()),
        Console("psp", "PlayStation Portable", listOf("ppsspp"), setOf("iso", "cso", "pbp", "chd"), 2, emptyList()),
        Console("saturn", "Sega Saturn", listOf("yabasanshiro", "yabause"), setOf("cue", "chd", "iso", "zip"), 2, emptyList()),
        Console("dreamcast", "Sega Dreamcast", listOf("flycast"), setOf("cdi", "gdi", "chd", "cue", "zip"), 2, listOf("dc"))
    )

    private val parId = liste.associateBy { it.id }
    private val parNom: Map<String, Console> = HashMap<String, Console>().also { m ->
        for (c in liste) { m[c.id] = c; for (a in c.alias) m[a] = c }
    }

    fun avecId(id: String): Console? = parId[id]

    /** Console d'après le nom d'un sous-dossier (organisation RetroBat : roms/<console>/). */
    fun parDossier(nom: String): Console? = parNom[nom.lowercase().trim()]

    /** Console d'après l'extension, seulement quand elle ne laisse aucun doute. */
    fun parExtension(ext: String): Console? {
        val x = ext.lowercase()
        if (x in setOf("zip", "7z", "bin", "iso", "cue", "chd", "img", "rom", "dsk", "m3u", "pbp", "ccd", "cso")) return null
        return liste.firstOrNull { x in it.ext }
    }

    fun ramMo(ctx: Context): Long = try {
        val m = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(m)
        m.totalMem / (1024 * 1024)
    } catch (e: Throwable) { 2048 }

    /** 0 = mieux sur le PC, 1 = jouable mais exigeant, 2 = jouable ici. */
    fun jouableIci(c: Console, ctx: Context): Int {
        val ram = ramMo(ctx)
        return when (c.poids) {
            0 -> 2
            1 -> if (ram < 1800) 0 else 2
            else -> if (ram < 3000) 0 else if (ram < 4500) 1 else 2
        }
    }

    fun etiquette(c: Console, ctx: Context): String = when (jouableIci(c, ctx)) {
        2 -> "Jouable ici"
        1 -> "Jouable ici (exigeant)"
        else -> "Mieux sur le PC"
    }
}

class JeuRetro(
    val chemin: String,
    val fichier: String,
    val nom: String,
    val console: String,
    val taille: Long,
    val pc: String,
    val ip: String,
    val image: String,
    val description: String
) {
    fun json(): JSONObject = JSONObject().put("c", chemin).put("f", fichier).put("n", nom).put("k", console).put("t", taille)
        .put("p", pc).put("i", ip).put("m", image).put("d", description)

    companion object {
        fun de(o: JSONObject) = JeuRetro(o.optString("c"), o.optString("f"), o.optString("n"), o.optString("k"), o.optLong("t"),
            o.optString("p"), o.optString("i"), o.optString("m"), o.optString("d"))
    }
}

/** Un dossier de jeux rétro d'un PC (par exemple smb://192.168.1.20/D_fixe/Retro/). */
class RacineRetro(val ip: String, val pc: String, val chemin: String, val manuel: Boolean) {
    fun json(): JSONObject = JSONObject().put("i", ip).put("p", pc).put("c", chemin).put("m", manuel)
    companion object {
        fun de(o: JSONObject) = RacineRetro(o.optString("i"), o.optString("p"), o.optString("c"), o.optBoolean("m"))
    }
}

/**
 * Bibliothèque de jeux rétro des PC : trouvée toute seule (D_fixe/Retro, puis dossiers « roms »),
 * classée par console, gardée sur l'appareil (liste en cache) et rafraîchie en arrière-plan.
 */
class Retro(private val ctx: Context, private val partages: Partages) {

    companion object {
        const val ETIQUETTE = "MaisonRetro"
        private val PAQUETS = listOf("com.retroarch", "com.retroarch.aarch64", "com.retroarch.ra32", "com.retroarch.plus")
        private val IGNORES = setOf("images", "image", "media", "manuals", "manual", "videos", "video", "downloaded_images", "downloaded_media",
            "covers", "boxart", "snaps", "marquees", "thumbnails", "screenshots", "cheats", "saves", "states", "bios", "system", "\$recycle.bin")
        private val SYSTEME = setOf("windows", "program files", "program files (x86)", "programdata", "system volume information", "recovery",
            "\$recycle.bin", "appdata", "users", "boot", "perflogs", "msocache", "node_modules", ".git")
        private val NOMS_BIBLIO = setOf("retro", "roms", "retrogaming", "jeux retro", "jeux rétro", "retrobat", "emulation", "emulateurs")
        val cacheImages = object : LruCache<String, Bitmap>(24) {}
    }

    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)
    private val fichierIndex get() = File(ctx.filesDir, "retro_index.json")

    // ---------- état gardé ----------

    class Etat(val date: Long, val racines: List<RacineRetro>, val jeux: List<JeuRetro>)

    fun etat(): Etat? = try {
        val o = JSONObject(fichierIndex.readText())
        val r = o.optJSONArray("racines") ?: JSONArray()
        val j = o.optJSONArray("jeux") ?: JSONArray()
        Etat(o.optLong("date"), (0 until r.length()).map { RacineRetro.de(r.getJSONObject(it)) }, (0 until j.length()).map { JeuRetro.de(j.getJSONObject(it)) })
    } catch (e: Throwable) { null }

    private fun ecrire(e: Etat) {
        try {
            val r = JSONArray(); for (x in e.racines) r.put(x.json())
            val j = JSONArray(); for (x in e.jeux) j.put(x.json())
            fichierIndex.writeText(JSONObject().put("date", e.date).put("racines", r).put("jeux", j).toString())
        } catch (x: Throwable) { Log.w(ETIQUETTE, "index non écrit : $x") }
    }

    /** Dossiers ajoutés à la main (réglage « Dossier des jeux rétro »). */
    fun manuels(): List<RacineRetro> = try {
        val a = JSONArray(prefs.getString("retro_manuels", "[]"))
        (0 until a.length()).map { RacineRetro.de(a.getJSONObject(it)) }
    } catch (e: Throwable) { emptyList() }

    fun ajouterManuel(r: RacineRetro) {
        val l = manuels().filter { it.chemin != r.chemin } + r
        val a = JSONArray(); for (x in l) a.put(x.json())
        prefs.edit().putString("retro_manuels", a.toString()).apply()
        fichierIndex.delete()
    }

    fun retirerManuel(chemin: String) {
        val a = JSONArray(); for (x in manuels().filter { it.chemin != chemin }) a.put(x.json())
        prefs.edit().putString("retro_manuels", a.toString()).apply()
        fichierIndex.delete()
    }

    // ---------- recherche de la bibliothèque ----------

    private fun cle(s: String) = s.trimEnd('/').substringAfterLast('/')

    private fun dossiersDe(chemin: String): List<Partages.Entree> =
        try { partages.lister(chemin, emptySet()).filter { it.dossier } } catch (e: Throwable) { emptyList() }

    /** Cherche les dossiers de jeux rétro d'un PC : D_fixe/Retro d'abord, puis tout dossier « roms » / « Retro » (profondeur limitée). */
    fun chercherRacines(ip: String, pc: String, progres: (String) -> Unit): List<RacineRetro> {
        val trouvees = ArrayList<RacineRetro>()
        val vus = HashSet<String>()
        fun ajouter(chemin: String) { if (vus.add(chemin.lowercase())) trouvees.add(RacineRetro(ip, pc, chemin, false)) }
        val partagesPc = try { partages.partages(ip) } catch (e: Throwable) { Log.i(ETIQUETTE, "partages de $ip : ${partages.raison(e)}"); return emptyList() }
        // 1) le dossier connu du PC fixe : D:\Retro, partagé sous D_fixe
        for (p in partagesPc.filter { it.nom.equals("D_fixe", true) }) {
            progres("$pc : ${p.nom}…")
            dossiersDe(p.chemin).firstOrNull { it.nom.equals("Retro", true) }?.let { ajouter(it.chemin) }
        }
        // 2) dossiers « roms » ou « Retro » dans tous les partages, trois niveaux au plus
        var budget = 80
        fun explorer(chemin: String, profondeur: Int) {
            if (budget <= 0 || profondeur > 3) return
            budget--
            for (d in dossiersDe(chemin)) {
                val n = d.nom.lowercase()
                if (n in SYSTEME || n.startsWith("\$")) continue
                if (n in NOMS_BIBLIO) ajouter(d.chemin)
                else explorer(d.chemin, profondeur + 1)
            }
        }
        for (p in partagesPc) {
            progres("$pc : ${p.nom}…")
            // le partage lui-même peut être un dossier « roms »
            if (p.nom.lowercase() in NOMS_BIBLIO) ajouter(p.chemin) else explorer(p.chemin, 1)
        }
        // un dossier « Retro » qui contient « roms » : on garde seulement le dossier du dessus
        return trouvees.filter { t -> trouvees.none { o -> o !== t && t.chemin.trimEnd('/').startsWith(o.chemin.trimEnd('/') + "/") } }
    }

    /** Lit un dossier de jeux (organisation RetroBat roms/<console>/, ou dossier à plat) et renvoie les jeux. */
    fun lireRacine(r: RacineRetro, progres: (String) -> Unit): List<JeuRetro> {
        val jeux = ArrayList<JeuRetro>()
        var base = r.chemin.trimEnd('/') + "/"
        val dedans = dossiersDe(base)
        dedans.firstOrNull { it.nom.equals("roms", true) }?.let { base = it.chemin.trimEnd('/') + "/" }
        val sousDossiers = if (base == r.chemin.trimEnd('/') + "/") dedans else dossiersDe(base)
        var consoleTrouvee = false
        for (d in sousDossiers) {
            val c = Consoles.parDossier(d.nom) ?: continue
            consoleTrouvee = true
            progres("${r.pc} : ${c.nom}…")
            lireConsole(r, d.chemin, c, jeux)
        }
        // Dossier à plat, ou jeux posés à la racine : classés d'après l'extension
        try {
            for (f in partages.lister(base, emptySet())) {
                if (f.dossier) continue
                val c = Consoles.parExtension(f.nom.substringAfterLast('.', "")) ?: continue
                jeux.add(JeuRetro(f.chemin, f.nom, nomPropre(f.nom), c.id, f.taille, r.pc, r.ip, "", ""))
            }
        } catch (e: Throwable) { }
        if (!consoleTrouvee) {
            for (d in sousDossiers) {
                if (d.nom.lowercase() in IGNORES) continue
                try {
                    for (f in partages.lister(d.chemin, emptySet())) {
                        if (f.dossier) continue
                        val c = Consoles.parExtension(f.nom.substringAfterLast('.', "")) ?: continue
                        jeux.add(JeuRetro(f.chemin, f.nom, nomPropre(f.nom), c.id, f.taille, r.pc, r.ip, "", ""))
                    }
                } catch (e: Throwable) { }
            }
        }
        return jeux
    }

    private class Fiche(val nom: String, val image: String, val description: String)

    private fun lireConsole(r: RacineRetro, dossier: String, c: Console, jeux: MutableList<JeuRetro>) {
        val racine = dossier.trimEnd('/') + "/"
        val fiches = lireGamelist(racine)
        val images = HashMap<String, String>()
        for (sous in listOf("images", "media/images", "media/box2dfront", "media/boxart", "downloaded_images")) {
            try {
                val liste = partages.lister(racine + sous + "/", Partages.EXT_PHOTOS)
                for (f in liste) if (!f.dossier) {
                    var b = f.nom.substringBeforeLast('.').lowercase()
                    for (suf in listOf("-image", "-thumb", "-box", "-boxart", "-mix")) b = b.removeSuffix(suf)
                    if (!images.containsKey(b)) images[b] = f.chemin
                }
                if (images.isNotEmpty()) break
            } catch (e: Throwable) { }
        }
        fun parcourir(chemin: String, profondeur: Int) {
            val liste = try { partages.lister(chemin, emptySet()) } catch (e: Throwable) { return }
            // si un .cue est là, les .bin qui l'accompagnent ne sont pas des jeux à part
            val avecCue = liste.any { !it.dossier && it.nom.lowercase().endsWith(".cue") }
            for (f in liste) {
                if (f.dossier) {
                    if (profondeur < 2 && f.nom.lowercase() !in IGNORES) parcourir(f.chemin, profondeur + 1)
                    continue
                }
                val ext = f.nom.substringAfterLast('.', "").lowercase()
                if (ext !in c.ext) continue
                if (avecCue && ext == "bin") continue
                val rel = f.chemin.removePrefix(racine)
                val fiche = fiches[rel.lowercase()]
                val base = f.nom.substringBeforeLast('.').lowercase()
                val image = fiche?.image?.ifEmpty { null } ?: images[base] ?: ""
                jeux.add(JeuRetro(f.chemin, f.nom, fiche?.nom?.takeIf { it.isNotBlank() } ?: nomPropre(f.nom), c.id, f.taille, r.pc, r.ip, image, fiche?.description ?: ""))
            }
        }
        parcourir(racine, 0)
    }

    /** gamelist.xml de RetroBat : nom, image et description de chaque jeu (clé : chemin relatif en minuscules). */
    private fun lireGamelist(racine: String): Map<String, Fiche> {
        val m = HashMap<String, Fiche>()
        try {
            val f = partages.fichier(racine + "gamelist.xml")
            if (!f.exists() || f.length() > 8L * 1024 * 1024) return m
            val texte = f.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }.replace("\uFEFF", "")
            val p = XmlPullParserFactory.newInstance().newPullParser()
            p.setInput(StringReader(texte))
            var chemin = ""; var nom = ""; var image = ""; var desc = ""; var champ = ""; var dansJeu = false
            var e = p.eventType
            while (e != XmlPullParser.END_DOCUMENT) {
                when (e) {
                    XmlPullParser.START_TAG -> {
                        if (p.name == "game") { dansJeu = true; chemin = ""; nom = ""; image = ""; desc = "" }
                        else if (dansJeu) champ = p.name
                    }
                    XmlPullParser.TEXT -> if (dansJeu) {
                        val t = p.text.trim()
                        if (t.isNotEmpty()) when (champ) {
                            "path" -> chemin = t; "name" -> nom = t; "image" -> image = t; "desc" -> desc = t
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (p.name == "game") {
                            dansJeu = false
                            if (chemin.isNotEmpty()) {
                                val rel = chemin.removePrefix("./").replace('\\', '/')
                                val img = if (image.isEmpty()) "" else racine + image.removePrefix("./").replace('\\', '/')
                                m[rel.lowercase()] = Fiche(nom, img, desc)
                            }
                        }
                        champ = ""
                    }
                }
                e = p.next()
            }
        } catch (e: Throwable) { Log.i(ETIQUETTE, "gamelist.xml illisible : $e") }
        return m
    }

    /**
     * Recherche complète : dossiers manuels + dossiers trouvés sur les PC allumés, puis lecture de chaque dossier.
     * À appeler hors du fil de l'écran.
     */
    fun actualiser(pcs: List<AppareilReseau>, progres: (String) -> Unit): Etat {
        val racines = ArrayList<RacineRetro>(manuels())
        for (pc in pcs) {
            if (!(445 in pc.ports || 139 in pc.ports)) continue
            for (r in chercherRacines(pc.ip, pc.nom, progres)) if (racines.none { it.chemin.equals(r.chemin, true) }) racines.add(r)
        }
        val jeux = ArrayList<JeuRetro>()
        val vus = HashSet<String>()
        for (r in racines) {
            try {
                for (j in lireRacine(r, progres)) if (vus.add(j.chemin)) jeux.add(j)
            } catch (e: Throwable) { Log.i(ETIQUETTE, "dossier ${r.chemin} illisible : $e") }
        }
        val e = Etat(System.currentTimeMillis(), racines, jeux)
        // On ne garde pas une liste vide quand les PC n'ont simplement pas répondu
        if (jeux.isNotEmpty() || racines.isNotEmpty()) ecrire(e)
        Log.i(ETIQUETTE, "bibliothèque : ${racines.size} dossier(s), ${jeux.size} jeu(x)")
        return e
    }

    // ---------- noms ----------

    fun nomPropre(fichier: String): String {
        var n = fichier.substringBeforeLast('.')
        val disque = Regex("""\((?:Disc|Disk|CD)\s*(\d+)[^)]*\)""", RegexOption.IGNORE_CASE).find(n)?.groupValues?.get(1)
        n = n.replace(Regex("""\([^)]*\)|\[[^\]]*]"""), " ")
        n = n.replace('_', ' ').replace(Regex("""\s+"""), " ").trim().trimEnd('-', ' ')
        val m = Regex("""^(.*), (The|A|An|Le|La|Les|Un|Une)$""").find(n)
        if (m != null) n = m.groupValues[2] + " " + m.groupValues[1]
        if (disque != null) n += " - Disque $disque"
        return if (n.isEmpty()) fichier.substringBeforeLast('.') else n
    }

    // ---------- favoris et récents ----------

    private fun lireListe(cle: String): MutableList<String> = try {
        val a = JSONArray(prefs.getString(cle, "[]")); (0 until a.length()).map { a.getString(it) }.toMutableList()
    } catch (e: Throwable) { ArrayList() }

    private fun ecrireListe(cle: String, l: List<String>) {
        val a = JSONArray(); for (x in l) a.put(x); prefs.edit().putString(cle, a.toString()).apply()
    }

    fun favoris(): List<String> = lireListe("retro_fav")
    fun estFavori(j: JeuRetro) = favoris().contains(j.chemin)
    fun basculerFavori(j: JeuRetro): Boolean {
        val l = lireListe("retro_fav")
        val maintenant = if (l.contains(j.chemin)) { l.remove(j.chemin); false } else { l.add(j.chemin); true }
        ecrireListe("retro_fav", l)
        return maintenant
    }

    fun recents(): List<String> = lireListe("retro_recents")
    fun noterRecent(j: JeuRetro) {
        val l = lireListe("retro_recents"); l.remove(j.chemin); l.add(0, j.chemin)
        ecrireListe("retro_recents", l.take(20))
    }

    // ---------- RetroArch ----------

    fun paquetInstalle(): String? = PAQUETS.firstOrNull { try { ctx.packageManager.getLaunchIntentForPackage(it) != null } catch (e: Throwable) { false } }

    /** true = le cœur est absent, false = présent, null = Android ne laisse pas voir le dossier de RetroArch. */
    fun noyauAbsent(paquet: String, noyau: String): Boolean? {
        val dossier = File("/data/data/$paquet/cores")
        return if (dossier.canRead()) !File(dossier, "${noyau}_libretro_android.so").exists() else null
    }

    fun noyauChoisi(c: Console): String = c.noyaux.first()

    /** L'intention envoyée à RetroArch (journalisée pour les essais). */
    fun intention(paquet: String, noyau: String, rom: String): Intent {
        val i = Intent(Intent.ACTION_MAIN)
        i.component = ComponentName(paquet, "com.retroarch.browser.retroactivity.RetroActivityFuture")
        i.putExtra("ROM", rom)
        i.putExtra("LIBRETRO", "/data/data/$paquet/cores/${noyau}_libretro_android.so")
        i.putExtra("CONFIGFILE", "/storage/emulated/0/Android/data/$paquet/files/retroarch.cfg")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        Log.i(ETIQUETTE, "intention RetroArch : composant=${i.component?.flattenToShortString()} ROM=$rom LIBRETRO=/data/data/$paquet/cores/${noyau}_libretro_android.so " +
            "CONFIGFILE=/storage/emulated/0/Android/data/$paquet/files/retroarch.cfg drapeaux=0x" + Integer.toHexString(i.flags))
        return i
    }

    // ---------- copie du jeu dans le cache de l'appareil ----------

    /** Dossier où RetroArch pourra lire le jeu (Android 9 et avant : cache externe ; ensuite : dossier Téléchargements). */
    private class Cible(val chemin: String, val uri: String)

    private fun creer(nom: String): Pair<java.io.OutputStream, Cible>? {
        if (Build.VERSION.SDK_INT >= 29) {
            val r = ctx.contentResolver
            val relatif = "Download/MaMaisonRetro"
            // même nom déjà là (copie précédente) : on le remplace
            try {
                r.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf(nom, "$relatif%"))
            } catch (e: Throwable) { }
            val v = ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, nom)
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, relatif)
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return null
            val flux = r.openOutputStream(uri) ?: return null
            var chemin = "${Environment.getExternalStorageDirectory().absolutePath}/$relatif/$nom"
            try {
                r.query(uri, arrayOf("_data"), null, null, null)?.use { k -> if (k.moveToFirst()) k.getString(0)?.let { chemin = it } }
            } catch (e: Throwable) { }
            return Pair(flux, Cible(chemin, uri.toString()))
        }
        val dossier = File(ctx.externalCacheDir ?: ctx.cacheDir, "retro")
        dossier.mkdirs()
        val f = File(dossier, nom)
        return Pair(f.outputStream(), Cible(f.absolutePath, ""))
    }

    private fun effacer(c: Cible) {
        try { if (c.uri.isNotEmpty()) ctx.contentResolver.delete(android.net.Uri.parse(c.uri), null, null) else File(c.chemin).delete() } catch (e: Throwable) { }
    }

    private fun lireCaches(): MutableList<List<Cible>> = try {
        val a = JSONArray(prefs.getString("retro_cache", "[]"))
        (0 until a.length()).map { i ->
            val g = a.getJSONArray(i)
            (0 until g.length()).map { k -> Cible(g.getJSONObject(k).optString("c"), g.getJSONObject(k).optString("u")) }
        }.toMutableList()
    } catch (e: Throwable) { ArrayList() }

    private fun ecrireCaches(l: List<List<Cible>>) {
        val a = JSONArray()
        for (g in l) { val b = JSONArray(); for (c in g) b.put(JSONObject().put("c", c.chemin).put("u", c.uri)); a.put(b) }
        prefs.edit().putString("retro_cache", a.toString()).apply()
    }

    /** Garde les 10 derniers jeux copiés, efface les autres. */
    private fun nettoyer(nouveau: List<Cible>) {
        val l = lireCaches()
        l.removeAll { g -> g.any { x -> nouveau.any { it.chemin == x.chemin } } }
        l.add(0, nouveau)
        while (l.size > 10) { for (c in l.removeAt(l.size - 1)) effacer(c) }
        ecrireCaches(l)
    }

    /** Fichiers à copier avec le jeu : pour un .cue, les .bin cités ; sinon le fichier seul. */
    private fun fichiersDuJeu(j: JeuRetro): List<String> {
        val liste = arrayListOf(j.chemin)
        if (j.fichier.lowercase().endsWith(".cue")) {
            try {
                val texte = partages.fichier(j.chemin).inputStream.use { String(it.readBytes(), Charsets.ISO_8859_1) }
                val dossier = j.chemin.substringBeforeLast('/') + "/"
                for (m in Regex("""FILE\s+"([^"]+)"""", RegexOption.IGNORE_CASE).findAll(texte)) liste.add(dossier + m.groupValues[1])
            } catch (e: Throwable) { }
        }
        return liste
    }

    /**
     * Copie le jeu ; renvoie le chemin du fichier principal sur l'appareil, ou lance une erreur lisible.
     * progres(octets copiés, octets au total) ; annule() = true pour arrêter.
     */
    fun copier(j: JeuRetro, progres: (Long, Long) -> Unit, annule: () -> Boolean): String {
        val fichiers = fichiersDuJeu(j)
        var total = 0L
        for (c in fichiers) total += try { partages.fichier(c).length() } catch (e: Throwable) { 0L }
        val libre = (ctx.externalCacheDir ?: ctx.cacheDir).usableSpace
        if (total > 0 && libre < total + 50L * 1024 * 1024) throw IllegalStateException("pas assez de place sur cet appareil (il faut ${total / (1024 * 1024) + 50} Mo libres)")
        val faits = ArrayList<Cible>()
        var copie = 0L
        var principal = ""
        try {
            for ((n, c) in fichiers.withIndex()) {
                val nom = c.substringAfterLast('/')
                val (sortie, cible) = creer(nom) ?: throw IllegalStateException("impossible d'écrire sur cet appareil")
                faits.add(cible)
                if (n == 0) principal = cible.chemin
                sortie.use { out ->
                    partages.fichier(c).inputStream.use { entree ->
                        val tampon = ByteArray(64 * 1024)
                        while (true) {
                            val lu = entree.read(tampon)
                            if (lu < 0) break
                            out.write(tampon, 0, lu)
                            copie += lu
                            progres(copie, total)
                            if (annule()) throw InterruptedException("copie annulée")
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            for (c in faits) effacer(c)
            throw e
        }
        nettoyer(faits)
        Log.i(ETIQUETTE, "jeu copié : $principal (${copie / 1024} Ko)")
        return principal
    }

    // ---------- jaquettes ----------

    fun jaquette(chemin: String, taillePx: Int): Bitmap? {
        cacheImages.get(chemin)?.let { return it }
        return try {
            val octets = partages.fichier(chemin).inputStream.use { it.readBytes() }
            val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(octets, 0, octets.size, o)
            var s = 1
            while (o.outWidth / (s * 2) >= taillePx && o.outHeight / (s * 2) >= taillePx) s *= 2
            val o2 = BitmapFactory.Options(); o2.inSampleSize = s
            val b = BitmapFactory.decodeByteArray(octets, 0, octets.size, o2)
            if (b != null) cacheImages.put(chemin, b)
            b
        } catch (e: Throwable) { null }
    }

    // ---------- installer RetroArch ----------

    /** Adresse de l'APK officiel de RetroArch : F-Droid d'abord (dernière version lue à l'instant), sinon le serveur officiel libretro. */
    fun adresseApk(): String? {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v7a"
        // 1) F-Droid : la liste des versions de com.retroarch
        try {
            val t = Reseau.lire("https://f-droid.org/api/v1/packages/com.retroarch", 10000)
            if (t != null) {
                val a = JSONObject(t).optJSONArray("packages")
                if (a != null && a.length() > 0) {
                    val codes = (0 until a.length()).map { a.getJSONObject(it).optLong("versionCode") }.sortedDescending()
                    val suggere = JSONObject(t).optLong("suggestedVersionCode")
                    for (code in (listOf(suggere) + codes).filter { it > 0 }.distinct()) {
                        val u = "https://f-droid.org/repo/com.retroarch_$code.apk"
                        if (existe(u)) { Log.i(ETIQUETTE, "APK RetroArch (F-Droid) : $u (processeur $abi)"); return u }
                    }
                }
            }
        } catch (e: Throwable) { Log.i(ETIQUETTE, "F-Droid : $e") }
        // 2) serveur officiel libretro : dernière version stable
        try {
            val page = Reseau.lire("https://buildbot.libretro.com/stable/", 10000)
            if (page != null) {
                val versions = Regex("""href="(\d+(?:\.\d+)+)/"""").findAll(page).map { it.groupValues[1] }.toList()
                    .sortedWith(compareBy({ it.split('.').getOrNull(0)?.toIntOrNull() ?: 0 }, { it.split('.').getOrNull(1)?.toIntOrNull() ?: 0 }, { it.split('.').getOrNull(2)?.toIntOrNull() ?: 0 }))
                val v = versions.lastOrNull()
                if (v != null) {
                    val nom = when (abi) { "arm64-v8a" -> "RetroArch_aarch64.apk"; "armeabi-v7a" -> "RetroArch_ra32.apk"; else -> "RetroArch.apk" }
                    for (n in listOf(nom, "RetroArch.apk")) {
                        val u = "https://buildbot.libretro.com/stable/$v/android/$n"
                        if (existe(u)) { Log.i(ETIQUETTE, "APK RetroArch (libretro) : $u"); return u }
                    }
                }
            }
        } catch (e: Throwable) { Log.i(ETIQUETTE, "libretro : $e") }
        return null
    }

    private fun existe(u: String): Boolean = try {
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "HEAD"; c.connectTimeout = 8000; c.readTimeout = 8000; c.instanceFollowRedirects = true
        val ok = c.responseCode in 200..299
        c.disconnect(); ok
    } catch (e: Throwable) { false }
}
