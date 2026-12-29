/* ===== 选择下载线路 =====
   点击「下载最新版」后从浏览器实测各条公共 GitHub 加速线路的首字节延迟，
   自动选最快的一条，也可手动改选；测速只读响应开头，不下载完整安装包。
   线路为路径前缀式镜像：前缀 + 原始 GitHub 附件地址。
   第三方线路无法保证文件未被修改，在意完整性请用「GitHub 官方直连」。 */
(function () {
  'use strict';
  var esc = window.escHtml || function (s) { return String(s || ''); };
  var ROUTES = [
    { id: 'ghproxy', name: 'GH Proxy', host: 'gh-proxy.org', prefix: 'https://gh-proxy.org/' },
    { id: 'ghproxycom', name: 'GH Proxy.com', host: 'gh-proxy.com', prefix: 'https://gh-proxy.com/' },
    { id: 'edgeone', name: 'GH Proxy EdgeOne', host: 'edgeone.gh-proxy.org', prefix: 'https://edgeone.gh-proxy.org/' },
    { id: 'ghfast', name: 'GH Fast', host: 'ghfast.top', prefix: 'https://ghfast.top/' },
    { id: 'myworker', name: 'My CF Worker', host: 'gh.111240.xyz', prefix: 'https://gh.111240.xyz/' }
  ];
  var TIMEOUT = 6500;
  var state = { info: null, results: {}, selected: null, measuring: false, token: 0 };
  var overlay, panel;

  function human(n) {
    n = Number(n) || 0;
    return n >= 1024 * 1024 ? (n / 1024 / 1024).toFixed(1) + ' MB' : Math.round(n / 1024) + ' KB';
  }
  function url(r) { return r.prefix + state.info.url; }

  function build() {
    overlay = document.createElement('div');
    overlay.className = 'rt-overlay';
    overlay.innerHTML =
      '<div class="rt-panel" role="dialog" aria-modal="true" aria-labelledby="rtTitle">' +
        '<button class="rt-close" type="button" aria-label="关闭">×</button>' +
        '<p class="rt-kicker">DOWNLOAD ROUTE</p>' +
        '<h2 id="rtTitle">选择下载线路</h2>' +
        '<div class="rt-file"><b id="rtFile"></b><span id="rtSize"></span></div>' +
        '<p class="rt-desc">正在从浏览器实测各条 GitHub 加速线路的首字节延迟，自动选择最快的一条。测速只读取响应开头，不会下载完整安装包。</p>' +
        '<div class="rt-list" id="rtList"></div>' +
        '<p class="rt-hidden" id="rtHidden"></p>' +
        '<div class="rt-warn">加速线路由第三方社区提供，无法保证文件未被修改。在意完整性请使用 GitHub 官方直连。</div>' +
        '<div class="rt-actions">' +
          '<button class="rt-ghost" type="button" id="rtAgain">重新测速</button>' +
          '<button class="rt-main" type="button" id="rtStart">开始下载</button>' +
        '</div>' +
        '<a class="rt-direct" id="rtDirect" href="#" target="_blank" rel="noopener">改用 GitHub 官方直连（浏览器下载，无自定义进度）</a>' +
      '</div>';
    document.body.appendChild(overlay);
    panel = overlay.querySelector('.rt-panel');
    overlay.querySelector('.rt-close').addEventListener('click', close);
    overlay.addEventListener('click', function (e) { if (e.target === overlay) close(); });
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && overlay.classList.contains('show')) close(); });
    document.getElementById('rtList').addEventListener('click', function (e) {
      var row = e.target.closest ? e.target.closest('.rt-row') : null;
      if (!row || !state.results[row.dataset.id] || state.results[row.dataset.id].ms == null) return;
      state.selected = row.dataset.id; render();
    });
    document.getElementById('rtAgain').addEventListener('click', measure);
    document.getElementById('rtStart').addEventListener('click', start);
  }
  function open(info) {
    if (!overlay) build();
    state.info = info;
    document.getElementById('rtFile').textContent = info.name || info.tag || '安装包';
    document.getElementById('rtSize').textContent = info.size ? human(info.size) : '';
    document.getElementById('rtDirect').href = info.url;
    overlay.classList.add('show');
    document.body.classList.add('rt-lock');
    measure();
  }
  function close() {
    if (!overlay) return;
    overlay.classList.remove('show');
    document.body.classList.remove('rt-lock');
    state.token++;   // 取消还在跑的测速结果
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
      var ok = rs.filter(function (x) { return x.ms != null; }).sort(function (a, b) { return a.ms - b.ms; });
      if (ok.length) state.selected = ok[0].id;
      state.measuring = false; render();
    });
  }
  function render() {
    var list = document.getElementById('rtList');
    var ok = ROUTES.filter(function (r) { return state.results[r.id] && state.results[r.id].ms != null; })
      .sort(function (a, b) { return state.results[a.id].ms - state.results[b.id].ms; });
    var fastest = ok.length ? ok[0].id : null;
    var running = ROUTES.filter(function (r) { return state.measuring && state.results[r.id] && state.results[r.id].ms == null; }).length;
    list.innerHTML = ROUTES.map(function (r) {
      var ms = state.results[r.id] && state.results[r.id].ms;
      if (ms == null && !state.measuring) return '';   // 失败的线路隐藏
      var cls = 'rt-row' + (state.selected === r.id && ms != null ? ' on' : '') + (ms == null ? ' measuring' : '');
      return '<button type="button" class="' + cls + '" data-id="' + r.id + '"' + (ms == null ? ' disabled' : '') + '>' +
        '<span class="rt-radio"></span>' +
        '<span class="rt-name"><b>' + esc(r.name) + '</b><small>' + esc(r.host) + '</small></span>' +
        '<span class="rt-ms">' + (ms != null ? ms + ' ms' : '测速中…') +
          (r.id === fastest && ms != null ? ' · <i>最快</i>' : '') + '</span></button>';
    }).join('');
    var hidden = ROUTES.length - ok.length;
    document.getElementById('rtHidden').textContent = state.measuring
      ? (running ? '正在实测 ' + ROUTES.length + ' 条公共加速线路…' : '')
      : (hidden ? '其余 ' + hidden + ' 条公共加速线路在当前网络下连接失败，已隐藏。' : '');
    var main = document.getElementById('rtStart'), again = document.getElementById('rtAgain');
    main.disabled = !state.selected || state.measuring;
    again.disabled = state.measuring;
    if (state.measuring) main.textContent = '测速中…';
    else if (state.selected) main.textContent = '开始下载 · ' + state.results[state.selected].ms + ' ms';
    else main.textContent = '没有可用的加速线路';
  }
  function start() {
    var r = ROUTES.filter(function (x) { return x.id === state.selected; })[0];
    if (!r || !state.info) return;
    var a = document.createElement('a');
    a.href = url(r); a.download = state.info.name || '';
    a.rel = 'noopener'; a.style.display = 'none';
    document.body.appendChild(a); a.click();
    setTimeout(function () { if (a.parentNode) a.parentNode.removeChild(a); }, 1000);
    var main = document.getElementById('rtStart');
    main.textContent = '已开始下载';
    main.disabled = true;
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
