// 抖音直播 · 列表能力（脚本源）
//
// 为什么是脚本而不是声明式配置（判据见《砚听-声明式源》§27.8）：
//   1. 推荐 `webcast/feed/` 要一整套浏览器指纹参数（`browser_name` / `os_name` / `screen_*` 那 15 个），
//      少一个就 400 —— 配置表达不了「公共参数组」；
//   2. 分区树与分区首屏**没有可用接口**（`partition/detail/header/` 连页面自己打都回 10011），
//      只能读分区页 SSR：整页要先 `\"`→`"`、`\u0026`→`&` 反转义，再按 `"room":{"id_str":"` 切块，
//      配置做不了「一条 HTML → 正则切块」；
//   3. 分区翻页与搜索**必须由页面自己的 XHR 发**（`live.douyin.com` 的 `sdk-glue` 会给 XHR 补
//      `a_bogus` / `msToken`；页面外裸放：搜索回 543 字节 `verify_check`、翻页回 `status_code:0` 空列表）。
//
// 所以四段都写在这里。取流 / 弹幕 / 关注 / 批量状态仍是手写 DouyinLiveSource
// （Kotlin 侧把同 id 手写源当 base 转发），一行未动。
//
// 取数两条路，**按接口区分，不能混**：
//   - `__vgFetch`（原生 OkHttp，不吃 CORS、自动带登录 Cookie）：feed 与两份 SSR 页面。
//     实测匿名可打，feed 回 `status_code:0` + 20 条；
//   - 页面内 `XMLHttpRequest`（借 sdk-glue 现签）：搜索与分区翻页。**不能用 `__vgFetch`**。
//
// 注意：JsRunner 每次调用都重新注入这份脚本，所以模块级状态（缓存）只在**一次调用内**有效，
// 跨调用不能指望 `this._xxx` 还留着 —— 页面 HTML 每次都重新拉，不搞 TTL 缓存。

