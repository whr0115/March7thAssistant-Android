/* 星历 —— 纯逻辑层（无 DOM 依赖，可单独测试）
   兼容 UIGF v2.0/v2.1/v2.2/v2.3/v3.0、SRGF v1.0、UIGF v4.0~v4.2
   注意：UIGF 规范明确要求 time 原样保留为字符串，不得转换成 Date，
   否则设备时区与服务器时区不一致时会产生错位。这里全程按字符串处理。 */
(function (root) {
  'use strict';

  var GAME_NAME = {
    hk4e: '原神', genshin: '原神', gi: '原神',
    hkrpg: '星穹铁道', hsr: '星穹铁道', srgf: '星穹铁道',
    nap: '绝区零', zzz: '绝区零'
  };
  var GAME_ORDER = ['hk4e', 'hkrpg', 'nap'];

  // 仅对能确定的卡池类型给出中文名；未知类型原样显示，避免误导
  var POOL_NAME = {
    hk4e: {
      '100': '新手祈愿', '200': '常驻祈愿',
      '301': '角色活动祈愿', '400': '角色活动祈愿·2',
      '302': '武器活动祈愿', '500': '集录祈愿'
    },
    hkrpg: { '1': '常驻跃迁', '2': '新手跃迁', '11': '角色活动跃迁', '12': '光锥活动跃迁' },
    // UIGF v4 nap 标准枚举 1/2/3/5；102/103 是 2.5 版本后官方 API 新增的复刻频道，
    // 部分导出工具会直接写这两个值，UIGF v4.2 尚未收录，这里一并认下避免被当成「卡池 102」
    nap: {
      '1': '常驻频段', '2': '独家频段', '3': '音擎频段', '5': '邦布频段',
      '102': '独家重映', '103': '音擎回响'
    }
  };

  // UIGF v3.0 规定：gacha_type 400 与 301 共用保底，统一归到 uigf_gacha_type 301
  var POOL_MERGE = { '400': '301' };
  var LIMITED_POOLS = {
    hk4e: ['301', '302', '500'],
    hkrpg: ['11', '12'],
    nap: ['2', '3', '102', '103']
  };

  /**
   * 把战绩接口的结构化 date 对象（{year,month,day,hour,minute,second}）拼成 UIGF 时间串。
   * 不转 Date、不做时区换算：字段名本身就是 UTC+8 语义，逐位拼接即可。
   */
  function timeFromObject(o) {
    if (!o || typeof o !== 'object' || !Number(o.year)) return '';
    var p = function (v, w) { var s = String(Math.max(0, Math.floor(Number(v) || 0)));
      while (s.length < (w || 2)) s = '0' + s; return s; };
    return p(o.year, 4) + '-' + p(o.month || 1) + '-' + p(o.day || 1) + ' '
      + p(o.hour || 0) + ':' + p(o.minute || 0) + ':' + p(o.second || 0);
  }

  /** 兼容残缺的 JSON 时间串（旧版把对象 toString 后截断成 '{"year":2026,"month'） */
  function timeFromBrokenJson(s) {
    var y = /"year"\s*:\s*(\d{4})/.exec(s), mo = /"month"\s*:\s*(\d{1,2})/.exec(s);
    if (!y) return '';
    return timeFromObject({ year: y[1], month: mo ? mo[1] : 1, day: 1 });
  }

  function normTime(t) {
    if (t === null || t === undefined) return '';
    if (typeof t === 'object') return timeFromObject(t);
    var s = String(t).trim();
    if (s.charAt(0) === '{') {
      try { var o = JSON.parse(s); if (o && typeof o === 'object') return timeFromObject(o); }
      catch (e) { return timeFromBrokenJson(s); }
      return timeFromBrokenJson(s);
    }
    return s.replace('T', ' ').trim();
  }
  function str(v) { return v === null || v === undefined ? '' : String(v); }
  function cmpId(a, b) {
    var x = str(a), y = str(b);
    if (x.length !== y.length) return x.length - y.length;
    return x < y ? -1 : x > y ? 1 : 0;
  }
  function cmpTime(a, b) {
    var x = normTime(a), y = normTime(b);
    if (x === y) return 0;
    return x < y ? -1 : 1;
  }
  function poolKeyOf(r) {
    var t = str(r.uigfGachaType || r.gachaType);
    // 老格式没有 uigf_gacha_type，原神 400 需手动归并
    if (r.game === 'hk4e' && !r.uigfGachaType) t = POOL_MERGE[t] || t;
    return t || 'other';
  }
  function poolLabel(game, key) {
    return (POOL_NAME[game] && POOL_NAME[game][key]) || ('卡池 ' + key);
  }

  function oneRecord(raw, ctx) {
    if (!raw || typeof raw !== 'object') return null;
    var rank = str(raw.rank_type || raw.rank || raw.rarity);
    return {
      game: ctx.game, uid: ctx.uid, lang: ctx.lang, timezone: ctx.timezone,
      gachaType: str(raw.gacha_type || raw.gachaType),
      uigfGachaType: str(raw.uigf_gacha_type || raw.uigfGachaType),
      gachaId: str(raw.gacha_id),
      itemId: str(raw.item_id || raw.itemId),
      name: str(raw.name || raw.item_name),
      itemType: str(raw.item_type || raw.itemType),
      rank: rank,
      time: normTime(raw.time),
      id: str(raw.id),
      count: Number(raw.count || 1) || 1
    };
  }

  function detectVersion(doc) {
    var info = (doc && doc.info) || {};
    if (info.version) return { version: str(info.version), family: 'uigf4', info: info };
    if (info.srgf_version) return { version: str(info.srgf_version), family: 'srgf', info: info };
    if (info.uigf_version) return { version: str(info.uigf_version), family: 'legacy', info: info };
    return { version: '未知', family: 'auto', info: info };
  }

  function gameOf(key, doc) {
    if (GAME_NAME[key]) return GAME_NAME[key] === '原神' ? 'hk4e'
      : GAME_NAME[key] === '星穹铁道' ? 'hkrpg' : 'nap';
    // v4 允许未来新增游戏分区，原样保留 key
    return key;
  }

  /**
   * 把任意 UIGF / SRGF / 裸记录数组解析成标准记录数组
   * @returns { records, version, family, groups, warnings }
   */
  function parse(textOrObj) {
    var doc = typeof textOrObj === 'string' ? JSON.parse(textOrObj) : textOrObj;
    var warnings = [];
    var meta = detectVersion(doc);
    var out = [];

    function pushList(list, ctx) {
      if (!Array.isArray(list)) return;
      for (var i = 0; i < list.length; i++) {
        var r = oneRecord(list[i], ctx);
        if (r && (r.gachaType || r.rank || r.name)) out.push(r);
      }
    }

    if (Array.isArray(doc)) {
      // 裸记录数组
      pushList(doc, { game: 'hk4e', uid: '', lang: '', timezone: '' });
      warnings.push('这是裸记录数组，按原神处理');
    } else if (doc && typeof doc === 'object') {
      var info = meta.info;
      // 老格式 / SRGF：根级 list
      if (Array.isArray(doc.list)) {
        // 老版 UIGF 是原神单游戏；SRGF 是星铁单游戏（v4 不再向下兼容）
        pushList(doc.list, {
          game: meta.family === 'srgf' ? 'hkrpg' : 'hk4e',
          uid: str(info.uid), lang: str(info.lang),
          timezone: info.region_time_zone !== undefined ? info.region_time_zone : ''
        });
      }
      // v4：按游戏分区 → 每个分区是按 UID 分组的数组
      var keys = Object.keys(doc).filter(function (k) {
        return k !== 'info' && k !== 'list' && Array.isArray(doc[k]);
      });
      for (var k = 0; k < keys.length; k++) {
        var gk = keys[k];
        var sections = doc[gk];
        for (var s = 0; s < sections.length; s++) {
          var sec = sections[s];
          if (!sec || typeof sec !== 'object') continue;
          pushList(Array.isArray(sec) ? sec : sec.list, {
            game: gk, uid: str(sec.uid), lang: str(sec.lang),
            timezone: sec.timezone !== undefined ? sec.timezone : ''
          });
        }
      }
      // 兜底：某些工具把 list 放在 hk4e 下但结构略不同，递归捞一遍
      if (!out.length) {
        (function walk(node, depth) {
          if (depth > 4 || !node || typeof node !== 'object') return;
          if (Array.isArray(node)) {
            if (node.length && node[0] && typeof node[0] === 'object' &&
                ('gacha_type' in node[0] || 'rank_type' in node[0])) {
              pushList(node, { game: 'hk4e', uid: str(info.uid), lang: str(info.lang), timezone: '' });
            } else {
              for (var i = 0; i < node.length; i++) walk(node[i], depth + 1);
            }
            return;
          }
          for (var key in node) if (Object.prototype.hasOwnProperty.call(node, key)) walk(node[key], depth + 1);
        })(doc, 0);
        if (out.length) warnings.push('使用了宽松解析，部分账号/游戏信息可能缺失');
      }
    }

    if (!out.length) throw new Error('没找到祈愿记录。请确认文件是 UIGF / SRGF 的 JSON，或改用「粘贴文本」导入。');

    // 去重（按 id；无 id 时按 时间+名称+物品ID）
    var seen = Object.create(null), dedup = [];
    for (var i = 0; i < out.length; i++) {
      var r = out[i];
      var key = r.id ? 'id:' + r.id : 'raw:' + r.time + '|' + r.name + '|' + r.itemId + '|' + r.gachaType;
      if (seen[key]) continue;
      seen[key] = 1; dedup.push(r);
    }
    if (dedup.length < out.length) warnings.push('已合并 ' + (out.length - dedup.length) + ' 条重复记录');

    // 时间升序（字符串比较，不转 Date）
    dedup.sort(function (a, b) { return cmpTime(a.time, b.time) || cmpId(a.id, b.id); });

    // 按 游戏+UID 分组
    var groupMap = Object.create(null), groups = [];
    for (var j = 0; j < dedup.length; j++) {
      var rec = dedup[j];
      var gkey = rec.game + '|' + rec.uid;
      if (!groupMap[gkey]) {
        groupMap[gkey] = { key: gkey, game: rec.game, uid: rec.uid, label: '', records: [] };
        groups.push(groupMap[gkey]);
      }
      groupMap[gkey].records.push(rec);
    }
    for (var m = 0; m < groups.length; m++) {
      var gp = groups[m];
      gp.label = (GAME_NAME[gp.game] || gp.game) + (gp.uid ? ' · ' + gp.uid : '');
    }
    groups.sort(function (a, b) {
      var ai = GAME_ORDER.indexOf(a.game), bi = GAME_ORDER.indexOf(b.game);
      if (ai !== bi) return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi);
      return a.uid.localeCompare(b.uid);
    });

    return {
      records: dedup, groups: groups,
      version: meta.version, family: meta.family,
      warnings: warnings,
      exportApp: str(meta.info.export_app), exportTime: str(meta.info.export_time)
    };
  }

  function pad2(n) { return n < 10 ? '0' + n : String(n); }
  function fmtCount(n) { return Number(n || 0).toLocaleString('zh-CN'); }
  function pct(a, b) { return b ? (a / b * 100) : 0; }
  function fixed(n, d) { return Number(n || 0).toFixed(d === undefined ? 1 : d); }

  /** 计算单个（游戏+UID+卡池）视图的保底与统计 */
  function analyze(records, upName) {
    var byPool = Object.create(null), pools = [];
    var total = records.length, r5 = 0, r4 = 0, r3 = 0, other = 0;

    for (var i = 0; i < total; i++) {
      var r = records[i];
      var pk = poolKeyOf(r);
      if (!byPool[pk]) {
        byPool[pk] = { key: pk, label: poolLabel(r.game, pk), game: r.game, items: [] };
        pools.push(byPool[pk]);
      }
      byPool[pk].items.push(r);
      if (r.rank === '5') r5++;
      else if (r.rank === '4') r4++;
      else if (r.rank === '3') r3++;
      else other++;
    }

    var fiveStars = [], fourStars = [];
    for (var p = 0; p < pools.length; p++) {
      var pool = pools[p], items = pool.items, last5 = 0, last4 = 0;
      pool.total = items.length;
      pool.five = []; pool.four = [];
      pool.p5 = 0; pool.p4 = 0; pool.r3 = 0;
      for (var q = 0; q < items.length; q++) {
        var it = items[q];
        if (it.rank === '5') {
          var gap = q + 1 - last5;
          pool.five.push({ index: q + 1, gap: gap, name: it.name, time: it.time, id: it.id });
          fiveStars.push({ pool: pool.label, game: it.game, name: it.name, time: it.time, gap: gap });
          last5 = q + 1;
        } else if (it.rank === '4') {
          pool.four.push({ index: q + 1, gap: q + 1 - last4, name: it.name, time: it.time });
          fourStars.push({ pool: pool.label, name: it.name, time: it.time });
          last4 = q + 1;
        } else if (it.rank === '3') pool.r3++;
      }
      pool.pity5 = items.length - last5;   // 距上次五星已垫抽数
      pool.pity4 = items.length - last4;
      pool.avg5 = pool.five.length ? pool.total / pool.five.length : 0;
      pool.gaps5 = pool.five.map(function (x) { return x.gap; });
      pool.maxGap5 = pool.gaps5.length ? Math.max.apply(null, pool.gaps5) : 0;
      pool.minGap5 = pool.gaps5.length ? Math.min.apply(null, pool.gaps5) : 0;
      pool.avg4 = pool.four.length ? pool.total / pool.four.length : 0;
      pool.isLimited = (LIMITED_POOLS[pool.game] || []).indexOf(pool.key) >= 0;
    }
    pools.sort(function (a, b) { return b.total - a.total; });

    fiveStars.sort(function (a, b) { return cmpTime(b.time, a.time); });
    fourStars.sort(function (a, b) { return cmpTime(b.time, a.time); });

    // 月度（按 time 前 7 位取，纯字符串）
    var monthMap = Object.create(null), months = [];
    for (var t = 0; t < total; t++) {
      var mk = records[t].time.slice(0, 7) || '未知';
      if (!monthMap[mk]) { monthMap[mk] = { key: mk, total: 0, r5: 0, r4: 0 }; months.push(monthMap[mk]); }
      monthMap[mk].total++;
      if (records[t].rank === '5') monthMap[mk].r5++;
      if (records[t].rank === '4') monthMap[mk].r4++;
    }
    months.sort(function (a, b) { return a.key < b.key ? 1 : -1; });

    // UP 判定：只对最近一次五星做名称匹配，跨期卡池请自行判断
    var upResult = null;
    if (upName && fiveStars.length) {
      var last = fiveStars[0];
      upResult = {
        hit: last.name.indexOf(upName) >= 0 || upName.indexOf(last.name) >= 0,
        name: last.name, up: upName, time: last.time, pool: last.pool
      };
    }

    return {
      total: total, r5: r5, r4: r4, r3: r3, other: other,
      rate5: pct(r5, total), rate4: pct(r4, total), rate3: pct(r3, total),
      first: total ? records[0].time : '', last: total ? records[total - 1].time : '',
      avg5: r5 ? total / r5 : 0,
      pools: pools, fiveStars: fiveStars, fourStars: fourStars, months: months,
      upResult: upResult,
      // 娱乐向参考：角色活动池含保底的五星综合期望约 62 抽
      luck: r5 ? (total / r5 < 62 ? '偏欧' : total / r5 > 75 ? '偏非' : '平稳') : '—'
    };
  }

  /** 导出为 UIGF v4 结构（便于再导回其它工具） */
  function exportUigf(records, meta) {
    var byGameUid = Object.create(null);
    for (var i = 0; i < records.length; i++) {
      var r = records[i];
      var g = r.game, key = g + '|' + r.uid;
      if (!byGameUid[key]) byGameUid[key] = { uid: r.uid, timezone: Number(r.timezone) || 0, lang: r.lang || 'zh-cn', list: [] };
      byGameUid[key].list.push({
        uigf_gacha_type: r.uigfGachaType || (r.game === 'hk4e' ? (POOL_MERGE[r.gachaType] || r.gachaType) : r.gachaType),
        gacha_type: r.gachaType, gacha_id: r.gachaId, item_id: r.itemId,
        count: String(r.count), time: r.time, name: r.name,
        item_type: r.itemType, rank_type: r.rank, id: r.id
      });
    }
    var doc = {
      info: {
        export_timestamp: Math.floor(Date.now() / 1000),
        export_app: '星历', export_app_version: '1.0.0', version: 'v4.0'
      }
    };
    Object.keys(byGameUid).forEach(function (key) {
      var game = key.split('|')[0];
      if (!doc[game]) doc[game] = [];
      var s = byGameUid[key];
      s.list.sort(function (a, b) { return cmpTime(a.time, b.time) || cmpId(a.id, b.id); });
      doc[game].push(s);
    });
    return JSON.stringify(doc);
  }

  /** 各游戏 / 卡池的五星硬保底抽数（用于进度条上限，不参与概率推断） */
  function pityCap(pool) {
    if (pool.game === 'hk4e') return (pool.key === '302' || pool.key === '500') ? 80 : 90;
    if (pool.game === 'hkrpg') return pool.key === '12' ? 80 : 90;
    // 绝区零：音擎频段(3/103) 与邦布频段(5) 80 抽，独家/常驻/独家重映 90 抽
    if (pool.game === 'nap') return (pool.key === '3' || pool.key === '5' || pool.key === '103') ? 80 : 90;
    return 90;
  }

  var api = {
    parse: parse, analyze: analyze, exportUigf: exportUigf,
    poolKeyOf: poolKeyOf, poolLabel: poolLabel, pityCap: pityCap, normTime: normTime,
    fmtCount: fmtCount, pct: pct, fixed: fixed, pad2: pad2,
    GAME_NAME: GAME_NAME, POOL_NAME: POOL_NAME
  };
  root.MG = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
