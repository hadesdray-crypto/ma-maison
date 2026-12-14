// Passerelle Ma Maison : petit serveur local (réseau de la maison uniquement)
// qui donne à l'appli l'accès aux vidéos, photos et musiques du PC.
// Rien ne sort de la maison. Réglages : reglages.json à côté de ce fichier.
'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const { execFile } = require('child_process');
const crypto = require('crypto');

const VERSION = 5;
const PORT = 8790;
const DOSSIER = __dirname;
const FICHIER_REGLAGES = path.join(DOSSIER, 'reglages.json');
const JOURNAL = path.join(DOSSIER, 'journal.txt');

function ecrireJournal(t) {
  try {
    const ligne = new Date().toISOString() + ' ' + t + '\n';
    if (fs.existsSync(JOURNAL) && fs.statSync(JOURNAL).size > 500000) fs.writeFileSync(JOURNAL, '');
    fs.appendFileSync(JOURNAL, ligne);
  } catch (e) { /* rien */ }
}

const REGLAGES_DEFAUT = {
  videos: [
    { nom: 'Films 2022', chemin: 'D:\\filmes 2022' },
    { nom: 'Films 2023', chemin: 'D:\\filmes 2023' },
    { nom: 'Vidéos', chemin: path.join(os.homedir(), 'Videos') },
    { nom: 'Vidéos D', chemin: 'D:\\video' },
    { nom: 'Créations', chemin: 'D:\\Partage\\Creations' }
  ],
  photos: [
    { nom: 'Photos', chemin: 'D:\\photos' },
    { nom: 'Images', chemin: path.join(os.homedir(), 'Pictures') },
    { nom: 'Créations', chemin: 'D:\\Partage\\Creations' }
  ],
  musique: [
    { nom: 'Musique', chemin: 'D:\\musique' },
    { nom: 'Mes musiques', chemin: path.join(os.homedir(), 'Music', 'musiques') },
    { nom: 'Chansons', chemin: 'D:\\Partage\\chansons' }
  ],
  moteur: { adresse: '', jeton: '' },
  // IA locale du PC (Ollama) : modèle vide = le premier modèle installé
  ia: {
    modele: '',
    systeme: 'Tu es l\'assistant vocal de la maison. Réponds toujours en français, en phrases courtes et simples, sans mise en forme (pas de listes, pas de symboles), car ta réponse est lue à voix haute.',
    recherche_web: false
  }
};

function reglages() {
  try {
    return Object.assign({}, REGLAGES_DEFAUT, JSON.parse(fs.readFileSync(FICHIER_REGLAGES, 'utf8').replace(/^\uFEFF/, '')));
  } catch (e) {
    try { fs.writeFileSync(FICHIER_REGLAGES, JSON.stringify(REGLAGES_DEFAUT, null, 2)); } catch (e2) { /* rien */ }
    return REGLAGES_DEFAUT;
  }
}

const EXT = {
  videos: ['.mp4', '.mkv', '.webm', '.mov', '.m4v', '.avi', '.ts', '.3gp', '.wmv', '.flv', '.mpg', '.mpeg'],
  photos: ['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.heic'],
  musique: ['.mp3', '.m4a', '.aac', '.ogg', '.opus', '.flac', '.wav', '.wma']
};
const TYPES = {
  '.mp4': 'video/mp4', '.m4v': 'video/mp4', '.mkv': 'video/x-matroska', '.webm': 'video/webm', '.mov': 'video/quicktime',
  '.avi': 'video/x-msvideo', '.ts': 'video/mp2t', '.3gp': 'video/3gpp', '.wmv': 'video/x-ms-wmv', '.flv': 'video/x-flv',
  '.mpg': 'video/mpeg', '.mpeg': 'video/mpeg',
  '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.webp': 'image/webp', '.gif': 'image/gif', '.bmp': 'image/bmp', '.heic': 'image/heic',
  '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.aac': 'audio/aac', '.ogg': 'audio/ogg', '.opus': 'audio/ogg', '.flac': 'audio/flac', '.wav': 'audio/wav', '.wma': 'audio/x-ms-wma'
};

function adresseLocale(ip) {
  ip = (ip || '').replace(/^::ffff:/, '');
  if (ip === '127.0.0.1' || ip === '::1') return true;
  if (/^192\.168\./.test(ip) || /^10\./.test(ip) || /^169\.254\./.test(ip)) return true;
  const m = /^172\.(\d+)\./.exec(ip);
  return !!(m && +m[1] >= 16 && +m[1] <= 31);
}

