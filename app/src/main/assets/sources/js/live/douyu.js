// 斗鱼直播 · 列表能力（脚本源）
//
// 为什么是脚本而不是声明式配置（判据见《砚听-声明式源》§27.8）：
//   1. 分区树一份响应里两级嵌套（cate1Info 10 条 + cate2Info 479 条），配置只能「一页一个一级」；
//   2. 分区房间要 `type=<shortName>`（LOL/WZRY），界面传下来的是 cate2Id，配置没有 id→id 映射；
//   3. 人气是 `hn`/`hot` 的「187.3万」字符串，要换算；
//   4. 推荐接口一页固定 40 条，而 `recommend(page,size)` 要页内偏移切片。
//
// 这些全是 JS 一行的事，所以四段都搬到这里。取流/弹幕/关注/批量状态仍归手写
// DouyuLiveSource（Kotlin 侧把同 id 手写源当 base 转发），一行都没动。
//
// 取数一律走 `__vgFetch`（原生 OkHttp）：m.douyu.com 与 www.douyu.com 都不回
// Access-Control-Allow-Origin，页面里的 fetch 跨站会被浏览器拦掉。

var VG = {
  _UA: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36',
  _MOBILE_UA: 'Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1',
  _POOL: 6,
  _PER_PAGE: 40,
  _CATE_TTL: 6 * 3600 * 1000,
  _CATE_MERGE: 3,
  _cate: null,

  // 一组请求头：斗鱼按 Referer 区分来源，缺了会回 HTML 兜底页或「搜索过于频繁」
  _h: function (referer, mobile) {
    return {
      'User-Agent': mobile ? this._MOBILE_UA : this._UA,
      'Referer': referer,
      'Accept': 'application/json, text/plain, */*',
    };
  },

  async _json(url, opts) {
    var text = await __vgFetch(url, opts || {});
    try {
      return JSON.parse(text);
    } catch (e) {
      throw new Error('不是 JSON（' + String(text).slice(0, 100) + '）');
    }
  },

  // 「426.4万」→ 4264000；「1.2亿」→ 120000000；纯数字原样。解析不出回 0（不编数）
  _hot: function (raw) {
    var s = String(raw === undefined || raw === null ? '' : raw).trim();
    if (!s) return 0;
    var mult = 1;
    if (s.slice(-1) === '亿') { mult = 100000000; s = s.slice(0, -1); }
    else if (s.slice(-1) === '万') { mult = 10000; s = s.slice(0, -1); }
    var v = parseFloat(s.trim());
    if (isNaN(v)) return 0;
    return Math.round(v * mult);
  },

  // 分类表：一份响应两级，缓存 6 小时。顺带记 cate2Id → shortName（拉房间要用）与房间数
  async _categories() {
    var now = Date.now();
    if (this._cate && now - this._cate.at < this._CATE_TTL) return this._cate;
    var root = await this._json('https://m.douyu.com/api/cate/list', {
      headers: this._h('https://m.douyu.com/', true),
    });
    if (!root || root.code !== 0) throw new Error('分类表 code=' + (root && root.code));
    var data = root.data || {};
    var c1 = data.cate1Info || [];
    var c2 = data.cate2Info || [];
    var GROUP = {
      '网游竞技': '网游', '单机热游': '单机游戏', '手游休闲': '手游', '娱乐天地': '娱乐',
      '颜值': '娱乐', '科技文化': '知识', '语音互动': '聊天室', '语音直播': '聊天室', '赛车竞技': '网游',
    };
    var tops = [];
    var kids = [];
    var shortOf = {};
    var countOf = {};
    var nameOf = {};
    for (var i = 0; i < c1.length; i++) {
      var p = c1[i] || {};
      if (p.cate1Id === undefined || !p.cate1Name) continue;
      tops.push({
        id: String(p.cate1Id),
        name: String(p.cate1Name),
        group: GROUP[p.cate1Name] || '',
      });
    }
    for (var j = 0; j < c2.length; j++) {
      var o = c2[j] || {};
      if (o.cate2Id === undefined || !o.cate2Name) continue;
      var cid = String(o.cate2Id);
      kids.push({ id: cid, name: String(o.cate2Name), pid: String(o.cate1Id) });
      if (o.shortName) shortOf[cid] = String(o.shortName);
      countOf[cid] = Number(o.count || 0) || 0;
      nameOf[cid] = String(o.cate2Name);
    }
    this._cate = {
      at: now, tops: tops, kids: kids, shortOf: shortOf, countOf: countOf, nameOf: nameOf,
    };
    return this._cate;
  },

  // 列表接口 data.rl 一条：rid / rn 标题 / nn 主播 / av 头像 / rs16 封面 / ol 热度 / c2name 二级分类
  _room: function (o) {
    if (!o) return null;
    var rid = Number(o.rid || 0);
    if (!(rid > 0)) return null;
    var title = o.rn || '';
    var cover = o.rs16 || '';
    if (!title && !cover) return null;
    return {
      id: String(rid),
      uid: Number(o.uid || 0) || 0,
      title: title,
      anchor: o.nn || '',
      avatar: o.av || '',
      cover: cover,
      online: Number(o.ol || 0) || 0,
      area: o.c2name || '',
      liveStatus: 'ON',
    };
  },

  // 移动端 data.list 一条：rid / roomName / nickname / avatar / roomSrc / hn / isLive / cate2Id
  _mobileRoom: function (o, cate) {
    if (!o) return null;
    var rid = Number(o.rid || 0);
    if (!(rid > 0)) return null;
    var title = o.roomName || '';
    var cover = o.roomSrc || '';
    if (!title && !cover) return null;
    var live = Number(o.isLive === undefined ? 1 : o.isLive) === 1;
    return {
      id: String(rid),
      title: title,
      anchor: o.nickname || '',
      avatar: o.avatar || '',
      cover: cover,
      online: this._hot(o.hn),
      area: cate && cate.nameOf ? (cate.nameOf[String(o.cate2Id)] || '') : '',
      liveStatus: live ? 'ON' : 'OFF',
    };
  },

  // 搜索 data.relateShow 一条：rid / roomName / nickName / avatar / roomSrc / cateName / hot / isLive
  _searchRoom: function (o) {
    if (!o) return null;
    var rid = Number(o.rid || 0);
    if (!(rid > 0)) return null;
    var title = o.roomName || '';
    var cover = o.roomSrc || '';
    if (!title && !cover) return null;
    var live = Number(o.isLive === undefined ? 1 : o.isLive) === 1;
    return {
      id: String(rid),
      title: title,
      anchor: o.nickName || '',
      avatar: o.avatar || '',
      cover: cover,
      online: this._hot(o.hot),
      area: o.cateName || '',
      liveStatus: live ? 'ON' : 'OFF',
    };
  },

  // a = {page, size}
  async liveRecommend(a) {
    var size = a.size > 0 ? Number(a.size) : 30;
    var start = (Number(a.page) || 0) * size;
    var apiPage = Math.floor(start / this._PER_PAGE) + 1;
    var offset = start % this._PER_PAGE;
    var root = await this._json(
      'https://www.douyu.com/japi/weblist/apinc/allpage/' + this._POOL + '/' + apiPage,
      { headers: this._h('https://www.douyu.com/directory/all', false) }
    );
    if (!root || root.error !== 0) throw new Error('推荐 error=' + (root && root.error));
    var arr = (root.data && root.data.rl) || [];
    var all = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._room(arr[i]);
      if (r) all.push(r);
    }
    return all.slice(offset, offset + size);
  },

  // a = {keyword, page, size}
  async liveSearch(a) {
    var kw = a.keyword || '';
    if (!kw) return [];
    var enc = encodeURIComponent(kw);
    var page = (Number(a.page) || 0) + 1;
    var size = Math.min(Math.max(Number(a.size) || 30, 1), 30);
    var root = await this._json(
      'https://www.douyu.com/japi/search/api/searchShow?kw=' + enc + '&page=' + page + '&pageSize=' + size,
      { headers: this._h('https://www.douyu.com/search/?kw=' + enc, false) }
    );
    if (!root || root.error !== 0) {
      // error=9 是站方按 IP 限频，不是没结果；抛出去让上层转手写源，别假装空
      throw new Error('搜索 error=' + (root && root.error) + ' ' + ((root && root.msg) || ''));
    }
    var arr = (root.data && root.data.relateShow) || [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._searchRoom(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },

  // {} → 一级 + 二级摊平，二级带 parentId
  async liveAreas(a) {
    var cate = await this._categories();
    var out = [];
    for (var i = 0; i < cate.tops.length; i++) out.push(cate.tops[i]);
    for (var j = 0; j < cate.kids.length; j++) {
      var k = cate.kids[j];
      // 内部存的是 pid，出口统一叫 parentId（Kotlin 侧只认这个名字）
      out.push({ id: k.id, name: k.name, parentId: k.pid });
    }
    return out;
  },

  // a = {parentId, areaId, page, size, sort}
  async liveAreaRooms(a) {
    var cate = await this._categories();
    var size = a.size > 0 ? Number(a.size) : 30;
    var page = (Number(a.page) || 0) + 1;
    var shorts = [];
    if (a.areaId) {
      var one = cate.shortOf[String(a.areaId)];
      if (one) shorts.push(one);
    } else {
      // 站点没有「按一级拉全部」的接口：并这个一级下房间数最多的 3 个二级
      var pid = String(a.parentId || '');
      var kids = cate.kids.filter(function (o) { return o.pid === pid && cate.shortOf[o.id]; });
      kids.sort(function (x, y) { return (cate.countOf[y.id] || 0) - (cate.countOf[x.id] || 0); });
      for (var k = 0; k < kids.length && k < this._CATE_MERGE; k++) shorts.push(cate.shortOf[kids[k].id]);
    }
    if (!shorts.length) return [];
    var out = [];
    for (var i = 0; i < shorts.length && out.length < size; i++) {
      var url = 'https://m.douyu.com/api/room/list?type=' + encodeURIComponent(shorts[i]) +
        '&page=' + page + '&pageSize=' + this._PER_PAGE +
        (a.sort === 'hot' ? '&sort=hot' : '');
      var root = await this._json(url, { headers: this._h('https://m.douyu.com/', true) });
      if (!root || root.code !== 0) continue;
      var list = (root.data && root.data.list) || [];
      for (var j = 0; j < list.length && out.length < size; j++) {
        var r = this._mobileRoom(list[j], cate);
        if (r) out.push(r);
      }
    }
    return out;
  },
};
