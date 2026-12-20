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
    const state = st.state || 'pre';
    return {
      id: league.id + ':' + (comp.id || ev.id),
      league: league.id, leagueName: league.name, sport: league.sport,
      home: nameOf(home), away: nameOf(away),
      hs: league.sport === 'tennis' ? sets(home) : (home.score ?? ''),
      as: league.sport === 'tennis' ? sets(away) : (away.score ?? ''),
      state,
      detail: state === 'pre' ? hm(comp.date || ev.date) : (st.shortDetail || st.detail || ''),
      date: comp.date || ev.date
    };
  }

  async function load(leagueId, date) {
    const l = byId[leagueId];
    const url = `https://site.api.espn.com/apis/site/v2/sports/${l.sport}/${l.id}/scoreboard` + (date ? `?dates=${date}` : '');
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
    if (l.sport === 'tennis') {
      const today = dayKey(Date.now());
      return out.filter(m => m.state === 'in' || dayKey(m.date) === today);
    }
    return out;
  }

  // Matchs suivis (enregistrés sur la tablette)
  function followed() { try { return JSON.parse(A.get('follow') || '{}'); } catch (e) { return {}; } }
  function setFollowed(f) { A.set('follow', JSON.stringify(f)); }

  return {LEAGUES, byId, load, followed, setFollowed};
})();
