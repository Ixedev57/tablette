// Scores en direct : flux public d'ESPN (sans clé). Utilisé par l'onglet Scores et par la colonne du lecteur.
window.Scores = (function () {
  const A = window.Android;
  const LEAGUES = [
    {id: 'fra.1', sport: 'soccer', name: 'Ligue 1', group: 'Foot'},
    {id: 'uefa.champions', sport: 'soccer', name: 'Ligue des champions', group: 'Foot'},
    {id: 'uefa.europa', sport: 'soccer', name: 'Ligue Europa', group: 'Foot'},
    {id: 'eng.1', sport: 'soccer', name: 'Premier League', group: 'Foot'},
    {id: 'esp.1', sport: 'soccer', name: 'Liga', group: 'Foot'},
    {id: 'ita.1', sport: 'soccer', name: 'Serie A', group: 'Foot'},
    {id: 'ger.1', sport: 'soccer', name: 'Bundesliga', group: 'Foot'},
    {id: 'nba', sport: 'basketball', name: 'NBA', group: 'Basket'},
    {id: 'atp', sport: 'tennis', name: 'ATP', group: 'Tennis'},
    {id: 'wta', sport: 'tennis', name: 'WTA', group: 'Tennis'},
    {id: 'nhl', sport: 'hockey', name: 'NHL', group: 'Hockey'}
  ];
  const byId = Object.fromEntries(LEAGUES.map(l => [l.id, l]));

  let n = 0;
  function get(url) {
    return new Promise((ok, ko) => {
      const cb = '__sc' + (++n);
      window[cb] = t => { delete window[cb]; t.startsWith('ERR:') ? ko(new Error(t.slice(4))) : ok(t); };
      A.httpGet(url, cb);
    });
  }

  const hm = d => { const x = new Date(d); return isNaN(x) ? '' : x.toLocaleTimeString('fr-FR', {hour: '2-digit', minute: '2-digit'}); };
  const dayKey = d => { const x = new Date(d); return x.getFullYear() + String(x.getMonth() + 1).padStart(2, '0') + String(x.getDate()).padStart(2, '0'); };

  function nameOf(c) {
    return (c.team && (c.team.shortDisplayName || c.team.displayName)) ||
      (c.athlete && (c.athlete.shortName || c.athlete.displayName)) ||
      (c.roster && c.roster.displayName) || '?';
  }

  // Transforme une rencontre ESPN en ligne simple
  function match(league, comp, ev) {
    const st = (comp.status || ev.status || {}).type || {};
    const cs = comp.competitors || [];
    let home = cs.find(c => c.homeAway === 'home') || cs[0] || {};
    let away = cs.find(c => c.homeAway === 'away') || cs[1] || {};
    if (league.sport === 'tennis') { home = cs[0] || {}; away = cs[1] || {}; }
    const sets = c => (c.linescores || []).map(l => l.value != null ? Math.round(l.value) : '').join(' ');
    const idOf = c => String((c.team && c.team.id) || (c.athlete && c.athlete.id) || c.id || '');
    const logoOf = c => (c.team && (c.team.logo || (c.team.logos && c.team.logos[0] && c.team.logos[0].href))) || (c.athlete && c.athlete.flag && c.athlete.flag.href) || '';
    const state = st.state || 'pre';
    return {
      id: league.id + ':' + (comp.id || ev.id),
      league: league.id, leagueName: league.name, sport: league.sport,
      home: nameOf(home), away: nameOf(away),
      hid: idOf(home), aid: idOf(away), hlogo: logoOf(home), alogo: logoOf(away),
      hs: league.sport === 'tennis' ? sets(home) : (home.score ?? ''),
      as: league.sport === 'tennis' ? sets(away) : (away.score ?? ''),
      state,
      detail: state === 'pre' ? hm(comp.date || ev.date) : (st.shortDetail || st.detail || ''),
      date: comp.date || ev.date
    };
  }

  async function load(leagueId, date, allDays) {
    const l = byId[leagueId];
    const url = `https://site.api.espn.com/apis/site/v2/sports/${l.sport}/${l.id}/scoreboard?limit=500` + (date ? `&dates=${date}` : '');
    const j = JSON.parse(await get(url));
    const out = [];
    for (const ev of (j.events || [])) {
      if (ev.groupings) {
        for (const g of ev.groupings) for (const c of (g.competitions || [])) out.push(match(l, c, ev));
      } else {
        for (const c of (ev.competitions || [])) out.push(match(l, c, ev));
      }
    }
    // Tennis : on ne garde que les matchs du jour (le flux couvre tout le tournoi)
    if (l.sport === 'tennis' && !allDays) {
      const today = dayKey(Date.now());
      return out.filter(m => m.state === 'in' || dayKey(m.date) === today);
    }
    return out;
  }

  // Matchs suivis (enregistrés sur la tablette)
  function followed() { try { return JSON.parse(A.get('follow') || '{}'); } catch (e) { return {}; } }
  function setFollowed(f) { A.set('follow', JSON.stringify(f)); }

  // ----- Équipes et joueurs suivis -----
  function myTeams() { try { return JSON.parse(A.get('teams') || '[]'); } catch (e) { return []; } }
  function setMyTeams(t) { A.set('teams', JSON.stringify(t)); }

  // Liste des équipes (ou des joueurs classés pour le tennis) d'une compétition
  async function teams(leagueId) {
    const l = byId[leagueId];
    if (l.sport === 'tennis') {
      const j = JSON.parse(await get(`https://site.api.espn.com/apis/site/v2/sports/tennis/${l.id}/rankings`));
      const r = (j.rankings && j.rankings[0] && j.rankings[0].ranks) || [];
      return r.map(x => {
        const a = x.athlete || {};
        return {id: String(a.id || ''), name: a.displayName || a.shortName || '?', logo: (a.flag && a.flag.href) || (a.headshot && a.headshot.href) || '', sub: 'N° ' + (x.current || '')};
      }).filter(t => t.id);
    }
    const j = JSON.parse(await get(`https://site.api.espn.com/apis/site/v2/sports/${l.sport}/${l.id}/teams`));
    const list = (((j.sports || [])[0] || {}).leagues || [])[0];
    return ((list && list.teams) || []).map(x => {
      const t = x.team || {};
      return {id: String(t.id || ''), name: t.displayName || t.shortDisplayName || '?', logo: (t.logos && t.logos[0] && t.logos[0].href) || '', sub: ''};
    }).filter(t => t.id).sort((a, b) => a.name.localeCompare(b.name, 'fr'));
  }

  // Matchs des équipes et joueurs suivis : en direct, à venir sur 5 jours, terminés aujourd'hui.
  // Si une équipe n'a rien dans les 5 jours (trêve…), on montre quand même son prochain match (jusqu'à 45 jours).
  // Foot : une équipe choisie dans son championnat est aussi suivie en Ligue des champions et Ligue Europa.
  const farCache = {};  // recherches lointaines (prochain match pendant une trêve), refaites toutes les 6 h
  async function forMyTeams() {
    const mine = myTeams();
    if (!mine.length) return [];
    const now = new Date();
    // On part d'hier : les matchs américains (NBA, NHL) de la nuit sont datés de la veille aux États-Unis
    const near = dayKey(Date.now() - 86400e3) + '-' + dayKey(Date.now() + 5 * 86400e3);
    const far = dayKey(Date.now() - 86400e3) + '-' + dayKey(Date.now() + 45 * 86400e3);
    const key = (sport, id) => sport + ':' + id;
    const sportOf = t => (byId[t.league] || {}).sport;
    const want = new Set(mine.map(t => key(sportOf(t), t.id)));
    const leagues = new Set(mine.map(t => t.league).filter(id => byId[id]));
    if (mine.some(t => sportOf(t) === 'soccer')) { leagues.add('uefa.champions'); leagues.add('uefa.europa'); }
    let fails = 0;
    const res = await Promise.all([...leagues].map(id =>
      load(id, byId[id].sport === 'tennis' ? '' : near, true).catch(() => { fails++; return []; })));
    if (fails && fails === leagues.size) throw new Error('scores indisponibles');
    const mineOnly = list => list.filter(m => want.has(key(m.sport, m.hid)) || want.has(key(m.sport, m.aid)));
    const today = dayKey(now), limit = Date.now() + 5 * 86400e3;
    const seen = new Set();
    const uniq = mineOnly(res.flat()).filter(m => !seen.has(m.id) && seen.add(m.id))
      .sort((a, b) => new Date(a.date) - new Date(b.date));
    // Terminé : gardé s'il s'est fini il y a moins de 12 h
    const out = uniq.filter(m => m.state === 'in' ||
      (m.state === 'post' && (dayKey(m.date) === today || Date.now() - new Date(m.date).getTime() < 12 * 3600e3)) ||
      (m.state === 'pre' && new Date(m.date).getTime() <= limit));
    // Équipes sans match proche : leur prochain match, cherché plus loin
    const covered = new Set();
    out.forEach(m => { covered.add(key(m.sport, m.hid)); covered.add(key(m.sport, m.aid)); });
    const missing = mine.filter(t => !covered.has(key(sportOf(t), t.id)) && sportOf(t) !== 'tennis');
    if (missing.length) {
      const farLeagues = new Set(missing.map(t => t.league));
      if (missing.some(t => sportOf(t) === 'soccer')) { farLeagues.add('uefa.champions'); farLeagues.add('uefa.europa'); }
      const farRes = await Promise.all([...farLeagues].map(async id => {
        const c = farCache[id];
        if (c && Date.now() - c.t < 6 * 3600e3) return c.list;
        const list = mineOnly(await load(id, far, true).catch(() => []));
        farCache[id] = {t: Date.now(), list};
        return list;
      }));
      const later = farRes.flat().filter(m => m.state === 'pre' && new Date(m.date).getTime() > Date.now())
        .sort((a, b) => new Date(a.date) - new Date(b.date));
      for (const t of missing) {
        const k = key(sportOf(t), t.id);
        if (covered.has(k)) continue;
        const next = later.find(m => key(m.sport, m.hid) === k || key(m.sport, m.aid) === k);
        if (next && !out.some(m => m.id === next.id)) { out.push(next); covered.add(key(next.sport, next.hid)); covered.add(key(next.sport, next.aid)); }
      }
    }
    const order = {in: 0, pre: 1, post: 2};
    return out.sort((a, b) => (order[a.state] - order[b.state]) || (new Date(a.date) - new Date(b.date)));
  }

  // « 21:00 », « Demain 21:00 », « ven. 20:45 »
  function when(d) {
    const x = new Date(d); if (isNaN(x)) return '';
    const t = hm(d), k = dayKey(x), now = new Date();
    if (k === dayKey(now)) return t;
    if (k === dayKey(Date.now() + 86400e3)) return 'Demain ' + t;
    return x.toLocaleDateString('fr-FR', {weekday: 'short'}) + ' ' + t;
  }

  return {LEAGUES, byId, load, followed, setFollowed, myTeams, setMyTeams, teams, forMyTeams, when};
})();
