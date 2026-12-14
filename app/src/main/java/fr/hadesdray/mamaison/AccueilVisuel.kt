package fr.hadesdray.mamaison

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Nouvel écran d'accueil des thèmes à images (Nuit prestige, Armure de titane, Vaisseau vivant) :
 * heure et date, météo, encadré « Parler à l'IA » avec l'essaim, bandeau de voyants, tuiles des PC,
 * grande tuile Films et séries, tuiles Jeux / Musique / Photos / Domotique, rangée basse.
 * Toutes les mesures sont données sur une largeur de référence de 1080 pixels, puis mises à l'échelle de l'écran.
 */
class AccueilVisuel(private val a: MainActivity) {

    private lateinit var th: Theme
    private lateinit var im: Images
    private var u = 1f
    private var generation = 0

    private fun r(v: Int): Int = (v * u).toInt()
    private fun rf(v: Float): Float = v * u

    // ---------- briques ----------

    private fun texte(t: String, taille: Float, couleur: Int, serif: Boolean = false, gras: Boolean = false): TextView {
        val v = TextView(a)
        v.text = t
        v.setTextColor(couleur)
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, rf(taille))
        v.includeFontPadding = false
        v.typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, if (gras || serif) Typeface.BOLD else Typeface.NORMAL)
        if (!gras && !serif) v.typeface = Typeface.SANS_SERIF
        return v
    }

    private fun icone(nom: String, taille: Int): ImageView {
        val v = ImageView(a)
        v.scaleType = ImageView.ScaleType.FIT_CENTER
        v.setImageBitmap(Visuels.icone(a, th, nom))
        v.layoutParams = LinearLayout.LayoutParams(r(taille), r(taille))
        return v
    }

    private fun element(nom: String, taille: Int): ImageView {
        val v = ImageView(a)
        v.scaleType = ImageView.ScaleType.FIT_CENTER
        v.setImageBitmap(Visuels.image(a, th, "e_$nom"))
        v.layoutParams = LinearLayout.LayoutParams(r(taille), r(taille))
        return v
    }

    private fun cadre(v: View, nom: String, marge: Int) {
        val b = Visuels.image(a, th, "e_$nom")
        if (b != null) v.background = Etire(b, marge, u)
        else {
            val g = GradientDrawable()
            g.setColor(th.carte)
            g.cornerRadius = rf(24f)
            v.background = g
        }
    }

    private fun voyant(etat: Int): ImageView {
        val v = ImageView(a)
        v.setImageBitmap(Visuels.image(a, th, "e_voyant_" + when (etat) { 1 -> "vert"; 0 -> "rouge"; else -> "gris" }))
        v.layoutParams = LinearLayout.LayoutParams(r(34), r(34))
        return v
    }

    private fun lp(l: Int, h: Int, poids: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(l, h, poids)

    private fun ouvrableAvec(v: View, description: String, action: () -> Unit) {
        v.isClickable = true
        v.contentDescription = description
        v.setOnClickListener { action() }
        a.effetAppui(v)
    }

    // ---------- éléments mis à jour sans recharger la page ----------

    private lateinit var heure: TextView
    private lateinit var date: TextView
    private lateinit var meteoTemp: TextView
    private lateinit var meteoCiel: TextView
    private lateinit var meteoIcone: ImageView
    private lateinit var meteoVent: TextView
    private lateinit var meteoMaison: TextView
    private lateinit var meteoHaut: LinearLayout
    private lateinit var meteoVentLigne: LinearLayout
    private lateinit var meteoMaisonLigne: LinearLayout
    private lateinit var meteoAucune: TextView
    private lateinit var statutIa: TextView
    private lateinit var essaim: Essaim
    private lateinit var bandeauVoyants: LinearLayout
    private lateinit var filmsInfo: TextView
    private lateinit var filmsReprise: TextView
    private lateinit var domoInfo: TextView
    private class TuilePc(val slot: String, val voyant: LinearLayout, val etat: TextView)
    private val tuilesPc = ArrayList<TuilePc>()

    class Vo(val id: String, val nom: String, val etat: Int, val action: () -> Unit)
    private class Etats(
        val pcs: List<Passerelle.Pc>, val disques: List<Pair<String, Boolean>>?, val tele: Int?,
        val dyson: Int, val prises: Int?, val domo: String, val tempMaison: String?
    )
    private var dernierDisques: List<String> = emptyList()

    // ---------- page ----------

    fun afficher() {
        th = a.th
        im = th.images ?: return
        generation++
        val gen = generation
        val dm = a.resources.displayMetrics
        val wPx = dm.widthPixels
        val hPx = dm.heightPixels
        val large = wPx > hPx * 1.2f
        val colonne = if (large) wPx / 2 else wPx
        u = colonne / 1080f
        tuilesPc.clear()

        val racine = FrameLayout(a)
        racine.background = FondImage(a, th)
        val defil = ScrollView(a)
        defil.isFillViewport = true
        defil.isVerticalScrollBarEnabled = false
        val m = r(im.margeEcran)

        fun colonneVide(g: Int, d: Int): LinearLayout {
            val c = LinearLayout(a)
            c.orientation = LinearLayout.VERTICAL
            c.setPadding(g, r(50), d, r(150))
            return c
        }

        if (large) {
            val ligne = LinearLayout(a)
            ligne.orientation = LinearLayout.HORIZONTAL
            val gauche = colonneVide(m, r(30))
            val droite = colonneVide(r(30), m)
            ligne.addView(gauche, lp(0, -2, 1f))
            ligne.addView(droite, lp(0, -2, 1f))
            defil.addView(ligne)
            construireGauche(gauche)
            construireDroite(droite)
        } else {
            val c = colonneVide(m, m)
            defil.addView(c)
            construireGauche(c)
            construireDroite(c)
        }
        racine.addView(defil, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(racine)

        // premiers contenus tout de suite (dernières valeurs connues), puis mises à jour en fond
        majHorloge()
        Meteo.retenue(a)?.let { majMeteo(it, a.temperatureMaison()) } ?: majMeteo(null, a.temperatureMaison())
        majVoyants(emptyList())
        majFilms(null)
        demarrerTic(gen)
    }

    private fun construireGauche(c: LinearLayout) {
        // heure, date, météo
        val entete = LinearLayout(a)
        entete.orientation = LinearLayout.HORIZONTAL
        entete.setPadding(r(30), r(70), r(36), 0)
        val gauche = LinearLayout(a)
        gauche.orientation = LinearLayout.VERTICAL
        heure = texte("00:00", 132f, th.texte, serif = true)
        gauche.addView(heure)
        date = texte("", 36f, th.gris)
        date.setPadding(r(6), r(10), 0, 0)
        gauche.addView(date)
        entete.addView(gauche, lp(0, -2, 1.05f))

        val droite = LinearLayout(a)
        droite.orientation = LinearLayout.VERTICAL
        droite.gravity = Gravity.END
        meteoHaut = LinearLayout(a)
        meteoHaut.orientation = LinearLayout.HORIZONTAL
        meteoHaut.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        meteoIcone = icone("nuages", 104)
        meteoHaut.addView(meteoIcone)
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.END
        col.setPadding(r(14), 0, 0, 0)
        meteoTemp = texte("", 58f, th.accent, serif = true)
        meteoTemp.gravity = Gravity.END
        col.addView(meteoTemp)
        meteoCiel = texte("", 30f, th.gris)
        meteoCiel.gravity = Gravity.END
        col.addView(meteoCiel)
        meteoHaut.addView(col)
        droite.addView(meteoHaut)
        meteoVentLigne = LinearLayout(a)
        meteoVentLigne.orientation = LinearLayout.HORIZONTAL
        meteoVentLigne.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        meteoVentLigne.addView(icone("vent", 44))
        meteoVent = texte("", 28f, th.texte)
        meteoVent.setPadding(r(10), 0, 0, 0)
        meteoVentLigne.addView(meteoVent)
        val lpv = lp(-2, -2)
        lpv.topMargin = r(10)
        droite.addView(meteoVentLigne, lpv)
        meteoMaisonLigne = LinearLayout(a)
        meteoMaisonLigne.orientation = LinearLayout.HORIZONTAL
        meteoMaisonLigne.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        meteoMaisonLigne.addView(icone("temp_maison", 44))
        meteoMaison = texte("", 28f, th.texte)
        meteoMaison.setPadding(r(10), 0, 0, 0)
        meteoMaisonLigne.addView(meteoMaison)
        val lpm = lp(-2, -2)
        lpm.topMargin = r(8)
        droite.addView(meteoMaisonLigne, lpm)
        meteoAucune = texte("Météo : toucher pour choisir ta ville", 28f, th.gris)
        meteoAucune.gravity = Gravity.END
        ouvrableAvec(meteoAucune, "Choisir la ville pour la météo") { a.choisirVilleMeteo { rafraichirMeteo(true) } }
        droite.addView(meteoAucune)
        entete.addView(droite, lp(0, -2, 0.95f))
        c.addView(entete)

        // Parler à l'IA
        val ia = LinearLayout(a)
        ia.orientation = LinearLayout.HORIZONTAL
        ia.gravity = Gravity.CENTER_VERTICAL
        ia.setPadding(r(34), r(24), r(34), r(24))
        cadre(ia, "bandeau", im.margeBandeau)
        val micro = element("bouton_micro", 130)
        ia.addView(micro)
        val milieu = LinearLayout(a)
        milieu.orientation = LinearLayout.VERTICAL
        milieu.setPadding(r(24), 0, r(12), 0)
        milieu.addView(texte("Parler à l'IA", 44f, th.accent, serif = true))
        statutIa = texte("Question ou commande", 27f, th.gris)
        statutIa.setPadding(0, r(8), 0, 0)
        milieu.addView(statutIa)
        ia.addView(milieu, lp(0, -2, 1f))
        essaim = Essaim(a, th.accent)
        essaim.layoutParams = LinearLayout.LayoutParams(r(130), r(130))
        ia.addView(essaim)
        ouvrableAvec(ia, "Parler à l'IA : touche, puis parle") { parler() }
        val lpi = lp(-1, -2)
        lpi.topMargin = r(34)
        c.addView(ia, lpi)

        // mise à jour disponible
        MiseAJour.disponible(a)?.let { maj ->
            val b = LinearLayout(a)
            b.orientation = LinearLayout.VERTICAL
            b.setPadding(r(52), r(36), r(52), r(36))
            cadre(b, "bandeau", im.margeBandeau)
            b.addView(texte("Mise à jour " + maj.optString("nom") + " disponible", 32f, th.accent, serif = true))
            b.addView(texte("Touche ici pour voir ce qui change", 26f, th.gris))
            ouvrableAvec(b, "Mise à jour disponible") { a.aller("majs") }
            val l = lp(-1, -2)
            l.topMargin = r(24)
            c.addView(b, l)
        }

        // bandeau des voyants
        bandeauVoyants = LinearLayout(a)
        bandeauVoyants.orientation = LinearLayout.VERTICAL
        bandeauVoyants.setPadding(r(40), r(26), r(30), r(26))
        cadre(bandeauVoyants, "bandeau", im.margeBandeau)
        val lpb = lp(-1, -2)
        lpb.topMargin = r(26)
        c.addView(bandeauVoyants, lpb)

        // tuiles des deux PC
        val pcs = LinearLayout(a)
        pcs.orientation = LinearLayout.HORIZONTAL
        for ((i, slot) in listOf("fixe", "rog").withIndex()) {
            val t = tuilePc(slot)
            val l = lp(0, -1, 1f)
            if (i == 0) l.rightMargin = r(15) else l.leftMargin = r(15)
            pcs.addView(t, l)
        }
        val lpp = lp(-1, -2)
        lpp.topMargin = r(26)
        c.addView(pcs, lpp)
    }

    private fun construireDroite(c: LinearLayout) {
        // grande tuile Films et séries
        val films = LinearLayout(a)
        films.orientation = LinearLayout.HORIZONTAL
        films.gravity = Gravity.CENTER_VERTICAL
        films.setPadding(r(44), r(34), r(40), r(34))
        films.minimumHeight = r(280)
        cadre(films, "tuile_grande", im.margeTuile)
        val ic = icone("film", 190)
        films.addView(ic)
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(r(30), 0, 0, 0)
        col.addView(texte("Films et séries", 52f, th.texte, serif = true))
        filmsInfo = texte("", 29f, th.gris)
        filmsInfo.setPadding(0, r(12), 0, 0)
        col.addView(filmsInfo)
        filmsReprise = texte("", 29f, th.accent)
        filmsReprise.setPadding(0, r(10), 0, 0)
        filmsReprise.visibility = View.GONE
        col.addView(filmsReprise)
        films.addView(col, lp(0, -2, 1f))
        ouvrableAvec(films, "Films et séries") { a.aller("videos") }
        val lpf = lp(-1, -2)
        lpf.topMargin = r(34)
        c.addView(films, lpf)

        // Jeux, Musique, Photos, Domotique
        val defs = listOf(
            Triple("jeux", "Jeux", a.infoJeux()), Triple("musique", "Musique", "Musiques du PC"),
            Triple("photos", "Photos", "Photos du PC"), Triple("domotique", "Domotique", "")
        )
        var i = 0
        while (i < defs.size) {
            val rangee = LinearLayout(a)
            rangee.orientation = LinearLayout.HORIZONTAL
            for (j in 0..1) {
                val (id, titre, info) = defs[i + j]
                val t = tuileCarree(id, titre, info)
                val l = lp(0, -1, 1f)
                if (j == 0) l.rightMargin = r(15) else l.leftMargin = r(15)
                rangee.addView(t, l)
            }
            val lr = lp(-1, -2)
            lr.topMargin = r(28)
            c.addView(rangee, lr)
            i += 2
        }

        // séparateur et rangée basse
        val sep = ImageView(a)
        sep.setImageBitmap(Visuels.image(a, th, "e_separateur"))
        sep.scaleType = ImageView.ScaleType.FIT_CENTER
        val ls = lp(-1, r(60))
        ls.topMargin = r(34)
        c.addView(sep, ls)
        val bas = LinearLayout(a)
        bas.orientation = LinearLayout.HORIZONTAL
        bas.setPadding(r(34), r(22), r(34), r(22))
        cadre(bas, "bandeau", im.margeBandeau)
        val actions = listOf(
            Triple("reglages", "Réglages", "reglages"), Triple("mises_a_jour", "Mises à jour", "majs"),
            Triple("recherche", "Recherche", "recherche"), Triple("menu", "Tout", "tout"), Triple("signaler", "Signaler", "signaler")
        )
        for ((ico, lib, id) in actions) {
            val col2 = LinearLayout(a)
            col2.orientation = LinearLayout.VERTICAL
            col2.gravity = Gravity.CENTER_HORIZONTAL
            col2.setPadding(0, r(6), 0, r(6))
            val image = icone(ico, 92)
            col2.addView(image)
            col2.addView(texte(lib, 23f, th.gris))
            ouvrableAvec(col2, lib) { a.aller(id) }
            bas.addView(col2, lp(0, -2, 1f))
        }
        val lpbas = lp(-1, -2)
        lpbas.topMargin = r(14)
        c.addView(bas, lpbas)
    }

    private fun tuileCarree(id: String, titre: String, info: String): LinearLayout {
        val t = LinearLayout(a)
        t.orientation = LinearLayout.VERTICAL
        t.gravity = Gravity.CENTER_HORIZONTAL
        t.setPadding(r(24), r(34), r(24), r(46))
        t.minimumHeight = r(300)
        cadre(t, "tuile_moyenne", im.margeTuile)
        t.addView(icone(id, 126))
        val n = texte(titre, 38f, th.texte, serif = true)
        n.setPadding(0, r(14), 0, 0)
        n.gravity = Gravity.CENTER
        t.addView(n)
        val s = texte(info, 25f, th.gris)
        s.gravity = Gravity.CENTER
        s.setPadding(0, r(8), 0, 0)
        t.addView(s)
        if (id == "domotique") domoInfo = s
        ouvrableAvec(t, titre) { a.aller(id) }
        return t
    }

    private fun tuilePc(slot: String): LinearLayout {
        val t = LinearLayout(a)
        t.orientation = LinearLayout.VERTICAL
        t.setPadding(r(26), r(28), r(22), r(26))
        t.minimumHeight = r(190)
        cadre(t, "tuile_moyenne", im.margeTuile)
        val haut = LinearLayout(a)
        haut.orientation = LinearLayout.HORIZONTAL
        haut.gravity = Gravity.CENTER_VERTICAL
        haut.addView(icone(if (slot == "fixe") "pc_fixe" else "pc_portable", 120))
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(r(16), 0, 0, 0)
        val nomLigne = LinearLayout(a)
        nomLigne.orientation = LinearLayout.HORIZONTAL
        nomLigne.gravity = Gravity.CENTER_VERTICAL
        val v = LinearLayout(a)
        v.addView(voyant(-1))
        nomLigne.addView(v)
        val nom = texte(if (slot == "fixe") "PC fixe" else "ROG", 38f, th.texte, serif = true)
        nom.setPadding(r(12), 0, 0, 0)
        nomLigne.addView(nom)
        col.addView(nomLigne)
        val e = texte("vérification…", 27f, th.gris)
        e.setPadding(0, r(10), 0, 0)
        col.addView(e)
        haut.addView(col, lp(0, -2, 1f))
        t.addView(haut)
        tuilesPc.add(TuilePc(slot, v, e))
        ouvrableAvec(t, if (slot == "fixe") "PC fixe" else "ROG") { a.aller("ordinateurs") }
        return t
    }

    // ---------- mises à jour des éléments ----------

    private fun majHorloge() {
        val now = Date()
        heure.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(now)
        date.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
    }

    private fun majMeteo(c: Ciel?, maison: String?) {
        if (c == null) {
            meteoHaut.visibility = View.GONE
            meteoVentLigne.visibility = View.GONE
            meteoAucune.visibility = View.VISIBLE
            meteoAucune.text = if (Meteo.position(a) == null) "Météo : toucher pour choisir ta ville" else "Météo…"
        } else {
            meteoHaut.visibility = View.VISIBLE
            meteoVentLigne.visibility = View.VISIBLE
            meteoAucune.visibility = View.GONE
            meteoIcone.setImageBitmap(Visuels.icone(a, th, c.icone))
            meteoTemp.text = "${c.temperature} °C"
            meteoCiel.text = c.libelle
            meteoVent.text = c.vent
        }
        if (maison != null) { meteoMaisonLigne.visibility = View.VISIBLE; meteoMaison.text = "Maison $maison" }
        else meteoMaisonLigne.visibility = View.GONE
    }

    private fun majVoyants(l: List<Vo>) {
        bandeauVoyants.removeAllViews()
        if (l.isEmpty()) {
            bandeauVoyants.addView(texte("Recherche des appareils de la maison…", 28f, th.gris))
            return
        }
        var i = 0
        while (i < l.size) {
            val rangee = LinearLayout(a)
            rangee.orientation = LinearLayout.HORIZONTAL
            for (j in 0..2) {
                if (i + j < l.size) {
                    val vo = l[i + j]
                    val cel = LinearLayout(a)
                    cel.orientation = LinearLayout.HORIZONTAL
                    cel.gravity = Gravity.CENTER_VERTICAL
                    cel.setPadding(0, r(8), 0, r(8))
                    cel.addView(voyant(vo.etat))
                    val n = texte(vo.nom, 28f, th.texte)
                    n.setPadding(r(12), 0, r(4), 0)
                    n.maxLines = 2
                    cel.addView(n)
                    ouvrableAvec(cel, vo.nom + (when (vo.etat) { 1 -> " : connecté"; 0 -> " : non connecté"; else -> " : éteint ou inconnu" })) { vo.action() }
                    rangee.addView(cel, lp(0, -2, 1f))
                } else rangee.addView(View(a), lp(0, 1, 1f))
            }
            bandeauVoyants.addView(rangee)
            i += 3
        }
    }

    private fun majFilms(disques: List<Pair<String, Boolean>>?) {
        val ok = disques?.count { it.second } ?: 0
        val ko = (disques?.size ?: 0) - ok
        filmsInfo.text = when {
            disques == null -> "Disques du PC : vérification…"
            disques.isEmpty() -> "Films et séries du PC"
            else -> "$ok disque" + (if (ok > 1) "s" else "") + " connecté" + (if (ok > 1) "s" else "") + (if (ko > 0) " · $ko non connecté" + (if (ko > 1) "s" else "") else "")
        }
        val d = Reprises.derniere(a)
        if (d != null) {
            filmsReprise.visibility = View.VISIBLE
            filmsReprise.text = "Reprendre : " + d.nom + " — " + (d.pos / 60000) + " min"
            filmsReprise.isClickable = true
            filmsReprise.setOnClickListener { a.reprendre(d.lien, d.nom) }
        } else filmsReprise.visibility = View.GONE
    }

    private fun majPcs(pcs: List<Passerelle.Pc>) {
        // chaque PC est rangé dans « PC fixe » ou « ROG » selon son nom (DESKTOP… / LAPTOP…), les autres complètent les places libres
        val parSlot = HashMap<String, Passerelle.Pc>()
        val restes = ArrayList<Passerelle.Pc>()
        for (p in pcs) {
            val n = p.nom.uppercase(Locale.ROOT)
            val slot = if (n.startsWith("DESKTOP")) "fixe" else if (n.startsWith("LAPTOP")) "rog" else null
            if (slot != null && !parSlot.containsKey(slot)) parSlot[slot] = p else restes.add(p)
        }
        for (s in listOf("fixe", "rog")) if (!parSlot.containsKey(s) && restes.isNotEmpty()) parSlot[s] = restes.removeAt(0)
        for (t in tuilesPc) {
            val p = parSlot[t.slot]
            val etat = if (p == null) -1 else if (p.connecte) 1 else -1
            t.voyant.removeAllViews()
            t.voyant.addView(voyant(etat))
            t.etat.text = if (p == null) "pas encore vu" else if (p.connecte) "connecté" else "éteint"
        }
    }

    // ---------- rafraîchissement ----------

    private fun demarrerTic(gen: Int) {
        val rr = object : Runnable {
            var n = 0
            override fun run() {
                if (gen != generation || !a.enAccueil()) return
                majHorloge()
                if (n % 3 == 0) actualiserEtats(gen)
                if (n % 6 == 0) rafraichirMeteo(false)
                n++
                a.ui.postDelayed(this, 10000)
            }
        }
        a.minuteur = rr
        a.ui.post(rr)
    }

    private fun rafraichirMeteo(forcer: Boolean) {
        val gen = generation
        thread {
            val c = Meteo.lire(a, forcer)
            a.ui.post { if (gen == generation && a.enAccueil()) majMeteo(c, a.temperatureMaison()) }
        }
    }

    private fun actualiserEtats(gen: Int) {
        thread {
            val pcs = try { a.passerelle.toutes() } catch (e: Exception) { emptyList() }
            a.ui.post { if (gen == generation && a.enAccueil()) majPcs(pcs) }
            val base = pcs.firstOrNull { it.connecte }?.base
            // disques du PC (un voyant par disque)
            var disques: List<Pair<String, Boolean>>? = null
            if (base != null) {
                val t = Reseau.lire("$base/racines?type=videos", 20000)
                if (t != null) try {
                    val arr = JSONObject(t).optJSONArray("racines")
                    val m = LinkedHashMap<String, Boolean>()
                    if (arr != null) for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val l = o.optString("disque")
                        if (l.isEmpty()) continue
                        m[l] = (m[l] ?: false) || (o.optBoolean("entier", false) && o.optBoolean("connecte"))
                    }
                    disques = m.map { it.key to it.value }
                    dernierDisques = m.keys.toList()
                } catch (e: Exception) { }
            } else if (dernierDisques.isNotEmpty()) disques = dernierDisques.map { it to false }
            val teleConnue = a.reseau.connus().filter { it.genre == "tele" }
            val tele = if (teleConnue.isEmpty()) null else if (teleConnue.any { a.reseau.repond(it) }) 1 else 0
            val l = try { a.appareilsMaison() } catch (e: Exception) { null }
            if (l != null) a.appareilsCache = l
            val liens = a.moteurOuSmartLifePret()
            val prises = if (!liens) null else if (l != null) 1 else 0
            val allumes = l?.count { it.allume } ?: 0
            val domo = if (!liens) "À relier" else if (l == null) "Ne répond pas" else "$allumes appareil" + (if (allumes > 1) "s" else "") + " allumé" + (if (allumes > 1) "s" else "")
            val tempMaison = a.temperatureMaison()
            val dyson = if (a.dyson.relie) 1 else -1
            val e = Etats(pcs, disques, tele, dyson, prises, domo, tempMaison)
            a.ui.post {
                if (gen != generation || !a.enAccueil()) return@post
                val vo = ArrayList<Vo>()
                val parSlot = pcs.sortedBy { if (it.nom.uppercase(Locale.ROOT).startsWith("DESKTOP")) 0 else 1 }
                for (p in parSlot) {
                    val n = p.nom.uppercase(Locale.ROOT)
                    val nom = if (n.startsWith("DESKTOP")) "PC fixe" else if (n.startsWith("LAPTOP")) "ROG" else Passerelle.etiquette(p.nom).take(14)
                    vo.add(Vo("pc" + p.base, nom, if (p.connecte) 1 else -1) { a.aller("ordinateurs") })
                }
                if (pcs.isEmpty()) vo.add(Vo("pc", "PC", -1) { a.aller("ordinateurs") })
                e.disques?.forEach { (l2, ok) -> vo.add(Vo("d$l2", "Disque " + l2.removeSuffix(":"), if (ok) 1 else if (base == null) -1 else 0) { a.aller("videos") }) }
                if (e.tele != null) vo.add(Vo("tele", "Télé", e.tele) { a.aller("tele") })
                vo.add(Vo("dyson", "Dyson", e.dyson) { a.aller("dyson") })
                if (e.prises != null) vo.add(Vo("prises", "Prises", e.prises) { a.aller("prises") })
                majVoyants(vo)
                majFilms(e.disques)
                if (::domoInfo.isInitialized) domoInfo.text = e.domo
                if (e.tempMaison != null) majMeteo(Meteo.retenue(a), e.tempMaison)
            }
        }
    }

    // ---------- Parler à l'IA ----------

    private fun parler() {
        a.ecouterEssaim(essaim, { statutIa.text = it }) { phrase -> a.traiterPhrase(phrase) }
    }
}
