/* ===== 选择下载线路（国内镜像测速 + 10 秒自动下载） =====
   点击下载后从浏览器实测国内 GitHub 加速镜像与官方直连的首字节延迟。
   10 秒内不手动选择，自动用最快的国内镜像开始下载；点任意线路可手动指定。
   测速只读响应开头即掐断，不会下载完整安装包。
   第三方镜像无法保证文件未被修改，在意完整性请手动选「GitHub 官方直连」。 */
(function () {
  'use strict';
  var esc = window.escHtml || function (s) { return String(s || ''); };
  var ROUTES = [
    { id: 'edgeone', name: 'GH Proxy · EdgeOne', host: 'edgeone.gh-proxy.org', prefix: 'https://edgeone.gh-proxy.org/' },
    { id: 'cdn', name: 'GH Proxy · CDN', host: 'cdn.gh-proxy.org', prefix: 'https://cdn.gh-proxy.org/' },
    { id: 'ghproxy', name: 'GH Proxy', host: 'gh-proxy.org', prefix: 'https://gh-proxy.org/' },
    { id: 'ghproxynet', name: 'GHProxy.net', host: 'ghproxy.net', prefix: 'https://ghproxy.net/' },
    { id: 'ghproxycom', name: 'GH Proxy.com', host: 'gh-proxy.com', prefix: 'https://gh-proxy.com/' },
    { id: 'myworker', name: '自建加速（我的）', host: 'gh.111240.xyz', prefix: 'https://gh.111240.xyz/' },
    { id: 'official', name: 'GitHub 官方直连', host: 'github.com', prefix: '', official: true }
  ];
  var TIMEOUT = 4200;       // 单条线路测速超时，保证 10 秒内出结果
  var AUTO_DELAY = 10000;   // 10 秒未选择则自动下载最快镜像
  var state = { info: null, results: {}, selected: null, measuring: false,
                token: 0, auto: false, autoPending: false, deadline: 0, tick: null };
  var overlay, panel;

  function human(n) {
    n = Number(n) || 0;
    return n >= 1024 * 1024 ? (n / 1048576).toFixed(1) + ' MB' : Math.round(n / 1024) + ' KB';
  }
  function url(r) { return r.official ? state.info.url : r.prefix + state.info.url; }
  function getRoute(id) { return ROUTES.filter(function (r) { return r.id === id; })[0]; }
  function leftSec() { return Math.max(0, Math.ceil((state.deadline - Date.now()) / 1000)); }

  function fastestRoute(onlyMirror) {
    var ok = ROUTES.filter(function (r) {
      if (onlyMirror && r.official) return false;
      return state.results[r.id] && state.results[r.id].ms != null;
    }).sort(function (a, b) { return state.results[a.id].ms - state.results[b.id].ms; });
    return ok[0] || null;
  }

  function injectStyle() {
    if (document.getElementById('rt-extra-style')) return;
    var st = document.createElement('style');
    st.id = 'rt-extra-style';
    st.textContent =
      '.rt-row:disabled{opacity:.48;cursor:default;transform:none!important;border-color:var(--line)!important}' +
      '.rt-row.rt-fail .rt-ms{color:var(--muted)}' +
      '.rt-row.rt-official .rt-name small::after{content:" · 国内通常较慢";opacity:.8}' +
      '.rt-countdown{font-size:12px;color:var(--ink-soft);margin:0 0 12px;line-height:1.6}' +
      '.rt-countdown b{color:var(--accent);font-variant-numeric:tabular-nums}';
    document.head.appendChild(st);
  }

  function build() {
    injectStyle();
    overlay = document.createElement('div');
    overlay.className = 'rt-overlay';
    overlay.innerHTML =
      '<div class="rt-panel" role="dialog" aria-modal="true" aria-labelledby="rtTitle">' +
        '<button class="rt-close" type="button" aria-label="关闭">×</button>' +
        '<p class="rt-kicker">DOWNLOAD ROUTE</p>' +
        '<h2 id="rtTitle">选择下载线路</h2>' +
        '<div class="rt-file"><b id="rtFile"></b><span id="rtSize"></span></div>' +
        '<p class="rt-desc">正在实测国内 GitHub 加速镜像与官方直连的首字节延迟，优先走国内镜像。10 秒内不手动选择，将自动用最快的国内镜像开始下载。</p>' +
        '<p class="rt-countdown" id="rtCountdown"></p>' +
        '<div class="rt-list" id="rtList"></div>' +
        '<p class="rt-hidden" id="rtHidden"></p>' +
        '<div class="rt-warn">加速线路由社区及本站提供，无法保证文件未被修改。需要核对签名时可在「签名校验」区对照证书指纹；坚持官方来源请手动选「GitHub 官方直连」。</div>' +
        '<div class="rt-actions">' +
          '<button class="rt-ghost" type="button" id="rtAgain">重新测速</button>' +
          '<button class="rt-main" type="button" id="rtStart">开始下载</button>' +
        '</div>' +
      '</div>';
    document.body.appendChild(overlay);
    panel = overlay.querySelector('.rt-panel');
    overlay.querySelector('.rt-close').addEventListener('click', close);
    overlay.addEventListener('click', function (e) { if (e.target === overlay) close(); });
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && overlay.classList.contains('show')) close(); });
    document.getElementById('rtList').addEventListener('click', function (e) {
      var row = e.target.closest ? e.target.closest('.rt-row') : null;
      if (!row || row.disabled) return;
      var res = state.results[row.dataset.id];
      if (!res || res.ms == null) return;
      stopAuto();                      // 用户手动选线，取消自动下载
      state.selected = row.dataset.id;
      render();
    });
    document.getElementById('rtAgain').addEventListener('click', function () {
      beginAuto();
      measure();
    });
    document.getElementById('rtStart').addEventListener('click', function () {
      if (state.auto) { autoDownload(); }
      else { start(false); }
    });
  }

  function stopAuto() {
    state.auto = false;
    state.autoPending = false;
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
  }
  function beginAuto() {
    stopAuto();
    state.auto = true;
    state.deadline = Date.now() + AUTO_DELAY;
    state.tick = setInterval(function () {
      if (!state.auto) { stopAuto(); return; }
      var left = leftSec();
      render();
      if (left <= 0) {
        stopAuto();
        if (state.measuring) { state.autoPending = true; render(); }
        else { autoDownload(); }
      }
    }, 250);
  }
  function autoDownload() {
    var pick = fastestRoute(true) || fastestRoute(false);
    if (!pick) { render(); return; }
    state.selected = pick.id;
    start(true);
  }

  function open(info) {
    if (!overlay) build();
    state.info = info;
    document.getElementById('rtFile').textContent = info.name || info.tag || '安装包';
    document.getElementById('rtSize').textContent = info.size ? human(info.size) : '';
    overlay.classList.add('show');
    document.body.classList.add('rt-lock');
    beginAuto();
    measure();
  }
  function close() {
    if (!overlay) return;
    stopAuto();
    state.token++;
    overlay.classList.remove('show');
    document.body.classList.remove('rt-lock');
  }

  function probe(r, token) {
    return new Promise(function (resolve) {
      var ctrl = typeof AbortController === 'function' ? new AbortController() : null;
      var t0 = (window.performance && performance.now) ? performance.now() : Date.now();
      var done = false, timer = setTimeout(function () { if (ctrl) ctrl.abort(); finish(null); }, TIMEOUT);
      function finish(ms) {
        if (done) return; done = true; clearTimeout(timer);
        if (ctrl) { try { ctrl.abort(); } catch (e) {} }   // 立即掐断响应体，避免下载完整 APK
        resolve({ id: r.id, ms: ms, token: token });
      }
      try {
        fetch(url(r), { method: 'GET', mode: 'no-cors', cache: 'no-store',
          signal: ctrl ? ctrl.signal : undefined })
          .then(function () {
            if (token !== state.token) return finish(null);
            var t1 = (window.performance && performance.now) ? performance.now() : Date.now();
            finish(Math.max(1, Math.round(t1 - t0)));
          }, function () { finish(null); });
      } catch (e) { finish(null); }
    });
  }
  function measure() {
    if (!state.info) return;
    state.token++;
    var token = state.token;
    state.results = {}; state.selected = null; state.measuring = true;
    ROUTES.forEach(function (r) { state.results[r.id] = { ms: null }; });
    render();
    Promise.all(ROUTES.map(function (r) { return probe(r, token); })).then(function (rs) {
      if (token !== state.token) return;
      rs.forEach(function (x) { state.results[x.id] = { ms: x.ms }; });
      var best = fastestRoute(true) || fastestRoute(false);
      if (best) state.selected = best.id;
      state.measuring = false;
      render();
      if (state.autoPending) { state.autoPending = false; autoDownload(); }
    });
  }

  function render() {
    var list = document.getElementById('rtList');
    var bestMirror = fastestRoute(true);
    var ok = ROUTES.filter(function (r) { return state.results[r.id] && state.results[r.id].ms != null; })
      .sort(function (a, b) { return state.results[a.id].ms - state.results[b.id].ms; });
    var running = ROUTES.filter(function (r) { return state.measuring && state.results[r.id] && state.results[r.id].ms == null; }).length;
    list.innerHTML = ROUTES.map(function (r) {
      var res = state.results[r.id] || { ms: null };
      var ms = res.ms;
      var busy = ms == null && state.measuring;
      var cls = 'rt-row' + (state.selected === r.id && ms != null ? ' on' : '') +
                (busy ? ' measuring' : '') + (ms == null && !state.measuring ? ' rt-fail' : '') +
                (r.official ? ' rt-official' : '');
      var label = ms != null ? ms + ' ms' : (busy ? '测速中…' : '不可用');
      var tag = (bestMirror && r.id === bestMirror.id) ? ' · <i>最快</i>' : '';
      return '<button type="button" class="' + cls + '" data-id="' + r.id + '"' +
        (ms == null ? ' disabled' : '') + '>' +
        '<span class="rt-radio"></span>' +
        '<span class="rt-name"><b>' + esc(r.name) + '</b><small>' + esc(r.host) + '</small></span>' +
        '<span class="rt-ms">' + label + tag + '</span></button>';
    }).join('');

    var failed = ROUTES.length - ok.length;
    document.getElementById('rtHidden').textContent = state.measuring
      ? (running ? '正在实测 ' + ROUTES.length + ' 条线路（6 条国内/自建镜像 + 官方直连）…' : '')
      : (failed ? '其中 ' + failed + ' 条线路在当前网络下不可用，已标灰。' : '');

    var cd = document.getElementById('rtCountdown');
    var main = document.getElementById('rtStart'), again = document.getElementById('rtAgain');
    again.disabled = state.measuring;
    if (state.auto) {
      var pick = fastestRoute(true) || fastestRoute(false);
      cd.innerHTML = '未手动选择则 <b>' + leftSec() + ' 秒</b>后自动下载' +
        (pick ? '：<b>' + esc(pick.name) + '</b>' + (pick.official ? '（无镜像可用，回退官方）' : '') : '（正在寻找可用线路）');
      main.disabled = !pick;
      main.textContent = pick ? '立即下载 · ' + pick.name : (state.measuring ? '测速中…' : '暂无可用线路');
    } else {
      cd.innerHTML = '已手动选择线路，点「开始下载」即可。';
      var sel = state.selected ? getRoute(state.selected) : null;
      main.disabled = !sel || state.measuring;
      if (state.measuring) main.textContent = '测速中…';
      else if (sel) main.textContent = '开始下载 · ' + sel.name + ' · ' + state.results[sel.id].ms + ' ms';
      else main.textContent = '没有可用的下载线路';
    }
  }

  function start(isAuto) {
    var r = state.selected ? getRoute(state.selected) : null;
    if (!r || !state.info) return;
    stopAuto();
    var a = document.createElement('a');
    a.href = url(r); a.download = state.info.name || '';
    a.target = '_blank'; a.rel = 'noopener'; a.style.display = 'none';
    document.body.appendChild(a); a.click();
    setTimeout(function () { if (a.parentNode) a.parentNode.removeChild(a); }, 1000);
    if (isAuto) { close(); return; }
    var main = document.getElementById('rtStart');
    main.textContent = '已开始下载 · ' + r.name;
    main.disabled = true;
    document.getElementById('rtCountdown').textContent = '下载已开始，如未自动弹出请检查浏览器下载列表。';
  }

  document.addEventListener('click', function (e) {
    var t = e.target.closest ? e.target.closest('.dl[data-route]') : null;
    if (!t) return;
    try {
      var info = JSON.parse(t.getAttribute('data-route'));
      if (info && /^https:\/\/github\.com\//.test(info.url || '')) { e.preventDefault(); open(info); }
    } catch (err) {}
  });
})();
