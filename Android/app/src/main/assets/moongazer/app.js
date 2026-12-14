/* 星历 —— UI 层 */
(function () {
  'use strict';
  var MG = window.MG;
  var $ = function (s) { return document.querySelector(s); };
  var $$ = function (s) { return Array.prototype.slice.call(document.querySelectorAll(s)); };
  var DB_KEY = 'moongazer-mobile-v1';

  function esc(s) {
    return String(s === null || s === undefined ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }
  function toast(msg, isErr) {
    var t = $('#toast');
    t.textContent = msg; t.className = 'toast show' + (isErr ? ' err' : '');
    clearTimeout(t._timer);
    t._timer = setTimeout(function () { t.className = 'toast'; }, 2600);
  }
  function sheet(html) {
    $('#sheetBody').innerHTML = html;
    $('#sheetMask').classList.add('show');
  }
  function closeSheet() { $('#sheetMask').classList.remove('show'); }

  /* ---------- 存储：IndexedDB → localStorage → 内存 ---------- */
  var store = {
    get: function (cb) {
      // 某些 WebView（含部分 MIUI 内核）的 indexedDB.open 会一直不回调，
      // 加超时兜底，保证界面一定能在本地数据上启动，且 cb 只执行一次。
      var done = false;
      function finish(v) { if (!done) { done = true; cb(v); } }
      var guard = setTimeout(function () { finish(store._fallbackGet()); }, 800);
      function end(v) { clearTimeout(guard); finish(v); }
      try {
        var req = indexedDB.open('mg-mobile', 1);
        req.onupgradeneeded = function () { req.result.createObjectStore('kv'); };
        req.onsuccess = function () {
          var db = req.result;
          try {
            var g = db.transaction('kv', 'readonly').objectStore('kv').get(DB_KEY);
            g.onsuccess = function () { end(g.result || null); };
            g.onerror = function () { end(store._fallbackGet()); };
            setTimeout(function () { end(store._fallbackGet()); }, 1200);
          } catch (e) { end(store._fallbackGet()); }
        };
        req.onerror = function () { end(store._fallbackGet()); };
      } catch (e) { end(store._fallbackGet()); }
    },
    set: function (val, cb) {
      var done = false;
      function finish() { if (!done) { done = true; cb && cb(); } }
      try {
        store._fallbackSet(val);
        var req = indexedDB.open('mg-mobile', 1);
        req.onupgradeneeded = function () { req.result.createObjectStore('kv'); };
        req.onsuccess = function () {
          var db = req.result;
          try {
            var tx = db.transaction('kv', 'readwrite');
            tx.objectStore('kv').put(val, DB_KEY);
            tx.oncomplete = finish; tx.onerror = finish;
          } catch (e) { finish(); }
        };
        req.onerror = finish;
        setTimeout(finish, 1500);
      } catch (e) { store._fallbackSet(val); finish(); }
    },
    _fallbackGet: function () {
      try { return JSON.parse(localStorage.getItem(DB_KEY) || 'null'); } catch (e) { return null; }
    },
    _fallbackSet: function (val) {
      // localStorage 只是兜底；容量不足时静默失败，IndexedDB 仍可存全量
      try { localStorage.setItem(DB_KEY, JSON.stringify(val)); } catch (e) {}
    },
    clear: function (cb) {
      try { localStorage.removeItem(DB_KEY); } catch (e) {}
      try {
        var req = indexedDB.open('mg-mobile', 1);
        req.onupgradeneeded = function () { req.result.createObjectStore('kv'); };
        req.onsuccess = function () {
          var db = req.result;
          try { db.transaction('kv', 'readwrite').objectStore('kv').delete(DB_KEY); } catch (e) {}
          cb && cb();
        };
        req.onerror = function () { cb && cb(); };
      } catch (e) { cb && cb(); }
    }
  };

  var state = {
    records: [], groups: [], meta: {}, activeGroup: 0, analysis: null,
    theme: 'auto', upName: '', recFilter: 'all', recLimit: 200,
    parseWarnings: []
  };

  function save() {
    store.set({
      records: state.records,
      meta: { version: state.meta.version, family: state.meta.family, exportApp: state.meta.exportApp, exportTime: state.meta.exportTime },
      theme: state.theme, upName: state.upName
    });
  }

  function applyTheme() {
    var r = document.documentElement;
    if (state.theme === 'auto') r.removeAttribute('data-theme');
    else r.setAttribute('data-theme', state.theme);
    $('#themeSel').value = state.theme;
    var dark = state.theme === 'dark' || (state.theme === 'auto' && !window.matchMedia('(prefers-color-scheme: light)').matches);
    $('meta[name="theme-color"]').setAttribute('content', dark ? '#0f1117' : '#f4f6fb');
  }

  /* ---------- 导入 ---------- */
  function ingest(text, replace) {
    var parsed;
    try { parsed = MG.parse(text); }
    catch (e) { toast('解析失败：' + e.message, true); return false; }

    var incoming = parsed.records;
    if (replace || !state.records.length) {
      state.records = incoming;
    } else {
      // 合并：按 id 去重（无 id 用 时间+名称+物品ID）。
      // 后到的新数据覆盖同 id 旧记录 —— 之前坏时间记录会一直压住修好的新记录。
      var idx = Object.create(null), merged = [];
      var all = state.records.concat(incoming);
      for (var i = 0; i < all.length; i++) {
        var r = all[i];
        var k = r.id ? 'id:' + r.id : 'raw:' + r.time + '|' + r.name + '|' + r.itemId + '|' + r.gachaType;
        if (idx[k] !== undefined) merged[idx[k]] = r;
        else { idx[k] = merged.length; merged.push(r); }
      }
      merged.sort(function (a, b) { return a.time < b.time ? -1 : a.time > b.time ? 1 : (String(a.id) < String(b.id) ? -1 : 1); });
      state.records = merged;
      // 合并后按记录自身信息重建分组（不依赖本次文件的 info）
      parsed.warnings = (parsed.warnings || []).concat(['已与本机原有记录合并去重']);
    }
    rebuildGroups();
    state.meta = {
      version: (parsed && parsed.version) || state.meta.version || '合并数据',
      family: (parsed && parsed.family) || state.meta.family,
      exportApp: (parsed && parsed.exportApp) || state.meta.exportApp,
      exportTime: (parsed && parsed.exportTime) || state.meta.exportTime
    };
    state.parseWarnings = (parsed && parsed.warnings) || [];
    state.activeGroup = 0;
    save(); renderAll();
    // 通知原生壳「已经有数据可看」，供下次启动弹窗判断
    try { if (window.MgBridge && window.MgBridge.onDataReady) window.MgBridge.onDataReady(); } catch (e) {}
    var extra = state.parseWarnings.length ? '（' + state.parseWarnings[0] + '）' : '';
    toast('导入成功：共 ' + MG.fmtCount(state.records.length) + ' 条' + extra);
    $('#pasteCard').style.display = 'none';
    hideBackBar();
    return true;
  }

  function rebuildGroups() {
    var map = Object.create(null), groups = [];
    for (var i = 0; i < state.records.length; i++) {
      var r = state.records[i], key = r.game + '|' + r.uid;
      if (!map[key]) {
        map[key] = { key: key, game: r.game, uid: r.uid, label: (MG.GAME_NAME[r.game] || r.game) + (r.uid ? ' · ' + r.uid : ''), records: [] };
        groups.push(map[key]);
      }
      map[key].records.push(r);
    }
    var order = ['hk4e', 'hkrpg', 'nap'];
    groups.sort(function (a, b) {
      var ai = order.indexOf(a.game), bi = order.indexOf(b.game);
      if (ai !== bi) return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi);
      return String(a.uid).localeCompare(String(b.uid));
    });
    state.groups = groups;
  }

  function readFile(file) {
    if (!file) return;
    var name = (file.name || '').toLowerCase();
    if (!/\.json$|\.txt$|\.uigf$/.test(name) && file.type && file.type.indexOf('json') < 0 && file.type.indexOf('text') < 0) {
      toast('看起来不是 JSON 文件，仍会尝试解析', true);
    }
    var fr = new FileReader();
    fr.onload = function () { ingest(String(fr.result), false); };
    fr.onerror = function () { toast('文件读取失败，试试「粘贴文本」', true); };
    fr.readAsText(file, 'utf-8');
  }

  /* ---------- 渲染 ---------- */
  function currentRecords() {
    var g = state.groups[state.activeGroup];
    return g ? g.records : state.records;
  }

  function renderAll() {
    var has = state.records.length > 0;
    $('#homeEmpty').style.display = has ? 'none' : '';
    $('#homeData').style.display = has ? '' : 'none';
    $('#poolsEmpty').style.display = has ? 'none' : '';
    $('#recEmpty').style.display = has ? 'none' : '';
    $('#recWrap').style.display = has ? '' : 'none';
    $('#dataCard').style.display = has ? '' : 'none';
    $('#upCard').style.display = has ? '' : 'none';
    $('#badge').textContent = has ? MG.fmtCount(state.records.length) + ' 条' : '未导入';
    if (!has) { $('#poolList').innerHTML = ''; return; }

    var recs = currentRecords();
    state.analysis = MG.analyze(recs, state.upName);

    // 账号切换
    $('#groupChips').innerHTML = state.groups.map(function (g, i) {
      return '<button class="chip' + (i === state.activeGroup ? ' on' : '') + '" data-group="' + i + '">' + esc(g.label) + '</button>';
    }).join('');

    renderHome(); renderPools(); renderRecords(); renderDataInfo(); renderUpResult();
  }

  function renderHome() {
    var a = state.analysis;
    $('#hTotal').innerHTML = MG.fmtCount(a.total) + '<small>抽</small>';
    var d = function (x) { return x ? String(x).slice(0, 10) : '—'; };
    $('#hRange').textContent = d(a.first) + '  ~  ' + d(a.last);
    $('#h5').textContent = MG.fmtCount(a.r5); $('#h5r').textContent = MG.fixed(a.rate5, 2) + '%';
    $('#h4').textContent = MG.fmtCount(a.r4); $('#h4r').textContent = MG.fixed(a.rate4, 1) + '%';
    $('#h3').textContent = MG.fmtCount(a.r3);
    $('#hAvg5').innerHTML = a.r5 ? MG.fixed(a.avg5, 1) + '<small> 抽</small>' : '—';
    $('#hLuck').textContent = a.luck;
    var maxGap = 0, limitedPity = null;
    a.pools.forEach(function (p) {
      if (p.maxGap5 > maxGap) maxGap = p.maxGap5;
      if (p.isLimited && (limitedPity === null || p.pity5 > limitedPity)) limitedPity = p.pity5;
    });
    $('#hMax').innerHTML = maxGap ? maxGap + '<small> 抽</small>' : '—';
    $('#hPity').innerHTML = limitedPity === null ? '—' : limitedPity + '<small> 抽</small>';

    // 三游戏覆盖：统计全量记录（不受当前账号胶囊筛选影响）
    var TRIO = [
      { g: 'hk4e', name: '原神', cls: 'gold' },
      { g: 'hkrpg', name: '星穹铁道', cls: 'purple' },
      { g: 'nap', name: '绝区零', cls: 'blue' }
    ];
    $('#gameCoverage').innerHTML = TRIO.map(function (t) {
      var n = 0, s = 0;
      for (var i = 0; i < state.records.length; i++) {
        var r = state.records[i];
        if (r.game === t.g) { n++; if (r.rank === '5') s++; }
      }
      return '<div class="stat ' + t.cls + (n ? '' : ' off') + '" data-trio="' + t.g + '">' +
        '<div class="k">' + t.name + '</div>' +
        '<div class="v">' + (n ? MG.fmtCount(n) : '—') + '</div>' +
        '<div class="s">' + (n ? s + ' 个五星' : '未导入') + '</div></div>';
    }).join('');

    var f = a.fiveStars.slice(0, 8);
    $('#recent5').innerHTML = f.length ? f.map(function (x) {
      return '<div class="rec"><span class="dot r5"></span><div class="body">' +
        '<div class="n">' + esc(x.name) + '</div>' +
        '<div class="t">' + esc(x.time) + ' · ' + esc(x.pool) + '</div></div>' +
        '<span class="gap">' + x.gap + ' 抽</span></div>';
    }).join('') : '<div class="tiny">还没有五星记录</div>';

    var ms = a.months.slice(0, 12), max = ms.length ? Math.max.apply(null, ms.map(function (m) { return m.total; })) : 1;
    $('#months').innerHTML = ms.map(function (m) {
      return '<div class="month"><span class="m">' + esc(m.key) + '</span>' +
        '<span class="track"><i style="width:' + Math.max(2, m.total / max * 100) + '%"></i></span>' +
        '<span class="num">' + m.total + ' 抽</span></div>';
    }).join('') || '<div class="tiny">无</div>';
  }

  function renderPools() {
    var a = state.analysis;
    $('#poolList').innerHTML = a.pools.map(function (p) {
      var cap = MG.pityCap(p), ratio = Math.min(100, p.pity5 / cap * 100);
      return '<div class="pool">' +
        '<div class="head"><span class="name">' + esc(p.label) + '</span>' +
        '<span class="gtag">' + esc(MG.GAME_NAME[p.game] || p.game) + '</span>' +
        (p.isLimited ? '<span class="tag">限定</span>' : '') +
        '<span class="meta">' + MG.fmtCount(p.total) + ' 抽</span></div>' +
        '<div class="kv">' +
          '<span>五星 <b>' + p.five.length + '</b></span>' +
          '<span>平均 <b>' + (p.avg5 ? MG.fixed(p.avg5, 1) : '—') + '</b> 抽</span>' +
          '<span>最非 <b>' + (p.maxGap5 || '—') + '</b> 抽</span>' +
          '<span>四星 <b>' + p.four.length + '</b></span>' +
        '</div>' +
        '<div class="pity"><div class="bar"><i style="width:' + ratio + '%"></i></div>' +
        '<div class="tiny" style="margin-top:5px">五星已垫 <b style="color:var(--gold)">' + p.pity5 + '</b> / ' + cap + '　·　四星已垫 ' + p.pity4 + ' / 10</div></div>' +
      '</div>';
    }).join('') || '<div class="empty"><span class="m">🎴</span>没有可统计的卡池</div>';
  }

  function renderUpResult() {
    var box = $('#upResult'), a = state.analysis;
    if (!state.upName) { box.textContent = '填一个名字，看看最近那次五星歪没歪。'; return; }
    if (!a.upResult) { box.textContent = '还没有五星记录，无法判断。'; return; }
    var u = a.upResult;
    box.innerHTML = '<b style="color:' + (u.hit ? 'var(--green)' : 'var(--red)') + '">' +
      (u.hit ? '✅ 命中 UP' : '⚠️ 看起来歪了') + '</b><br>' +
      '最近五星：' + esc(u.name) + '（' + esc(u.pool) + '，' + esc(u.time) + '）<br>' +
      '你填的 UP：' + esc(u.up);
  }

  function renderRecords() {
    var a = state.analysis, recs = currentRecords().slice().reverse();
    if (state.recFilter === '5') recs = recs.filter(function (r) { return r.rank === '5'; });
    if (state.recFilter === '4') recs = recs.filter(function (r) { return r.rank === '4'; });
    var shown = recs.slice(0, state.recLimit);
    $('#recList').innerHTML = shown.map(function (r) {
      var cls = r.rank === '5' ? 'r5' : r.rank === '4' ? 'r4' : '';
      return '<div class="rec"><span class="dot ' + cls + '"></span><div class="body">' +
        '<div class="n">' + esc(r.name || '（未命名）') + '</div>' +
        '<div class="t">' + esc(r.time) + ' · ' + esc(MG.poolLabel(r.game, MG.poolKeyOf(r))) +
        (r.uid ? ' · ' + esc(r.uid) : '') + '</div></div>' +
        '<span class="gap">' + (r.rank === '5' ? '★5' : r.rank === '4' ? '★4' : '') + '</span></div>';
    }).join('') || '<div class="tiny" style="padding:10px">这个筛选下没有记录</div>';
    $('#recMore').style.display = recs.length > shown.length ? '' : 'none';
    $('#recMore').textContent = '加载更多（还有 ' + MG.fmtCount(recs.length - shown.length) + ' 条）';
    var filterBtn = { all: $('#recAll'), '5': $('#rec5'), '4': $('#rec4') };
    Object.keys(filterBtn).forEach(function (k) { filterBtn[k].classList.remove('primary'); });
    if (filterBtn[state.recFilter]) filterBtn[state.recFilter].classList.add('primary');
  }

  function renderDataInfo() {
    $('#dataInfo').innerHTML =
      '<div><span>记录总数</span><b>' + MG.fmtCount(state.records.length) + '</b></div>' +
      '<div><span>账号 / 游戏</span><b>' + state.groups.length + ' 组</b></div>' +
      '<div><span>文件格式</span><b>' + esc(state.meta.version || '未知') + '</b></div>' +
      '<div><span>导出来源</span><b>' + esc(state.meta.exportApp || '未知') + '</b></div>' +
      '<div><span>存放位置</span><b>本机浏览器</b></div>';
  }

  /* ---------- 演示数据 ---------- */
  function demoJson() {
    // 三游戏 UIGF v4 演示：一点就能看到「米家三件套」全亮
    var sets = [
      { g: 'hk4e', uid: '100000001', pools: ['301', '302', '200'], per: 80, cap: 90,
        f5: ['玛薇卡', '迪卢克', '刻晴', '莫娜'], f4: ['行秋', '香菱', '班尼特', '菲谢尔'], f3: ['神射手之誓', '弹弓'] },
      { g: 'hkrpg', uid: '800000001', pools: ['11', '12', '1'], per: 70, cap: 90,
        f5: ['流萤', '黄泉', '景元', '希儿'], f4: ['三月七', '丹恒', '娜塔莎'], f3: ['三星光锥'] },
      { g: 'nap', uid: '120000001', pools: ['2', '3', '5', '1'], per: 60, cap: 80,
        f5: ['艾莲', '朱鸢', '星见雅', '丽娜'], f4: ['安比', '妮可', '猫又'], f3: ['三星邦布'] }
    ];
    var doc = {
      info: { version: 'v4.0', export_app: '演示数据', export_app_version: '1.0', export_timestamp: 1700000000 }
    };
    var seq = 0, now = new Date(2024, 0, 1, 10, 0, 0);
    sets.forEach(function (s) {
      var list = [], p5 = 0, p4 = 0;
      s.pools.forEach(function (pool) {
        p5 = 0; p4 = 0;
        for (var i = 0; i < s.per; i++) {
          p5++; p4++;
          var rank, name;
          if (p5 >= s.cap - 16 || (p5 > 20 && Math.random() < 0.006)) {
            rank = '5'; name = s.f5[(seq / 90 | 0) % s.f5.length]; p5 = 0; p4 = 0;
          } else if (p4 >= 10) { rank = '4'; name = s.f4[seq % s.f4.length]; p4 = 0; }
          else { rank = '3'; name = s.f3[seq % s.f3.length]; }
          now.setHours(now.getHours() + 3);
          var d = now, ts = d.getFullYear() + '-' + MG.pad2(d.getMonth() + 1) + '-' + MG.pad2(d.getDate()) + ' ' +
            MG.pad2(d.getHours()) + ':' + MG.pad2(d.getMinutes()) + ':' + MG.pad2(d.getSeconds());
          var r = {
            gacha_type: pool, item_id: String(10000000 + seq), count: '1', time: ts, name: name,
            item_type: rank === '3' ? '武器' : '角色', rank_type: rank,
            // 19 位 id 必须当字符串生成，用数字自增会超出 2^53
            id: '1700000000000000' + ('00000' + seq).slice(-5)
          };
          // UIGF v4 的 hk4e 分区要求 uigf_gacha_type
          if (s.g === 'hk4e') r.uigf_gacha_type = pool;
          list.push(r); seq++;
        }
      });
      doc[s.g] = [{ uid: s.uid, timezone: 8, lang: 'zh-cn', list: list }];
    });
    return JSON.stringify(doc);
  }

  /* ---------- 安装 / SW ---------- */
  var deferredPrompt = null;
  window.addEventListener('beforeinstallprompt', function (e) {
    e.preventDefault(); deferredPrompt = e;
    $('#installBar').classList.add('show');
  });
  window.addEventListener('appinstalled', function () {
    deferredPrompt = null; $('#installBar').classList.remove('show');
    toast('已加到桌面 🌙');
  });

  function showInstallHelp() {
    var isStandalone = window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone;
    sheet('<h3>装到桌面</h3>' +
      '<div class="tiny" style="line-height:1.9">' +
      (isStandalone ? '<b style="color:var(--green)">当前已经是独立窗口运行 ✅</b><br><br>' : '') +
      '<b>Android 12 / MIUI 14 推荐用 Chrome：</b><br>' +
      '1 · 用 Chrome 打开这个页面的 <b>https://</b> 地址（本地 file:// 打开时不能安装）<br>' +
      '2 · 右上角 ⋮ → <b>安装应用</b> / <b>添加到主屏幕</b><br>' +
      '3 · 桌面出现「星历」图标即可<br><br>' +
      '<b>MIUI 自带浏览器：</b>菜单 → 添加到桌面。若没有该选项，换 Chrome。<br><br>' +
      '<b>装完注意：</b>设置 → 应用设置 → 省电策略，把 Chrome 改成「无限制」，否则后台被杀后离线缓存可能失效。<br><br>' +
      '<b>单文件版：</b>直接用文件管理器打开 HTML 也能算数据，只是不能装到桌面。' +
      '</div><button class="btn wide primary" id="sheetClose" style="margin-top:16px">知道了</button>');
    $('#sheetClose').onclick = closeSheet;
  }

  function initSW() {
    if (window.MgBridge) {
      $('#swStatus').textContent = '原生 APK 模式：网页已打包进本机，完全离线可用 ✅'; return;
    }
    if (window.MG_SINGLE_FILE || location.protocol === 'file:') {
      $('#swStatus').textContent = '单文件 / 本地打开模式：不启用离线缓存，但功能完整可用。'; return;
    }
    if (!('serviceWorker' in navigator)) {
      $('#swStatus').textContent = '当前浏览器不支持离线缓存，联网打开仍可正常使用。'; return;
    }
    var status = $('#swStatus'), settled = false;
    status.textContent = '正在准备离线缓存…';
    // 部分 WebView 的 register() 会一直不回话，兜底避免界面卡在「准备中」
    setTimeout(function () {
      if (!settled) status.textContent = '离线缓存状态未知，联网使用不受影响。';
    }, 2500);
    try {
      navigator.serviceWorker.register('sw.js').then(function () {
        settled = true; status.textContent = '离线缓存已开启 ✅ 首次加载后断网也能看。';
      }).catch(function () {
        settled = true; status.textContent = '离线缓存未启用（需用 https 打开），不影响计算。';
      });
    } catch (e) {
      settled = true; status.textContent = '离线缓存未启用，不影响计算。';
    }
  }

  /* ---------- 与外部取数页串联 ---------- */
  var FXQ_URL = 'https://feixiaoqiu.com';

  /**
   * 原生 APK 通道：壳把接住的 JSON 放在私有 pending 里，
   * 网页分片拉回本地拼好，直接走 ingest 渲染 —— 不用点「选择文件」。
   * 大文件走分片是为了避开 JS ↔ Java 跨进程调用的字符串上限。
   */
  function drainPending() {
    var b = window.MgBridge;
    if (!b || typeof b.pendingSize !== 'function') return false;
    var total = 0;
    try { total = Number(b.pendingSize()) || 0; } catch (e) { return false; }
    if (total <= 0) return false;

    var buf = '', CH = 60000;
    for (var off = 0; off < total; off += CH) {
      var piece = '';
      try { piece = String(b.pendingChunk(off, Math.min(CH, total - off)) || ''); }
      catch (e) { return false; }
      buf += piece;
    }
    try { b.clearPending(); } catch (e) {}
    var ok = ingest(buf, false);
    if (ok) {
      hideBackBar();
      switchTab('home');
      toast('已从 APK 直接接住 JSON 并渲染 ✅');
    }
    return ok;
  }
  window.__MG_DRAIN__ = drainPending;
  // 壳也可以直接把文本推过来（备用通道）
  window.__MG_INJECT__ = function (text) {
    var ok = ingest(String(text), false);
    if (ok) { hideBackBar(); switchTab('home'); }
    return ok ? 'ok' : 'fail';
  };

  function hasInternalMode() {
    return !!(window.MgBridge && typeof window.MgBridge.openInternal === 'function');
  }

  /** 唯一取数入口：APK 内一律走内嵌 WebView，导出被接住后自动回到本页渲染 */
  function openFXQ() {
    if (hasInternalMode()) {
      try {
        window.MgBridge.openInternal(FXQ_URL);
        toast('正在打开记录站，导出后会自动接住并返回');
        return;
      } catch (e) {}
    }
    // 非 APK 环境（PWA / 单文件版）才回落到新开标签
    var win = null;
    try { win = window.open(FXQ_URL, '_blank', 'noopener,noreferrer'); } catch (e) {}
    if (!win) {
      try { location.href = FXQ_URL; } catch (e) {}
    }
    try { sessionStorage.setItem('mg-fxq-opened', '1'); } catch (e) {}
    toast('已打开记录站，导出 JSON 后切回本页');
  }

  function showBackBar() {
    $('#backBar').classList.add('show');
  }
  function hideBackBar() {
    $('#backBar').classList.remove('show');
    try { sessionStorage.removeItem('mg-fxq-opened'); } catch (e) {}
  }

  // 从外部标签切回来时，主动把「接住文件」的入口递到手边
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState !== 'visible') return;
    var flag = null;
    try { flag = sessionStorage.getItem('mg-fxq-opened'); } catch (e) {}
    if (flag) showBackBar();
  });

  /**
   * 处理 Web Share Target(GET) 带来的 ?text= / ?url= / ?title=
   * 只有以 { 或 [ 开头的才当 JSON 直接导入；其余（含祈愿链接）
   * 一律放进粘贴框由用户确认，绝不自动请求、绝不回传授权链接。
   */
  function handleShareParams() {
    var q;
    try { q = new URLSearchParams(location.search); } catch (e) { return; }
    if (!q || !location.search) { return; }

    var tab = q.get('tab');
    if (tab && ['home', 'pools', 'records', 'me'].indexOf(tab) >= 0) switchTab(tab);

    var text = (q.get('text') || '').trim();
    var title = (q.get('title') || '').trim();
    var url = (q.get('url') || '').trim();
    var candidate = text || url || title;
    if (!candidate) return;

    switchTab('me');
    if (candidate.charAt(0) === '{' || candidate.charAt(0) === '[') {
      var ok = ingest(candidate, false);
      if (ok) {
        // 清掉 query，避免刷新/返回时重复导入同一份分享内容
        try { history.replaceState(null, '', location.pathname); } catch (e) {}
        hideBackBar();
      }
    } else {
      $('#pasteBox').value = candidate;
      $('#pasteCard').style.display = '';
      $('#pasteCard').scrollIntoView({ behavior: 'smooth', block: 'center' });
      toast('收到分享内容，确认是 JSON 再点解析');
    }
  }

  /* ---------- 事件 ---------- */
  function switchTab(name) {
    $$('.page').forEach(function (p) { p.classList.toggle('active', p.id === 'page-' + name); });
    $$('.tabbar button').forEach(function (b) { b.classList.toggle('on', b.dataset.tab === name); });
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }

  $$('.tabbar button').forEach(function (b) {
    b.addEventListener('click', function () { switchTab(b.dataset.tab); });
  });
  $$('[data-goto]').forEach(function (b) {
    b.addEventListener('click', function () { switchTab(b.dataset.goto); });
  });
  $('#sheetMask').addEventListener('click', function (e) { if (e.target === this) closeSheet(); });

  $('#btnGoFXQ').addEventListener('click', openFXQ);
  $('#btnGoFXQHome').addEventListener('click', openFXQ);
  // 原生 APK 模式下把按钮文案改成「内嵌」语义，不再提供系统浏览器入口
  if (hasInternalMode()) {
    var go = $('#btnGoFXQ');
    if (go) go.textContent = '🌐 前往记录站取数（APK 内）';
  }
  // 战绩同步入口只在原生 APK 里出现（PWA 没有对应的原生能力）
  if (window.MgBridge && typeof window.MgBridge.openRecordSync === 'function') {
    var sw = $('#syncWrap'), sb = $('#btnRecordSync');
    if (sw) sw.style.display = 'block';
    if (sb) sb.addEventListener('click', function () { window.MgBridge.openRecordSync(); });
  }
  $('#backImport').addEventListener('click', function () {
    hideBackBar(); switchTab('me');
    setTimeout(function () { $('#btnPick').scrollIntoView({ behavior: 'smooth', block: 'center' }); }, 120);
  });
  $('#btnPick').addEventListener('click', function () { hideBackBar(); $('#fileInput').click(); });
  $('#fileInput').addEventListener('change', function (e) {
    readFile(e.target.files && e.target.files[0]); e.target.value = '';
  });
  $('#btnPaste').addEventListener('click', function () {
    var c = $('#pasteCard'); c.style.display = c.style.display === 'none' ? '' : 'none';
    if (c.style.display !== 'none') { $('#pasteBox').focus(); $('#pasteCard').scrollIntoView({ behavior: 'smooth', block: 'center' }); }
  });
  $('#btnPasteCancel').addEventListener('click', function () { $('#pasteCard').style.display = 'none'; });
  $('#btnParsePaste').addEventListener('click', function () {
    var v = $('#pasteBox').value.trim();
    if (!v) { toast('先粘贴 JSON 内容', true); return; }
    ingest(v, false);
  });
  $('#btnReload').addEventListener('click', function () { switchTab('me'); $('#pasteCard').style.display = ''; $('#pasteBox').focus(); });
  $('#btnDemo').addEventListener('click', loadDemo);
  $('#btnDemoHome').addEventListener('click', loadDemo);
  function loadDemo() {
    ingest(demoJson(), true);
    state.meta.exportApp = '演示数据'; state.meta.version = 'v3.0 (演示)';
    save(); renderAll(); toast('已载入三游戏演示记录，米家三件套齐了 🌙');
  }

  $('#btnClear').addEventListener('click', function () {
    sheet('<h3>清空本机记录？</h3><div class="tiny">这会删除保存在这个浏览器里的全部祈愿记录，无法恢复。建议先导出备份。</div>' +
      '<div class="btn-row" style="margin-top:16px"><button class="btn small" id="clrCancel">取消</button>' +
      '<button class="btn small danger" id="clrOk">确认清空</button></div>');
    $('#clrCancel').onclick = closeSheet;
    $('#clrOk').onclick = function () {
      state.records = []; state.groups = []; state.analysis = null; state.activeGroup = 0;
      store.clear(); renderAll(); closeSheet(); toast('已清空');
    };
  });

  $('#btnExport').addEventListener('click', function () {
    try {
      var txt = MG.exportUigf(state.records, state.meta);
      var blob = new Blob([txt], { type: 'application/json;charset=utf-8' });
      var url = URL.createObjectURL(blob);
      var a = document.createElement('a');
      a.href = url; a.download = 'UIGF-v4-' + new Date().toISOString().slice(0, 10) + '.json';
      document.body.appendChild(a); a.click();
      setTimeout(function () { URL.revokeObjectURL(url); a.remove(); }, 1000);
      toast('已导出，去「下载」目录找文件');
    } catch (e) { toast('导出失败：' + e.message, true); }
  });

  $('#groupChips').addEventListener('click', function (e) {
    var b = e.target.closest('[data-group]'); if (!b) return;
    state.activeGroup = Number(b.dataset.group); state.recLimit = 200;
    renderAll();
  });

  // 点三游戏覆盖格 → 去看对应取数路径（尤其绝区零需要电脑端导出）
  $('#gameCoverage').addEventListener('click', function (e) {
    var t = e.target.closest('[data-trio]'); if (!t) return;
    switchTab('me');
    setTimeout(function () {
      var g = $('#gameGuide');
      if (g) { g.scrollIntoView({ behavior: 'smooth', block: 'center' }); }
    }, 140);
  });

  $('#upName').addEventListener('input', function (e) {
    state.upName = e.target.value.trim(); save(); state.analysis = MG.analyze(currentRecords(), state.upName); renderUpResult();
  });
  $('#upName').value = state.upName;

  $('#recAll').addEventListener('click', function () { state.recFilter = 'all'; state.recLimit = 200; renderRecords(); });
  $('#rec5').addEventListener('click', function () { state.recFilter = '5'; state.recLimit = 200; renderRecords(); });
  $('#rec4').addEventListener('click', function () { state.recFilter = '4'; state.recLimit = 200; renderRecords(); });
  $('#recMore').addEventListener('click', function () { state.recLimit += 200; renderRecords(); });

  $('#themeSel').addEventListener('change', function (e) { state.theme = e.target.value; applyTheme(); save(); });
  $('#btnHowInstall').addEventListener('click', showInstallHelp);
  $('#btnInstall').addEventListener('click', function () {
    if (deferredPrompt) { deferredPrompt.prompt(); deferredPrompt.userChoice.then(function () { deferredPrompt = null; $('#installBar').classList.remove('show'); }); }
    else showInstallHelp();
  });

  /* ---------- 顶栏一言 ---------- */
  var quoteUuid = '';
  // 原生 APK 由 MgBridge 请求后回调；PWA 直接 fetch。都只收中文句子。
  window.__hitokoto = function (raw) {
    try {
      var d = typeof raw === 'string' ? JSON.parse(raw) : raw;
      var text = (d && d.hitokoto ? String(d.hitokoto) : '').trim();
      if (!text || !/[\u4e00-\u9fff]/.test(text)) return;   // 只要中文
      var from = (d.from ? String(d.from) : '').trim();
      var who = (d.from_who ? String(d.from_who) : '').trim();
      var src = from ? (who && who !== from ? from + ' · ' + who : from) : (who || '一言');
      $('#quoteText').textContent = text;
      $('#quoteFrom').textContent = src;
      quoteUuid = d.uuid ? String(d.uuid) : '';
    } catch (e) {}
  };
  function requestHitokoto() {
    var url = 'https://v1.hitokoto.cn/?encode=json&charset=utf-8&max_length=30'
      + '&c=a&c=b&c=c&c=d&c=e&c=f&c=g&c=h&c=i&c=k&c=l';
    if (window.MgBridge && typeof window.MgBridge.hitokoto === 'function') {
      try { window.MgBridge.hitokoto(); } catch (e) {}
    } else if (window.fetch) {
      // 公益性接口，失败静默保留离线兜底句；QPS 2，不轮询
      fetch(url).then(function (r) { return r.json(); })
        .then(window.__hitokoto).catch(function () {});
    }
  }
  $('#quoteBox').addEventListener('click', function () {
    if (quoteUuid) window.open('https://hitokoto.cn?uuid=' + encodeURIComponent(quoteUuid), '_blank');
    else requestHitokoto();   // 离线兜底句时点一下重试
  });
  requestHitokoto();

  /* ---------- 启动 ---------- */
  /** 旧版把结构化 date 截断成 '{"year":2026,"month'，界面上会直接显示这串 JSON */
  function sanitizeTimes() {
    var n = 0;
    for (var i = 0; i < state.records.length; i++) {
      var t = state.records[i].time;
      if (typeof t === 'string' && t.charAt(0) === '{') { state.records[i].time = MG.normTime(t); n++; }
      else if (typeof t === 'object') { state.records[i].time = MG.normTime(t); n++; }
    }
    return n;
  }

  store.get(function (saved) {
    if (saved && saved.records && saved.records.length) {
      state.records = saved.records;
      state.meta = saved.meta || {};
      state.theme = saved.theme || 'auto';
      state.upName = saved.upName || '';
      var fixed = sanitizeTimes();
      if (fixed) { save(); toast('已修复 ' + fixed + ' 条旧记录的时间显示，建议重新同步一次以恢复完整时间'); }
      rebuildGroups();
      $('#upName').value = state.upName;
    }
    applyTheme(); renderAll(); initSW();
    // 桌面快捷方式 / PWA shortcut / 系统分享目标落地
    handleShareParams();
    // 原生 APK：壳已经接住文件时，页面一就绪就自动渲染
    setTimeout(drainPending, 260);
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'visible') drainPending();
    });
  });
})();