// ---------- disques du PC ----------
// Le disque de Windows (C:) n'est jamais ouvert en entier : seuls ses dossiers de médias réglés le sont.
const SYSTEME = (process.env.SystemDrive || 'C:').toUpperCase();
const CACHES = ['system volume information', 'recovery', 'config.msi', 'windowsapps', 'wpsystem', 'program files',
  'program files (x86)', 'programdata', 'msocache', 'msdownld.tmp', 'windows', 'boot', 'perflogs'];
let disquesVus = [];

function lettreDe(chemin) {
  const m = /^([a-zA-Z]):/.exec(chemin || '');
  return m ? m[1].toUpperCase() + ':' : '';
}

// Disques présents (Windows) : lettre, nom, taille
function lireDisquesWindows() {
  return new Promise(ok => {
    if (process.platform !== 'win32') return ok(null);
    const cmd = 'Get-CimInstance Win32_LogicalDisk | ForEach-Object { $_.DeviceID + "|" + $_.VolumeName + "|" + $_.DriveType + "|" + $_.Size }';
    execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', cmd], { timeout: 10000, windowsHide: true }, (err, sortie) => {
      if (err) return ok(null);
      const l = [];
      for (const ligne of String(sortie).split(/\r?\n/)) {
        const [lettre, nom, genre, taille] = ligne.trim().split('|');
        if (!/^[A-Z]:$/.test(lettre || '')) continue;
        if (genre !== '2' && genre !== '3') continue; // 2 = disque amovible, 3 = disque interne ou externe
        l.push({ lettre, nom: (nom || '').trim(), taille: Number(taille) || 0 });
      }
      ok(l);
    });
  });
}

function nomDisque(d) {
  const go = d.taille ? Math.round(d.taille / 1e9) : 0;
  const t = go >= 1000 ? (Math.round(go / 100) / 10) + ' To' : go > 0 ? go + ' Go' : '';
  return [d.nom, t].filter(Boolean).join(' · ');
}

// Les disques déjà vus restent connus même débranchés (gardés dans reglages.json)
async function disques() {
  const presents = await lireDisquesWindows();
  let r;
  try { r = JSON.parse(fs.readFileSync(FICHIER_REGLAGES, 'utf8').replace(/^\uFEFF/, '')); } catch (e) { r = null; }
  const connus = (r && Array.isArray(r.disques_connus)) ? r.disques_connus : [];
  let change = false;
  if (presents) {
    for (const d of presents) {
      const nom = nomDisque(d);
      const k = connus.find(x => x.lettre === d.lettre);
      if (!k) { connus.push({ lettre: d.lettre, nom }); change = true; }
      else if (nom && k.nom !== nom) { k.nom = nom; change = true; }
    }
    // Les autres réglages du fichier sont conservés tels quels
    if (change && r) {
      r.disques_connus = connus;
      try { fs.writeFileSync(FICHIER_REGLAGES, JSON.stringify(r, null, 2)); } catch (e) { /* rien */ }
    }
  }
  disquesVus = connus.map(k => ({
    lettre: k.lettre,
    nom: k.nom || '',
    present: presents ? presents.some(d => d.lettre === k.lettre) : null
  }));
  return disquesVus;
}

// État d'un dossier, sans jamais bloquer le serveur (un disque en veille peut mettre plusieurs secondes à répondre)
function etat(chemin, ms) {
  return new Promise(ok => {
    let fini = false;
    const t = setTimeout(() => { if (!fini) { fini = true; ok('veille'); } }, ms);
    fs.stat(chemin, (e, st) => {
      if (fini) return;
      fini = true;
      clearTimeout(t);
      if (!e) return ok(st.isDirectory() ? 'ok' : 'absent');
      ok(e.code === 'ENOENT' || e.code === 'ENOTDIR' ? 'absent' : (e.code === 'EACCES' || e.code === 'EPERM') ? 'refuse' : 'illisible');
    });
  });
}

const RAISONS = {
  absent: 'Introuvable : disque débranché, ou dossier déplacé',
  veille: 'Le disque ne répond pas (en veille ?) : réessaie dans quelques secondes',
  refuse: 'Accès refusé par Windows',
  illisible: 'Disque illisible'
};

