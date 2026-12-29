(function () {
  'use strict';

  var REPO_API = 'https://api.github.com/repos/whr0115/March7thAssistant-Android/releases?per_page=10';
  var FALLBACK = {
    tag: 'v2027.3.0',
    version: '2027.3.0',
    note: "v2027.3.0 正式版（本地源码构建，使用固定发行签名密钥签署）。 SHA-256: 7e3b787032e5974ab4bfd08d44fcf1a5a17694ef4806408774500041c8e519d8 签名证书 SHA-256: D0BBD4FD3ABA7CE5AAD30E249331638A25BFDA09F01FA6158DA23C4AD3781DF9 包名: top.m7a | versionCode: 1 | ABI: arm64-v8a, x86_64",
    url: 'https://github.com/whr0115/March7thAssistant-Android/releases/download/v2027.3.0/March7thAssistant_android.apk',
    size: 166481297
  };

  function $(sel, root) { return (root || document).querySelector(sel); }
  function $$(sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); }
  function setText(sel, text) { $$(sel).forEach(function (el) { el.textContent = text; }); }
  function setHref(sel, href) { $$(sel).forEach(function (el) { el.setAttribute('href', href); }); }
  function mb(bytes) { return bytes ? (bytes / 1048576).toFixed(1) + ' MB' : ''; }
  function routeAttr(url, name, size) {
    return 'class="dl" data-route=\'' + escapeHtml(JSON.stringify({
      url: url, name: name || (url || '').split('/').pop(), size: Number(size) || 0
    })) + '\'';
  }
  function setDownloadRoutes(info) {
    $$('[data-download]').forEach(function (a) {
      a.classList.add('dl');
      a.setAttribute('data-route', JSON.stringify({
        url: info.url, name: info.name || (info.url || '').split('/').pop(), size: Number(info.size) || 0
      }));
    });
  }

  /* ---------- scroll UI ---------- */
  var header = $('[data-header]');
  var progress = $('[data-progress]');
  function onScroll() {
    var y = window.scrollY || 0;
    var h = document.documentElement.scrollHeight - window.innerHeight;
    if (progress) {
      progress.style.transform = 'scaleX(' + (h > 0 ? Math.min(1, y / h) : 0) + ')';
      progress.classList.toggle('is-on', y > 20);
    }
    if (header) header.classList.toggle('is-scrolled', y > 16);
  }
  window.addEventListener('scroll', onScroll, { passive: true });
  onScroll();

  /* ---------- entrance animation ---------- */
  var flies = $$('[data-fly]');
  if ('IntersectionObserver' in window) {
    var io = new IntersectionObserver(function (entries) {
      entries.forEach(function (e) {
        if (e.isIntersecting) {
          e.target.classList.add('is-in');
          io.unobserve(e.target);
        }
      });
    }, { threshold: 0.08, rootMargin: '0px 0px -40px 0px' });
    flies.forEach(function (el) { io.observe(el); });
  } else {
    flies.forEach(function (el) { el.classList.add('is-in'); });
  }
  document.documentElement.setAttribute('data-motion-init', '');

  /* ---------- mobile nav ---------- */
  var toggle = $('[data-menu-toggle]');
  var mobileNav = $('[data-mobile-nav]');
  function closeNav() {
    if (!toggle || !mobileNav) return;
    toggle.setAttribute('aria-expanded', 'false');
    mobileNav.classList.remove('is-open');
    mobileNav.setAttribute('aria-hidden', 'true');
  }
  if (toggle && mobileNav) {
    toggle.addEventListener('click', function () {
      var open = toggle.getAttribute('aria-expanded') !== 'true';
      toggle.setAttribute('aria-expanded', String(open));
      mobileNav.classList.toggle('is-open', open);
      mobileNav.setAttribute('aria-hidden', String(!open));
    });
    $$('a', mobileNav).forEach(function (a) { a.addEventListener('click', closeNav); });
  }

  /* ---------- version dropdown ---------- */
  var verToggle = $('[data-version-toggle]');
  var verMenu = $('[data-version-menu]');
  function closeMenu() {
    if (!verToggle || !verMenu) return;
    verToggle.setAttribute('aria-expanded', 'false');
    verMenu.hidden = true;
  }
  if (verToggle && verMenu) {
    verMenu.hidden = true;
    verToggle.addEventListener('click', function (e) {
      e.stopPropagation();
      var open = verToggle.getAttribute('aria-expanded') !== 'true';
      verToggle.setAttribute('aria-expanded', String(open));
      verMenu.hidden = !open;
    });
    document.addEventListener('click', function (e) {
      if (!verMenu.contains(e.target) && !verToggle.contains(e.target)) closeMenu();
    });
  }

  function applySelected(item) {
    if (!item) return;
    var tag = item.tag || FALLBACK.tag;
    var version = tag.replace(/^v/, '');
    var url = item.url || FALLBACK.url;
    setText('[data-dl-label]', '下载 ' + tag);
    setText('[data-dl-title]', "三月七小助手" + ' ' + version);
    setText('[data-version-btn]', tag);
    setText('[data-release-version]', tag);
    if (item.note) setText('[data-release-note]', item.note);
    setHref('[data-download]', url);
    setDownloadRoutes({ url: url, size: item.size || 0, name: item.file || (url || '').split('/').pop() });
    setText('[data-dl-file]', '安装包 .apk');
    if (item.size) setText('[data-dl-size]', mb(item.size));
    $$('[data-version]').forEach(function (b) {
      b.classList.toggle('is-active', b.getAttribute('data-version') === tag);
    });
    closeMenu();
  }

  if (verMenu) {
    verMenu.addEventListener('click', function (e) {
      var btn = e.target.closest('[data-version]');
      if (!btn) return;
      applySelected({
        tag: btn.getAttribute('data-version'),
        url: btn.getAttribute('data-url'),
        note: btn.getAttribute('data-note'),
        file: btn.getAttribute('data-file'),
        size: Number(btn.getAttribute('data-size')) || 0
      });
    });
  }

  $$('[data-channel-btn]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      $$('[data-channel-btn]').forEach(function (b) { b.classList.remove('is-active'); });
      btn.classList.add('is-active');
      if (btn.getAttribute('data-channel') === 'history' && verToggle) {
        verToggle.click();
      } else {
        closeMenu();
      }
    });
  });

  /* ---------- OS detection ---------- */
  var ua = navigator.userAgent || '';
  var isAndroid = /Android/i.test(ua);
  setText('[data-os-matched]', isAndroid ? '已识别 Android 设备' : 'Android 安装包 · 手机端适用');

  /* ---------- live GitHub releases ---------- */
  function escapeHtml(s) {
    return String(s || '').replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function renderReleases(releases) {
    var valid = releases.filter(function (r) {
      return !r.draft && (r.assets || []).some(function (a) { return /\.apk$/i.test(a.name); });
    });
    if (!valid.length) return;

    var latest = valid[0];
    var apk = latest.assets.find(function (a) { return /\.apk$/i.test(a.name); });
    var first = {
      tag: latest.tag_name,
      url: apk.browser_download_url,
      size: apk.size,
      note: (latest.body || FALLBACK.note).trim().replace(/\r/g, '')
    };
    applySelected(first);
    setText('[data-live-version]', first.tag);
    setText('[data-hero-version]', first.tag.replace(/^v/, ''));
    setText('[data-latest-note]', '最新 ' + first.tag);
    setText('[data-release-status]', '已同步最新发行版');
    $('[data-release-status]').classList.add('is-ok');

    var list = $('[data-version-list]');
    if (list) {
      list.innerHTML = '<div class="ver-head">正式发行版</div>' + valid.map(function (r, i) {
        var a = r.assets.find(function (x) { return /\.apk$/i.test(x.name); });
        var note = (r.body || '').trim().split('\n')[0].replace(/^[-*]\s*/, '');
        return '<button type="button" class="ver-item' + (i === 0 ? ' is-active' : '') + '"' +
          ' data-version="' + escapeHtml(r.tag_name) + '"' +
          ' data-url="' + escapeHtml(a.browser_download_url) + '"' +
          ' data-size="' + Number(a.size || 0) + '"' +
          ' data-note="' + escapeHtml((r.body || '').trim()) + '" data-file="' + escapeHtml(a.name) + '">' +
          '<b>' + escapeHtml(r.tag_name) + '</b>' +
          '<span>' + (i === 0 ? '最新 · ' : '') + escapeHtml(note.slice(0, 22)) + '</span>' +
          '</button>';
      }).join('');
    }

    var rows = $('[data-release-list]');
    if (rows) {
      rows.innerHTML = valid.map(function (r, i) {
        var a = r.assets.find(function (x) { return /\.apk$/i.test(x.name); });
        var body = (r.body || '').trim().replace(/\r/g, '').replace(/\n+/g, ' ');
        return '<div class="ver-row' + (i === 0 ? ' is-latest' : '') + '">' +
          '<div><b>' + escapeHtml(r.tag_name) + '</b>' + (i === 0 ? '<span>最新</span>' : '') + '</div>' +
          '<p>' + escapeHtml(body || FALLBACK.note) + '</p>' +
          '<a ' + routeAttr(a.browser_download_url, a.name, a.size) + ' href="' + escapeHtml(a.browser_download_url) + '" target="_blank" rel="noreferrer">下载 APK</a>' +
          '</div>';
      }).join('');
    }
  }

  fetch(REPO_API, { headers: { Accept: 'application/vnd.github+json' } })
    .then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
    .then(function (data) { if (Array.isArray(data)) renderReleases(data); })
    .catch(function () {
      setText('[data-release-status]', '离线展示 · 发行版信息以 GitHub 为准');
    });
  /* ---------- 绑定下载线路选择（静态回退数据） ---------- */
  setDownloadRoutes({ url: FALLBACK.url, size: FALLBACK.size });
  $$('[data-release-list] .ver-row > a[href$=".apk"]').forEach(function (a) {
    a.classList.add('dl');
    var url = a.getAttribute('href') || '';
    var size = Number(a.getAttribute('data-size')) || 0;
    a.setAttribute('data-route', JSON.stringify({ url: url, name: url.split('/').pop(), size: size }));
  });
})();
