(async () => {
  try {
    const j = async u => {
      const r = await fetch(u, { credentials: 'include', headers: { accept: 'application/json' } });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return r.json();
    };
    const orgs = await j('/api/organizations');
    const org = orgs.find(o => (o.capabilities || []).includes('chat')) || orgs[0];
    const u = await j('/api/organizations/' + org.uuid + '/usage');
    const f = u.five_hour, w = u.seven_day;
    CSBridge.onUsage(JSON.stringify({
      fp: f && typeof f.utilization === 'number' ? f.utilization : -1,
      fr: f && f.resets_at ? Date.parse(f.resets_at) : 0,
      wp: w && typeof w.utilization === 'number' ? w.utilization : -1,
      wr: w && w.resets_at ? Date.parse(w.resets_at) : 0
    }));
  } catch (e) {
    CSBridge.onUsageError(String((e && e.message) || e));
  }
})();