async function racines(res, type) {
  const r = reglages();
  const liste = await disques();
  const lst = [];
  const verifs = (r[type] || []).map(d => etat(d.chemin, 15000).then(e => ({ d, e })));
  for (const { d, e } of await Promise.all(verifs)) {
    const l = lettreDe(d.chemin);
    const k = liste.find(x => x.lettre === l);
    let raison = e === 'ok' ? '' : RAISONS[e];
    if (e === 'absent' && k && k.present === false) raison = 'Disque ' + l + ' débranché ou éteint';
    lst.push({ nom: d.nom, chemin: d.chemin, connecte: e === 'ok', raison, disque: l, nomDisque: k ? k.nom : '' });
  }
  // Chaque disque (sauf celui de Windows) peut aussi s'ouvrir en entier
  const entiers = liste.filter(k => k.lettre !== SYSTEME).map(k => etat(k.lettre + '\\', 15000).then(e => ({ k, e })));
  for (const { k, e } of await Promise.all(entiers)) {
    lst.push({
      nom: 'Tout le disque ' + k.lettre, chemin: k.lettre + '\\', connecte: e === 'ok',
      raison: e === 'ok' ? '' : (e === 'absent' ? 'Disque ' + k.lettre + ' débranché ou éteint' : RAISONS[e]),
      disque: k.lettre, nomDisque: k.nom, entier: true
    });
  }
  json(res, 200, { racines: lst, version: VERSION });
}

// Le chemin demandé doit être dans un des dossiers autorisés, ou sur un disque connu autre que celui de Windows
function autorise(chemin) {
  const r = reglages();
  const p = path.resolve(chemin).toLowerCase();
  const l = lettreDe(chemin);
  if (l && l !== SYSTEME && disquesVus.some(k => k.lettre === l)) return true;
  for (const t of ['videos', 'photos', 'musique']) {
    for (const d of r[t] || []) {
      const base = path.resolve(d.chemin).toLowerCase();
      if (p === base || p.startsWith(base + path.sep)) return true;
    }
  }
  return false;
}

function json(res, code, obj) {
  const corps = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': corps.length, 'Cache-Control': 'no-store' });
  res.end(corps);
}

function liste(res, chemin, type) {
  if (!autorise(chemin)) return json(res, 403, { erreur: 'Dossier non autorisé' });
  fs.readdir(chemin, { withFileTypes: true }, (err, items) => {
    if (err) return json(res, 404, { erreur: 'Dossier introuvable' });
    const exts = EXT[type] || [].concat(EXT.videos, EXT.photos, EXT.musique);
    const dossiers = [];
    const fichiers = [];
    for (const it of items) {
      if (it.name.startsWith('.') || it.name.startsWith('$')) continue;
      if (CACHES.includes(it.name.toLowerCase())) continue;
      const complet = path.join(chemin, it.name);
      if (it.isDirectory()) dossiers.push({ nom: it.name, chemin: complet });
      else if (exts.includes(path.extname(it.name).toLowerCase())) {
        let taille = 0;
        try { taille = fs.statSync(complet).size; } catch (e) { /* rien */ }
        fichiers.push({ nom: it.name, chemin: complet, taille });
      }
    }
    const tri = (a, b) => a.nom.localeCompare(b.nom, 'fr', { numeric: true, sensitivity: 'base' });
    dossiers.sort(tri);
    fichiers.sort(tri);
    json(res, 200, { dossiers, fichiers });
  });
}