var VG = {
  _UA: 'Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36',
  // 分区页 SSR 按 UA 分支渲染：桌面 Chrome 拿到整页（含 roomsData），移动 UA 只有壳页
  _PAGE_UA: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36',
  _BASE: 'https://live.douyin.com',
  // secsdk 是异步起来的：页面刚 finished 就发 XHR 不会被签名，实测要等 2.5s
  // （装载器的 page 就是 `live.douyin.com/category/4_101` —— 站内少数「整页放行」的入口）
  _SIGN_WAIT: 2600,
  _warmed: false,

  // feed / 翻页共用的指纹：逐项都是实测「缺了就回空或 400」的
  _FP: [
    ['aid', '6383'],
    ['app_name', 'douyin_web'],
    ['live_id', '1'],
    ['device_platform', 'web'],
    ['language', 'zh-CN'],
    ['enter_from', 'link_share'],
    ['cookie_enabled', 'true'],
    ['screen_width', '1440'],
    ['screen_height', '900'],
    ['browser_language', 'zh-CN'],
    ['browser_platform', 'Linux x86_64'],
    ['browser_name', 'Chrome'],
    ['browser_version', '134.0.0.0'],
    ['os_name', 'Linux'],
    ['os_version', 'aarch64'],
  ],

  _h: function () {
    return {
      'User-Agent': this._UA,
      'Referer': 'https://live.douyin.com/',
      'Accept': 'application/json, text/plain, */*',
    };
  },

  _ph: function () {
    return {
      'User-Agent': this._PAGE_UA,
      'Referer': 'https://live.douyin.com/',
      'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
      'Accept-Language': 'zh-CN,zh;q=0.9',
    };
  },

  // 公共参数拼成 query（值都走 encodeURIComponent，`Linux x86_64` 里的空格不编码会 400）
  _qs: function (pairs) {
    var out = [];
    for (var i = 0; i < pairs.length; i++) {
      out.push(pairs[i][0] + '=' + encodeURIComponent(String(pairs[i][1])));
    }
    return out.join('&');
  },

  // 「3000+」/「7万+」/「1.2亿」→ 数字；解析不出回 0（不编数）
  _num: function (raw) {
    var s = String(raw === undefined || raw === null ? '' : raw).trim();
    if (!s) return 0;
    var mult = 1;
    if (s.slice(-1) === '亿') { mult = 100000000; s = s.slice(0, -1); }
    else if (s.slice(-1) === '万') { mult = 10000; s = s.slice(0, -1); }
    var m = s.match(/\d+(\.\d+)?/);
    if (!m) return 0;
    return Math.round(parseFloat(m[0]) * mult) || 0;
  },

  // `{url_list:[...]}` 的第一条
  _url0: function (o) {
    var a = o && o.url_list;
    return (a && a[0]) || '';
  },

  // 人气：`room_view_stats.display_value` 优先，再 `user_count_str`（可能带「万」），最后 `stats.user_count_str`
  _online: function (room) {
    var direct = Number((room.room_view_stats || {}).display_value || 0) || 0;
    if (direct > 0) return direct;
    var one = this._num(room.user_count_str);
    if (one > 0) return one;
    return this._num((room.stats || {}).user_count_str);
  },

  // ---------- 取数 ----------

  async _json(url, opts) {
    var text = await __vgFetch(url, opts || { headers: this._h(), timeoutMs: 20000 });
    if (!text) throw new Error('空回包（未登录或被风控）');
    try {
      return JSON.parse(text);
    } catch (e) {
      throw new Error('不是 JSON（' + String(text).slice(0, 100) + '）');
    }
  },

  async _html(url) {
    var text = await __vgFetch(url, { headers: this._ph(), timeoutMs: 25000 });
    if (!text) throw new Error('页面为空 ' + url);
    return text;
  },

  // 页面自己的 XHR 才带签名。第一次调用前先等 sdk-glue 起来（同一次注入内只等一次）
  async _ready() {
    if (this._warmed) return;
    this._warmed = true;
    await new Promise(function (ok) { setTimeout(ok, VG._SIGN_WAIT); });
  },

  _xhr: function (url) {
    return new Promise(function (ok, no) {
      var x = new XMLHttpRequest();
      x.open('GET', url, true);
      x.withCredentials = true;
      x.timeout = 20000;
      x.onload = function () {
        if (x.status >= 200 && x.status < 300) ok(x.responseText || '');
        else no(new Error('HTTP ' + x.status));
      };
      x.onerror = function () { no(new Error('网络错误')); };
      x.ontimeout = function () { no(new Error('超时')); };
      x.send();
    });
  },

  // 借页面签名的 XHR，回解析好的 JSON；非 0 status_code（verify_check / 10011）一律抛错，
  // 让上层转手写源，不假装「没结果」
  async _signedJson(url) {
    await this._ready();
    var text = await this._xhr(url);
    var root;
    try {
      root = JSON.parse(text);
    } catch (e) {
      throw new Error('签名回包不是 JSON（' + String(text).slice(0, 80) + '）');
    }
    var code = root.status_code;
    if (code !== undefined && code !== 0) {
      throw new Error('status_code=' + code + '（未签名或风控）');
    }
    return root;
  },

  // ---------- 解析 ----------

  // SSR 里这段 JSON 是被转义成字符串塞进 `self.__pace_f.push([1,"…"])` 的：
  // `\"` → `"`、`\u0026` → `&`（封面 URL 的 query 分隔符就是它）。
  // **必须整页 decode 再找锚点**：转义态里键名长这样 `\"categoryData\"`，
  // `"categoryData"` 这个子串在转义态里根本不存在。
  _dec: function (html) {
    return String(html || '').replace(/\\"/g, '"').replace(/\\u0026/g, '&');
  },

  // 一级分区：`{"partition":{"id_str":"103","type":4,"title":"游戏"` —— 只要 type:4 那层。
  // 二级（type:1）是**固定壳**：抓 4_101 / 4_103 / 4_104 / 4_108 与首页，`sub_partition` 都是同一批
  // 游戏分类，所以只做一级，不画错的二级 chip。
  _areasOf: function (html) {
    var all = this._dec(html);
    var at = all.indexOf('"categoryData"');
    if (at < 0) return [];
    var zone = all.slice(at, at + 60000);
    var re = /"partition":\{"id_str":"(\d+)","type":4,"title":"([^"]+)"/g;
    var seen = {};
    var out = [];
    var m;
    while ((m = re.exec(zone)) !== null) {
      var id = '4_' + m[1];
      if (seen[id]) continue;
      seen[id] = 1;
      out.push({ id: id, name: m[2], parentId: '', group: '' });
    }
    return out;
  },

  // 一条 room 块 → 房间。字段与接接口那条同构（`web_rid` 才是对外房间号）
  _pageRoom: function (blk) {
    var rid = /"web_rid":"(\d+)"/.exec(blk);
    if (!rid) return null;
    var title = /"title":"([^"]*)"/.exec(blk);
    var cover = /"cover":\{"url_list":\["([^"]+)"/.exec(blk);
    var online = /"room_view_stats":\{[^}]*?"display_value":(\d+)/.exec(blk);
    var nick = /"owner":\{"nickname":"([^"]*)"/.exec(blk);
    var uid = /"owner":\{"nickname":"[^"]*","id_str":"(\d+)"/.exec(blk);
    var t = title ? title[1] : '';
    var c = cover ? cover[1] : '';
    if (!t && !c) return null;
    return {
      id: rid[1],
      uid: Number(uid ? uid[1] : 0) || 0,
      title: t,
      anchor: nick ? nick[1] : '',
      avatar: '',
      cover: c,
      online: Number(online ? online[1] : 0) || 0,
      area: '',
      liveStatus: '',
    };
  },

  // 分区页 SSR 的 `roomsData`：一页固定 15 条
  _roomsOfPage: function (html) {
    var all = this._dec(html);
    var at = all.indexOf('"roomsData"');
    if (at < 0) return [];
    var zone = all.slice(at, at + 600000);
    var starts = [];
    var re = /"room":\{"id_str":"/g;
    var m;
    while ((m = re.exec(zone)) !== null) starts.push(m.index);
    var out = [];
    for (var i = 0; i < starts.length; i++) {
      var from = starts[i];
      var to = i + 1 < starts.length ? starts[i + 1] : Math.min(zone.length, from + 20000);
      var r = this._pageRoom(zone.slice(from, to));
      if (r) out.push(r);
    }
    return out;
  },

  // feed 一条：`web_rid` 在顶层，房间对象在 `data`
  _feedRoom: function (it) {
    if (!it) return null;
    var web = String(it.web_rid || '');
    if (!web) return null;
    var d = it.data || {};
    var o = d.owner || {};
    var title = String(d.title || '');
    var cover = this._url0(d.cover);
    if (!title && !cover) return null;
    return {
      id: web,
      uid: Number(o.id_str || 0) || 0,
      title: title,
      anchor: String(o.nickname || ''),
      avatar: this._url0(o.avatar_thumb),
      cover: cover,
      online: this._online(d),
      // feed 里没有可靠分区名（area / category 全空），照实留空，不编一个「热门」
      area: '',
      // feed 的 status / live_status 在在播样本里也是 0，**不能拿来判在播**，按约定留空
      liveStatus: '',
    };
  },

  // 搜索结果一条：直播结果套在 `lives`，视频结果套在 `aweme_info`，两种都认
  _searchRoom: function (it) {
    if (!it) return null;
    var L = it.lives || it.aweme_info || it;
    var a = L.author || it.author || {};
    var id = String(L.aweme_id || L.id_str || it.aweme_id || '');
    if (!id) return null;
    var title = String(L.title || L.desc || it.desc || '');
    var cover = this._url0(L.cover) || this._url0((L.room || {}).cover);
    if (!title && !cover) return null;
    var online = Number((L.stats || {}).total_user || 0) ||
      Number((L.room_view_stats || {}).display_value || 0) || 0;
    return {
      id: id,
      uid: Number(a.uid || a.id_str || 0) || 0,
      title: title,
      anchor: String(a.nickname || ''),
      avatar: this._url0(a.avatar_thumb) || this._url0(a.avatar_larger),
      cover: cover,
      online: online,
      area: String(it.cate_name || L.cate_name || ''),
      liveStatus: 'ON',
    };
  },

  // 分区翻页一条：`data.room[]`，条目可能直接是 room，也可能套一层 `{room:{…}}`
  _partitionRoom: function (it) {
    if (!it) return null;
    var R = it.room || it;
    var web = String(R.web_rid || '');
    if (!web) return null;
    var a = R.owner || {};
    var title = String(R.title || '');
    var cover = this._url0(R.cover);
    if (!title && !cover) return null;
    return {
      id: web,
      uid: Number(a.id_str || 0) || 0,
      title: title,
      anchor: String(a.nickname || ''),
      avatar: this._url0(a.avatar_thumb),
      cover: cover,
      online: Number((R.room_view_stats || {}).display_value || 0) || 0,
      area: '',
      liveStatus: '',
    };
  },

  // ---------- 四段出口 ----------

  // a = {page, size}。feed 是纯随机推荐、没有游标（连打三次 web_rid 交集 0），
  // 所以 page 不参与取数，只按 size 截断；「换一批」由 feed 本身保证，去重交给中间层。
  async liveRecommend(a) {
    var size = a.size > 0 ? Number(a.size) : 20;
    var q = this._qs(this._FP.concat([
      ['action', 'load_more'],
      ['action_type', 'loadmore'],
      ['custom_count', '50'],
      ['maxtime', '0'],
      ['channel', 'channel_pc_web'],
      ['request_tag_from', 'web'],
      ['need_map', '1'],
      ['liveid', '1'],
      ['is_draw', '1'],
      ['inner_from_drawer', '0'],
      ['enter_source', 'web_homepage_hot_web_live_card'],
      ['source_key', 'web_homepage_hot_web_live_card'],
      ['is_ssr', 'true'],
    ]));
    var root = await this._json(this._BASE + '/webcast/feed/?' + q);
    if (Number(root.status_code || 0) !== 0) throw new Error('推荐 status_code=' + root.status_code);
    var arr = root.data || [];
    var out = [];
    for (var i = 0; i < arr.length && out.length < size; i++) {
      var r = this._feedRoom(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },

  // a = {keyword, page, size}。`/aweme/v1/web/live/search/` 页面外裸放回 verify_check，
  // 只有页面自己的 XHR 才带签名，所以走 _signedJson。抖音没有翻页上文，offset = page * size。
  async liveSearch(a) {
    var kw = a.keyword || '';
    if (!kw) return [];
    var size = Math.min(Math.max(Number(a.size) || 20, 1), 30);
    var page = Number(a.page) || 0;
    var url = this._BASE + '/aweme/v1/web/live/search/?device_platform=webapp&aid=6383' +
      '&channel=channel_pc_web&search_channel=aweme_live&keyword=' + encodeURIComponent(kw) +
      '&search_source=switch_tab&offset=' + (page * size) + '&count=' + size +
      '&pc_client_type=1&version_code=170400&version_name=17.4.0' +
      '&cookie_enabled=true&platform=PC&browser_language=zh-CN&browser_platform=Win32' +
      '&browser_name=Chrome&browser_version=138.0.0.0&browser_online=true';
    var root = await this._signedJson(url);
    var arr = root.data || [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._searchRoom(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },

  // {} → 一级 8 个。二级拿不到（sub_partition 是固定壳），所以没有 parentId 非空的行
  async liveAreas() {
    var html = await this._html(this._BASE + '/categorynew/4_101');
    var tops = this._areasOf(html);
    // 解析为空 = 拿到壳页或改版，抛出去让上层转手写源，别把「解析失败」变成「没有分区」
    if (!tops.length) throw new Error('分区树解析为空（HTML ' + html.length + ' 字节）');
    return tops;
  },

  // a = {parentId, areaId, page, size, sort}
  //   第 0 页走分区页 SSR（15 条）；第 1 页起走 `/webcast/web/partition/detail/room/`（页面现签）。
  async liveAreaRooms(a) {
    var key = String(a.parentId || a.areaId || '');
    if (!key) return [];
    if (key.indexOf('4_') !== 0) key = '4_' + key;
    var size = a.size > 0 ? Number(a.size) : 15;
    var page = Number(a.page) || 0;
    if (page > 0) return this._pagedRooms(key, page, size);
    var html = await this._html(this._BASE + '/categorynew/' + key);
    var rooms = this._roomsOfPage(html);
    if (!rooms.length) throw new Error('分区 ' + key + ' 首屏解析为空（HTML ' + html.length + ' 字节）');
    return rooms.slice(0, size);
  },

  // 分区翻页。接口本身在 web 端还能用，但参数写法有三四种历史版本、**没有真机样本能定稿**，
  // 所以按顺序试，谁先回房间就返回谁；全不回就抛错 —— 中间层当「到底」，不拿假房间凑页。
  async _pagedRooms(key, page, size) {
    var num = key.indexOf('4_') === 0 ? key.slice(2) : key;
    var variants = [
      [['partition', key], ['partition_type', '4']],
      [['partition', key], ['partition_type', '4'], ['sub_partition', '0']],
      [['partition', num], ['partition_type', '4']],
      [['partition', num], ['partition_type', '4'], ['sub_partition', '0']],
      [['partition_id', num], ['partition_type', '4']],
      [['partition', key], ['type', '4']],
    ];
    var n = Math.min(Math.max(size, 1), 30);
    for (var i = 0; i < variants.length; i++) {
      var q = this._qs(this._FP.concat(variants[i]).concat([
        ['count', String(n)],
        ['offset', String(page * n)],
      ]));
      var root;
      try {
        root = await this._signedJson(this._BASE + '/webcast/web/partition/detail/room/?' + q);
      } catch (e) {
        continue;
      }
      var d = root.data || {};
      var arr = d.room || d.rooms || [];
      var out = [];
      for (var j = 0; j < arr.length; j++) {
        var r = this._partitionRoom(arr[j]);
        if (r) out.push(r);
      }
      if (out.length) return out;
    }
    throw new Error('分区翻页 ' + key + ' p' + page + '：' + variants.length + ' 个参数变体都没回房间');
  },
};
