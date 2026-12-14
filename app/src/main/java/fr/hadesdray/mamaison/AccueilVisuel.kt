package fr.hadesdray.mamaison

import android.app.AlertDialog
import android.content.Intent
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
    private class TuilePc(val slot: String, val voyant: LinearLayout, val etat: TextView, val boutons: LinearLayout)
    private lateinit var reponseTxt: TextView
    private val reveil = HashMap<String, Long>()
    private var dernierPcs: List<Passerelle.Pc> = emptyList()
    private val tuilesPc = ArrayList<TuilePc>()

    class Vo(val id: String, val nom: String, val etat: Int, val action: () -> Unit)
    private class Etats(
        val pcs: List<Passerelle.Pc>, val disques: List<Pair<String, Boolean>>?, val tele: Int?,
        val dyson: Int, val prises: Int?, val domo: String, val tempMaison: String?
    )
    private var dernierDisques: List<String> = emptyList()
    /** Réduction automatique des tuiles quand l'accueil est trop haut pour l'écran (1 = taille normale). */
    private var facteur = 1f
    private var cleFacteur = ""
    private var essaisAjust = 0
    /** Épaisseur du cadre des tuiles, en pixels d'écran : le contenu ne doit jamais passer dessus. */
    private fun epaisseur() = (im.margeTuile * u).toInt() + r(6)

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
        val cle = "$wPx x $hPx ${th.id} ${a.resources.configuration.fontScale}"
        if (cle != cleFacteur) { cleFacteur = cle; facteur = 1f; essaisAjust = 0 }
        u = colonne / 1080f * facteur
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
            c.setPadding(g, r(50), d, r(40))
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
        // Tout l'accueil doit tenir au-dessus des barres du système : sinon les tuiles sont un peu réduites (jamais coupées)
        defil.post {
            if (gen != generation || defil.width <= 0 || defil.height <= 0) return@post
            val contenu = defil.getChildAt(0) ?: return@post
            contenu.measure(View.MeasureSpec.makeMeasureSpec(defil.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val besoin = contenu.measuredHeight
            val dispo = defil.height
            if (besoin > dispo + r(4) && facteur > 0.66f && essaisAjust < 3) {
                essaisAjust++
                facteur = maxOf(0.66f, facteur * dispo / besoin * 0.985f)
                afficher()
            }
        }
    }

    private fun construireGauche(c: LinearLayout) {
        // heure, date, météo
        val entete = LinearLayout(a)
        entete.orientation = LinearLayout.HORIZONTAL
        entete.setPadding(r(30), r(70) + r(im.margeEcran / 5), r(36) + r(maxOf(im.margeEcran / 2, 70)), 0)
        val gauche = LinearLayout(a)
        gauche.orientation = LinearLayout.VERTICAL
        heure = texte("00:00", 132f, th.texte, serif = true)
        gauche.addView(heure)
        date = texte("", 42f, th.texte)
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
        val clavier = icone("clavier", 64)
        clavier.contentDescription = "Écrire une question à l'IA"
        clavier.isClickable = true
        clavier.setOnClickListener { a.demanderQuestion { q -> traiter(q) } }
        clavier.setPadding(r(4), r(4), r(4), r(4))
        ia.addView(clavier)
        essaim = Essaim(a, th.accent)
        essaim.layoutParams = LinearLayout.LayoutParams(r(130), r(130))
        ia.addView(essaim)
        ouvrableAvec(ia, "Parler à l'IA : touche, puis parle") { parler() }
        val lpi = lp(-1, -2)
        lpi.topMargin = r(34)
        c.addView(ia, lpi)
        reponseTxt = texte("", 29f, th.texte)
        reponseTxt.setPadding(r(40), r(26), r(40), r(26))
        reponseTxt.setLineSpacing(0f, 1.15f)
        cadre(reponseTxt, "bandeau", im.margeBandeau)
        reponseTxt.visibility = View.GONE
        ouvrableAvec(reponseTxt, "Réponse de l'IA : toucher pour fermer") { reponseTxt.visibility = View.GONE }
        val lpr = lp(-1, -2)
        lpr.topMargin = r(20)
        c.addView(reponseTxt, lpr)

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
        films.setPadding(maxOf(r(44), epaisseur() + r(14)), maxOf(r(34), epaisseur()), maxOf(r(40), epaisseur() + r(10)), maxOf(r(34), epaisseur()))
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
        bas.setPadding(maxOf(r(34), (im.margeBandeau * u).toInt() + r(8)), maxOf(r(22), (im.margeBandeau * u).toInt()), maxOf(r(34), (im.margeBandeau * u).toInt() + r(8)), maxOf(r(22), (im.margeBandeau * u).toInt()))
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
        t.setPadding(maxOf(r(24), epaisseur()), maxOf(r(34), epaisseur()), maxOf(r(24), epaisseur()), maxOf(r(46), epaisseur() + r(8)))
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
        t.setPadding(maxOf(r(26), epaisseur()), maxOf(r(28), epaisseur()), maxOf(r(22), epaisseur()), maxOf(r(26), epaisseur() + r(6)))
        t.minimumHeight = r(300)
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
        val boutons = LinearLayout(a)
        boutons.orientation = LinearLayout.HORIZONTAL
        val lpbt = lp(-1, -2)
        lpbt.topMargin = r(18)
        t.addView(boutons, lpbt)
        tuilesPc.add(TuilePc(slot, v, e, boutons))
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
        dernierPcs = pcs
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
            if (p != null && p.connecte) reveil.remove(t.slot)
            val enReveil = p != null && !p.connecte && (reveil[t.slot] ?: 0L) > System.currentTimeMillis()
            val etat = if (p == null) -1 else if (p.connecte) 1 else -1
            t.voyant.removeAllViews()
            t.voyant.addView(voyant(etat))
            t.etat.text = if (p == null) "pas encore vu" else if (p.connecte && !p.passerelleOk) "allumé" else if (p.connecte) "connecté" else if (enReveil) "réveil en cours…" else "éteint"
            t.boutons.removeAllViews()
            val nom = if (t.slot == "fixe") "PC fixe" else "ROG"
            when {
                p == null -> ajouterBouton(t.boutons, "Chercher", true) { chercherPcs() }
                p.connecte && !p.passerelleOk -> ajouterBouton(t.boutons, "Détails", true) { a.aller("ordinateurs") }
                p.connecte -> {
                    ajouterBouton(t.boutons, "Écran", true) { ecranPc(p, nom) }
                    ajouterBouton(t.boutons, "Éteindre", false) { eteindrePc(p, nom) }
                }
                enReveil -> { }
                else -> ajouterBouton(t.boutons, "Allumer", true) { allumerPc(p, nom, t.slot) }
            }
        }
    }

    private fun ajouterBouton(parent: LinearLayout, libelle: String, principal: Boolean, action: () -> Unit) {
        val b = TextView(a)
        b.text = libelle
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, rf(29f))
        b.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        b.setTextColor(Color.parseColor(if (principal) im.texteBoutonPrincipal else im.texteBoutonSecondaire))
        val bm = Visuels.image(a, th, if (principal) im.boutonPrincipal else "e_bouton_bleu")
        if (bm != null) {
            val m = (bm.height * 0.42f).toInt()
            b.background = Etire(bm, m, 0, m, 0, r(80).toFloat() / bm.height)
        }
        ouvrableAvec(b, libelle, action)
        val l = lp(0, r(80), 1f)
        l.leftMargin = r(4)
        l.rightMargin = r(4)
        parent.addView(b, l)
    }

    // ---------- PC : écran, réveil, extinction ----------

    fun ecranPc(p: Passerelle.Pc, nom: String) {
        a.startActivity(Intent(a, EcranPcActivity::class.java).putExtra("hote", PcDistant.hoteDe(p.base)).putExtra("nom", nom))
    }

    fun chercherPcs() {
        a.message("Recherche des PC sur le Wi-Fi…")
        thread {
            val l = try { a.passerelle.toutes(true) } catch (e: Exception) { emptyList() }
            a.ui.post { if (a.enAccueil()) majPcs(l) }
        }
    }

    fun eteindrePc(p: Passerelle.Pc, nom: String) {
        AlertDialog.Builder(a)
            .setTitle("Éteindre $nom ?")
            .setMessage("Le PC va s'éteindre tout de suite. Pour le rallumer, touche « Allumer ».")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Éteindre") { _, _ ->
                thread {
                    val ok = PcDistant.eteindre(p.base)
                    a.ui.post {
                        a.message(if (ok) "$nom s'éteint." else "Le PC n'a pas répondu : il est peut-être déjà éteint, ou sa passerelle est trop ancienne.")
                        a.ui.postDelayed({ if (a.enAccueil()) actualiserEtats(generation) }, 9000)
                    }
                }
            }
            .afficher()
    }

    /** Paquet magique, puis attente : le voyant passe au vert dès que le PC répond. */
    fun allumerPc(p: Passerelle.Pc, nom: String, slot: String) {
        val macs = Passerelle.macs[p.base] ?: ""
        if (macs.isEmpty()) {
            a.message("L'adresse réseau de $nom n'est pas encore connue : allume-le une fois avec la passerelle à jour (version 5), l'appli la retiendra.")
            return
        }
        reveil[slot] = System.currentTimeMillis() + 150_000
        if (dernierPcs.isNotEmpty()) majPcs(dernierPcs)
        a.message("Signal de réveil envoyé à $nom : attends environ une minute.")
        thread {
            val ip = PcDistant.hoteDe(p.base)
            PcDistant.reveiller(a, macs, ip)
            val fin = System.currentTimeMillis() + 150_000
            var vu = false
            while (!vu && System.currentTimeMillis() < fin) {
                try { Thread.sleep(4000) } catch (e: InterruptedException) { }
                val t = Reseau.lire(p.base + "/ping", 1500)
                vu = t != null && t.contains("passerelle-maison")
                if (!vu) PcDistant.reveiller(a, macs, ip)
            }
            a.ui.post {
                if (!vu) { reveil.remove(slot); a.message("$nom ne répond pas : vérifie que le réveil par le réseau est activé dans son BIOS et dans Windows.") }
                if (a.enAccueil()) actualiserEtats(generation)
            }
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
            val base = pcs.firstOrNull { it.connecte && it.passerelleOk }?.base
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
        if (essaim.etat == Essaim.Etat.REPONSE) {
            a.voix.arreter()
            essaim.etat = Essaim.Etat.REPOS
            statutIa.text = "Question ou commande"
            return
        }
        if (essaim.etat == Essaim.Etat.REFLEXION || essaim.etat == Essaim.Etat.RECHERCHE) return
        a.ecouterEssaim(essaim, { statutIa.text = it }) { phrase -> traiter(phrase) }
    }

    /** Les commandes de la maison passent d'abord ; sinon la question part à l'IA locale du PC. */
    private fun traiter(phrase: String) {
        if (a.estCommande(phrase)) { a.traiterPhrase(phrase); return }
        essaim.etat = Essaim.Etat.REFLEXION
        statutIa.text = "Je réfléchis…"
        thread {
            val base = a.passerelle.trouver()
            if (base == null) {
                a.ui.post {
                    essaim.etat = Essaim.Etat.REPOS
                    statutIa.text = "Le PC est éteint ou introuvable"
                    proposerReveil()
                }
                return@thread
            }
            val rep = IaPc.demander(base, phrase)
            a.ui.post {
                if (rep.erreur.isNotEmpty()) {
                    essaim.etat = Essaim.Etat.REPOS
                    statutIa.text = rep.erreur
                    return@post
                }
                reponseTxt.text = rep.texte
                reponseTxt.visibility = View.VISIBLE
                if (rep.recherche) {
                    essaim.etat = Essaim.Etat.RECHERCHE
                    statutIa.text = "Je cherche…"
                    a.ui.postDelayed({ lire(rep.texte) }, 1500)
                } else lire(rep.texte)
            }
        }
    }

    private fun lire(texte: String) {
        essaim.etat = Essaim.Etat.REPONSE
        statutIa.text = "Je réponds… (touche pour couper)"
        a.voix.parler(texte, { essaim.pulser() }, {
            essaim.etat = Essaim.Etat.REPOS
            statutIa.text = "Question ou commande"
        })
    }

    /** Le PC est éteint : proposition de le réveiller. */
    private fun proposerReveil() {
        val pc = dernierPcs.firstOrNull { Passerelle.macs.containsKey(it.base) } ?: return
        val nom = Passerelle.etiquette(pc.nom).substringBefore(" (")
        val slot = if (pc.nom.uppercase(Locale.ROOT).startsWith("LAPTOP")) "rog" else "fixe"
        AlertDialog.Builder(a)
            .setTitle("Le PC est éteint")
            .setMessage("L'IA tourne sur le PC. Tu veux réveiller $nom ?")
            .setNegativeButton("Non", null)
            .setPositiveButton("Réveiller") { _, _ -> allumerPc(pc, nom, slot) }
            .afficher()
    }
}