function fichier(req, res, chemin) {
  if (!autorise(chemin)) { res.writeHead(403); return res.end(); }
  fs.stat(chemin, (err, st) => {
    if (err || !st.isFile()) { res.writeHead(404); return res.end(); }
    const type = TYPES[path.extname(chemin).toLowerCase()] || 'application/octet-stream';
    // Fichier vide : on répond tout de suite (sinon la lecture plantait tout le serveur)
    if (st.size === 0) {
      res.writeHead(200, { 'Content-Type': type, 'Content-Length': 0 });
      return res.end();
    }
    const plage = req.headers.range;
    let debut = 0;
    let fin = st.size - 1;
    let code = 200;
    if (plage) {
      const m = /bytes=(\d*)-(\d*)/.exec(plage);
      if (m) {
        if (m[1] !== '') debut = parseInt(m[1], 10);
        if (m[2] !== '') fin = Math.min(parseInt(m[2], 10), st.size - 1);
        if (m[1] === '' && m[2] !== '') { debut = Math.max(0, st.size - parseInt(m[2], 10)); fin = st.size - 1; }
        if (debut > fin || debut >= st.size) {
          res.writeHead(416, { 'Content-Range': 'bytes */' + st.size });
          return res.end();
        }
        code = 206;
      }
    }
    const entetes = { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Length': fin - debut + 1 };
    if (code === 206) entetes['Content-Range'] = 'bytes ' + debut + '-' + fin + '/' + st.size;
    res.writeHead(code, entetes);
    if (req.method === 'HEAD') return res.end();
    const flux = fs.createReadStream(chemin, { start: debut, end: fin, highWaterMark: 256 * 1024 });
    flux.on('error', () => res.destroy());
    res.on('close', () => flux.destroy());
    flux.pipe(res);
  });
}

// ---------- transfert d'un disque à l'autre (copie, vérification, puis effacement si l'utilisateur dit oui) ----------
const transferts = new Map();

function estRacine(chemin) {
  const p = path.resolve(chemin);
  return path.parse(p).root.toLowerCase() === p.toLowerCase();
}
function dedans(enfant, parent) {
  const e = path.resolve(enfant).toLowerCase();
  const p = path.resolve(parent).toLowerCase();
  return e === p || e.startsWith(p.endsWith(path.sep) ? p : p + path.sep);
}
// Nom libre à destination : jamais d'écrasement, on ajoute « (2) », « (3) »…
function nomLibre(dossier, nom) {
  if (!fs.existsSync(path.join(dossier, nom))) return nom;
  const ext = path.extname(nom);
  const base = ext ? nom.slice(0, -ext.length) : nom;
  for (let i = 2; i < 10000; i++) {
    const n = base + ' (' + i + ')' + ext;
    if (!fs.existsSync(path.join(dossier, n))) return n;
  }
  throw new Error('Trop de fichiers du même nom à destination');
}
function listerFichiers(dossier, base, sortie) {
  for (const it of fs.readdirSync(dossier, { withFileTypes: true })) {
    const c = path.join(dossier, it.name);
    if (it.isDirectory()) listerFichiers(c, base, sortie);
    else if (it.isFile()) sortie.push({ source: c, rel: path.relative(base, c), taille: fs.statSync(c).size });
  }
}
function copierEtHacher(src, dst, t) {
  return new Promise((ok, ko) => {
    const h = crypto.createHash('sha256');
    const entree = fs.createReadStream(src, { highWaterMark: 1024 * 1024 });
    const sortie = fs.createWriteStream(dst, { flags: 'wx' });
    let fini = false;
    const fin = e => { if (fini) return; fini = true; entree.destroy(); sortie.destroy(); e ? ko(e) : ok(h.digest('hex')); };
    entree.on('data', b => { h.update(b); t.copie += b.length; });
    entree.on('error', fin);
    sortie.on('error', fin);
    sortie.on('close', () => fin(null));
    entree.pipe(sortie);
  });
}
function hacher(chemin) {
  return new Promise((ok, ko) => {
    const h = crypto.createHash('sha256');
    const f = fs.createReadStream(chemin, { highWaterMark: 1024 * 1024 });
    f.on('data', b => h.update(b));
    f.on('error', ko);
    f.on('end', () => ok(h.digest('hex')));
  });
}
function retirerCopies(t) {
  for (const f of t.faits) { try { fs.unlinkSync(f.copie); } catch (e) { /* rien */ } }
  for (const d of t.dossiersCrees.slice().reverse()) { try { fs.rmdirSync(d); } catch (e) { /* pas vide : on laisse */ } }
}
async function lancerTransfert(t) {
  try {
    const fichiers = [];
    if (t.estDossier) listerFichiers(t.source, t.source, fichiers);
    else fichiers.push({ source: t.source, rel: '', taille: fs.statSync(t.source).size });
    t.total = fichiers.reduce((a, f) => a + f.taille, 0);
    const nom = nomLibre(t.dest, path.basename(t.source));
    t.cible = path.join(t.dest, nom);
    if (t.estDossier) { fs.mkdirSync(t.cible); t.dossiersCrees.push(t.cible); }
    t.faits = [];
    for (const f of fichiers) {
      t.fichier = path.basename(f.source);
      const dst = t.estDossier ? path.join(t.cible, f.rel) : t.cible;
      const dossier = path.dirname(dst);
      // sous-dossiers à recréer (du plus haut au plus bas)
      const aCreer = [];
      for (let d = dossier; !fs.existsSync(d); d = path.dirname(d)) aCreer.unshift(d);
      for (const d of aCreer) { fs.mkdirSync(d); t.dossiersCrees.push(d); }
      const empreinte = await copierEtHacher(f.source, dst, t);
      t.faits.push({ source: f.source, copie: dst, taille: f.taille, empreinte });
    }
    t.etat = 'verification';
    t.verifies = 0;
    for (const f of t.faits) {
      t.fichier = path.basename(f.source);
      let st;
      try { st = fs.statSync(f.copie); } catch (e) { throw new Error('La copie de « ' + path.basename(f.source) + ' » est introuvable après la copie'); }
      if (st.size !== f.taille) throw new Error('La taille de « ' + path.basename(f.source) + ' » est différente après la copie (' + st.size + ' au lieu de ' + f.taille + ' octets)');
      const e2 = await hacher(f.copie);
      if (e2 !== f.empreinte) throw new Error('La copie de « ' + path.basename(f.source) + ' » est abîmée : l\'empreinte SHA-256 ne correspond pas à l\'original');
      t.verifies++;
    }
    t.etat = 'verifie';
    t.fichier = '';
    ecrireJournal('transfert ' + t.id + ' vérifié : ' + t.faits.length + ' fichier(s), ' + t.total + ' octets');
  } catch (e) {
    t.etat = 'echec';
    t.erreur = 'Rien n\'a été effacé. ' + (e && e.code === 'ENOSPC' ? 'Pas assez de place sur le disque de destination.' : (e && e.message) || 'Erreur inconnue');
    retirerCopies(t);
    ecrireJournal('transfert ' + t.id + ' échec : ' + (e && e.message));
  }
}

function transfert(res, source, dest) {
  if (!source || !dest) return json(res, 400, { erreur: 'Source ou destination manquante' });
  source = path.resolve(source);
  dest = path.resolve(dest);
  if (!autorise(source) || !autorise(dest)) return json(res, 403, { erreur: 'Dossier non autorisé' });
  if (estRacine(source)) return json(res, 403, { erreur: 'Un disque entier ne peut pas être déplacé' });
  if (lettreDe(dest) === SYSTEME && estRacine(dest)) return json(res, 403, { erreur: 'Le disque de Windows ne peut pas servir de destination' });
  if (dedans(dest, source)) return json(res, 400, { erreur: 'La destination ne peut pas être dans l\'élément à transférer' });
  if (path.dirname(source).toLowerCase() === dest.toLowerCase()) return json(res, 400, { erreur: 'La destination est déjà le dossier de l\'élément' });
  let st, sd;
  try { st = fs.statSync(source); } catch (e) { return json(res, 404, { erreur: 'Élément introuvable' }); }
  try { sd = fs.statSync(dest); } catch (e) { return json(res, 404, { erreur: 'Destination introuvable' }); }
  if (!sd.isDirectory()) return json(res, 400, { erreur: 'La destination n\'est pas un dossier' });
  if (!st.isFile() && !st.isDirectory()) return json(res, 400, { erreur: 'Élément non pris en charge' });
  for (const t of transferts.values()) {
    if (t.etat === 'copie' || t.etat === 'verification') return json(res, 409, { erreur: 'Un transfert est déjà en cours : attends qu\'il soit fini' });
  }
  const id = crypto.randomBytes(6).toString('hex');
  const t = { id, source, dest, estDossier: st.isDirectory(), etat: 'copie', copie: 0, total: 0, fichier: '', erreur: '', faits: [], dossiersCrees: [], cible: '' };
  transferts.set(id, t);
  // on ne garde que les 20 dernières tâches
  if (transferts.size > 20) transferts.delete(transferts.keys().next().value);
  ecrireJournal('transfert ' + id + ' : ' + source + ' -> ' + dest);
  setImmediate(() => lancerTransfert(t));
  json(res, 200, { id });
}

function transfertEtat(res, id) {
  const t = transferts.get(id || '');
  if (!t) return json(res, 404, { erreur: 'Transfert inconnu (la passerelle a peut-être redémarré)' });
  json(res, 200, { etat: t.etat, copie: t.copie, total: t.total, fichier: t.fichier, erreur: t.erreur, nom: path.basename(t.source), cible: t.cible });
}

function transfertEffacer(res, id) {
  const t = transferts.get(id || '');
  if (!t) return json(res, 404, { erreur: 'Transfert inconnu' });
  if (t.etat !== 'verifie') return json(res, 409, { erreur: 'Rien n\'est effacé : le transfert n\'est pas vérifié' });
  const rates = [];
  for (const f of t.faits) {
    try { fs.unlinkSync(f.source); } catch (e) { rates.push(path.basename(f.source)); }
  }
  if (t.estDossier) {
    const nettoyer = d => {
      for (const it of fs.readdirSync(d, { withFileTypes: true })) if (it.isDirectory()) nettoyer(path.join(d, it.name));
      try { fs.rmdirSync(d); } catch (e) { /* pas vide : on laisse */ }
    };
    try { nettoyer(t.source); } catch (e) { /* rien */ }
  }
  if (rates.length) {
    t.erreur = 'Certains originaux n\'ont pas pu être effacés : ' + rates.slice(0, 5).join(', ');
    ecrireJournal('transfert ' + t.id + ' effacement partiel : ' + t.erreur);
    return json(res, 500, { erreur: t.erreur });
  }
  t.etat = 'efface';
  ecrireJournal('transfert ' + t.id + ' : originaux effacés');
  json(res, 200, { etat: 'efface' });
}

// ---------- adresse matérielle (MAC) : sert à réveiller ce PC à distance ----------
const VIRTUELLES = /virtual|vmware|vbox|hyper-v|vethernet|loopback|bluetooth|tailscale|zerotier|docker|wsl|tunnel|pseudo|vpn/i;
function adressesMac() {
  const r = [];
  const ifs = os.networkInterfaces();
  for (const nom of Object.keys(ifs)) {
    if (VIRTUELLES.test(nom)) continue;
    for (const a of ifs[nom]) {
      if (a.internal || a.family !== 'IPv4' || !a.mac || a.mac === '00:00:00:00:00:00') continue;
      if (!adresseLocale(a.address) || /^169\.254\./.test(a.address)) continue;
      if (!r.includes(a.mac.toUpperCase())) r.push(a.mac.toUpperCase());
    }
  }
  return r;
}

// ---------- extinction à distance (l'appli demande toujours une confirmation) ----------
function eteindre(res) {
  ecrireJournal('extinction demandée');
  if (process.env.PASSERELLE_FAUX) return json(res, 200, { ok: true, simule: true });
  const [cmd, args] = process.platform === 'win32' ? ['shutdown.exe', ['/s', '/t', '0']] : ['shutdown', ['-h', 'now']];
  execFile(cmd, args, { windowsHide: true }, err => {
    if (err) { ecrireJournal('extinction impossible : ' + err.message); return json(res, 500, { erreur: 'Windows a refusé d\'éteindre le PC' }); }
    json(res, 200, { ok: true });
  });
}

// ---------- IA locale (Ollama sur ce PC) : l'appli pose une question, la réponse est lue à voix haute sur le téléphone ----------
function ollama(chemin, corps) {
  return new Promise((ok, ko) => {
    const donnees = corps ? Buffer.from(JSON.stringify(corps), 'utf8') : null;
    const r = http.request({
      host: process.env.OLLAMA_HOTE || '127.0.0.1', port: Number(process.env.OLLAMA_PORT || 11434), path: chemin,
      method: donnees ? 'POST' : 'GET',
      headers: donnees ? { 'Content-Type': 'application/json', 'Content-Length': donnees.length } : {}
    }, rep => {
      const morceaux = [];
      rep.on('data', b => morceaux.push(b));
      rep.on('end', () => {
        try { ok(JSON.parse(Buffer.concat(morceaux).toString('utf8'))); } catch (e) { ko(new Error('Réponse illisible d\'Ollama')); }
      });
    });
    r.setTimeout(180000, () => r.destroy(new Error('Ollama met trop de temps à répondre')));
    r.on('error', ko);
    if (donnees) r.write(donnees);
    r.end();
  });
}

// Recherche gratuite et sans clé (réponse courte de DuckDuckGo), seulement si ia.recherche_web est activé dans reglages.json
function rechercheWeb(question) {
  return new Promise(ok => {
    const r = require('https').get({ host: 'api.duckduckgo.com', path: '/?format=json&no_html=1&skip_disambig=1&q=' + encodeURIComponent(question), headers: { 'User-Agent': 'passerelle-maison' } }, rep => {
      const m = [];
      rep.on('data', b => m.push(b));
      rep.on('end', () => { try { const j = JSON.parse(Buffer.concat(m).toString('utf8')); ok((j.AbstractText || j.Answer || '').toString().trim()); } catch (e) { ok(''); } });
    });
    r.setTimeout(6000, () => { r.destroy(); ok(''); });
    r.on('error', () => ok(''));
  });
}

function lireCorps(req, max) {
  return new Promise((ok, ko) => {
    const m = [];
    let n = 0;
    req.on('data', b => { n += b.length; if (n > max) { ko(new Error('trop gros')); req.destroy(); } else m.push(b); });
    req.on('end', () => ok(Buffer.concat(m).toString('utf8')));
    req.on('error', ko);
  });
}

async function ia(req, res) {
  let question = '';
  try { question = String((JSON.parse(await lireCorps(req, 65536)) || {}).question || '').trim(); } catch (e) { return json(res, 400, { erreur: 'Question illisible' }); }
  if (!question) return json(res, 400, { erreur: 'Question vide' });
  const cfg = Object.assign({}, REGLAGES_DEFAUT.ia, reglages().ia || {});
  try {
    let modele = cfg.modele;
    if (!modele) {
      const t = await ollama('/api/tags');
      modele = t && t.models && t.models[0] && (t.models[0].name || t.models[0].model);
      if (!modele) return json(res, 404, { erreur: 'Ollama est lancé mais aucun modèle n\'est installé sur le PC' });
    }
    let recherche = false;
    let contexte = '';
    if (cfg.recherche_web) {
      const trouve = await rechercheWeb(question);
      if (trouve) { recherche = true; contexte = '\nInformation trouvée sur internet (à utiliser si elle est utile) : ' + trouve; }
    }
    const rep = await ollama('/api/chat', { model: modele, stream: false, messages: [{ role: 'system', content: cfg.systeme + contexte }, { role: 'user', content: question }] });
    const texte = rep && rep.message && rep.message.content ? String(rep.message.content).trim() : '';
    if (!texte) return json(res, 502, { erreur: 'L\'IA n\'a rien répondu' });
    ecrireJournal('ia (' + modele + ') : ' + question.slice(0, 80));
    json(res, 200, { ok: true, reponse: texte, modele, recherche });
  } catch (e) {
    ecrireJournal('ia : ' + e.message);
    json(res, 503, { erreur: 'L\'IA du PC ne répond pas (Ollama est-il lancé ?) : ' + e.message });
  }
}

const serveur = http.createServer((req, res) => {
  if (!adresseLocale(req.socket.remoteAddress)) { res.writeHead(403); return res.end(); }
  let u;
  try { u = new URL(req.url, 'http://local'); } catch (e) { res.writeHead(400); return res.end(); }
  const q = u.searchParams;
  try {
    switch (u.pathname) {
      case '/ping':
        return json(res, 200, { nom: 'passerelle-maison', version: VERSION, pc: os.hostname(), mac: adressesMac()[0] || '', macs: adressesMac() });
      case '/racines':
        return racines(res, q.get('type')).catch(e => {
          ecrireJournal('racines : ' + e.message);
          json(res, 500, { erreur: 'Erreur de la passerelle' });
        });
      case '/liste':
        return liste(res, q.get('chemin') || '', q.get('type') || '');
      case '/fichier':
        return fichier(req, res, q.get('chemin') || '');
      case '/transfert':
        return transfert(res, q.get('source') || '', q.get('dest') || '');
      case '/transfert/etat':
        return transfertEtat(res, q.get('id'));
      case '/transfert/effacer':
        return transfertEffacer(res, q.get('id'));
      case '/ia':
        if (req.method !== 'POST') { res.writeHead(405); return res.end(); }
        return ia(req, res);
      case '/eteindre':
        if (req.method !== 'POST') { res.writeHead(405); return res.end(); }
        return eteindre(res);
      case '/moteur':
        return json(res, 200, reglages().moteur || {});
      default:
        res.writeHead(404);
        return res.end();
    }
  } catch (e) {
    ecrireJournal('erreur ' + e.message);
    try { json(res, 500, { erreur: 'Erreur de la passerelle' }); } catch (e2) { /* rien */ }
  }
});

serveur.on('error', e => {
  ecrireJournal('arrêt : ' + e.message);
  process.exit(1);
});
serveur.listen(PORT, '0.0.0.0', () => ecrireJournal('passerelle démarrée sur le port ' + PORT));
reglages();
disques().catch(() => {});
