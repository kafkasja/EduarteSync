(() => {
  const REPO = 'kafkasja/EduarteSync';

  function formatBytes(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return '';
    const mb = bytes / (1024 * 1024);
    return mb >= 10 ? `${mb.toFixed(1)} MB` : `${mb.toFixed(2)} MB`;
  }

  function formatDate(iso) {
    if (!iso) return '';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '';
    return d.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
  }

  function checkDevice() {
    const ua = navigator.userAgent || '';
    const isAndroid = /Android/i.test(ua);
    const note = document.getElementById('non-android-note');
    if (note && !isAndroid) {
      note.hidden = false;
    }
  }

  function applyRelease(data) {
    if (!data || !data.tag) return;

    const verEl = document.getElementById('release-version');
    if (verEl) verEl.textContent = data.tag;

    const dateText = formatDate(data.published_at);
    const dateEl = document.getElementById('release-date');
    if (dateEl && dateText) dateEl.textContent = `Released ${dateText}`;

    const pageLink = document.getElementById('release-page-link');
    if (pageLink && data.html_url) pageLink.href = data.html_url;

    const apk = data.apk;
    if (!apk || !apk.url) return;

    const btn = document.getElementById('dl-android');
    if (btn) btn.href = apk.url;

    const meta = document.getElementById('meta-android');
    if (meta) {
      meta.textContent = '';
      const code = document.createElement('code');
      code.textContent = apk.name;
      meta.appendChild(code);
      const size = formatBytes(apk.size);
      if (size) meta.appendChild(document.createTextNode(` \u00b7 ${size}`));
    }
  }

  async function loadReleaseData() {
    let localTag = null;
    try {
      const res = await fetch('./release.json', { cache: 'no-cache' });
      if (res.ok) {
        const data = await res.json();
        localTag = data.tag || null;
        applyRelease(data);
      }
    } catch {
      // Static fallback link in index.html remains active.
    }

    try {
      const res = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
        headers: { Accept: 'application/vnd.github+json' },
      });
      if (!res.ok) return;
      const rel = await res.json();
      if (!rel || !rel.tag_name || rel.tag_name === localTag) return;
      const apk = (rel.assets || []).find((a) => /\.apk$/i.test(a.name));
      if (!apk) return;
      applyRelease({
        tag: rel.tag_name,
        published_at: rel.published_at,
        html_url: rel.html_url,
        apk: { name: apk.name, size: apk.size, url: apk.browser_download_url },
      });
    } catch {
      // Ignore rate limits or offline errors; release.json already populated the page.
    }
  }

  checkDevice();
  loadReleaseData();
})();
