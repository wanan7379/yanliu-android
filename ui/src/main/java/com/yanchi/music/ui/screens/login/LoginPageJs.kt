package com.yanchi.music.ui.screens.login

/**
 * 登录页里那几段注入脚本（B8 从 LoginWebViewScreen 里搬出来）。
 *
 * 搬走的原因：这四百来行是「跨域 iframe 怎么摆」「页面到底画出来没有」的现场经验，
 * 跟 WebView 生命周期、Compose 状态混在一个文件里时，屏幕每加一处站点特例就得重读一次全文。
 * JS 本身一个字没改 —— 只把 Kotlin 的 '+' 拼接换成 raw string，参数化部分留在调用方。
 */
internal object LoginPageJs {

    const val PROMOTE_IFRAME = """(function(){try{var fr=document.querySelector('.login-container #login-content iframe')||document.querySelector('.login-container iframe');if(!fr) return 'no-iframe';var vw=window.innerWidth||980, vh=window.innerHeight||1400;var W=420, H=480;var mask=document.getElementById('yt-login-mask');if(!mask){mask=document.createElement('div');mask.id='yt-login-mask';document.body.appendChild(mask);}var close=document.getElementById('yt-login-close');if(!close){close=document.createElement('div');close.id='yt-login-close';close.textContent='×';document.body.appendChild(close);}mask.style.cssText='position:fixed;left:0;top:0;width:'+vw+'px;height:'+vh+'px;background:rgba(0,0,0,0.55);z-index:99990;';close.style.cssText='position:fixed;left:'+((vw-W)/2+W-14)+'px;top:'+((vh-H)/2-18)+'px;width:36px;height:36px;border-radius:50%;background:rgba(0,0,0,0.75);color:#fff;font:26px/34px sans-serif;text-align:center;z-index:99992;';var atTop = fr.parentElement===document.body && fr.style.position==='fixed';if(!atTop){document.body.appendChild(fr);fr.style.cssText='position:fixed;left:'+((vw-W)/2)+'px;top:'+((vh-H)/2)+'px;width:'+W+'px;height:'+H+'px;border:0;background:#fff;z-index:99991;border-radius:14px;box-shadow:0 10px 40px rgba(0,0,0,0.35);';}if(!close.__yt){close.__yt=1;close.addEventListener('click',function(){var f=document.querySelector('.login-container #login-content iframe')||(document.body.getElementsByTagName('iframe')[0]);if(f)f.parentNode.removeChild(f);var m=document.getElementById('yt-login-mask');if(m)m.parentNode.removeChild(m);close.parentNode.removeChild(close);});}var r=fr.getBoundingClientRect();return 'w='+Math.round(r.width)+' h='+Math.round(r.height)+' at='+Math.round(r.left)+','+Math.round(r.top);}catch(e){return 'ERR '+e;}})()"""

    const val PROBE_PAGE = """(function(){try{var t=(document.title||'').slice(0,40);var pwd=document.querySelectorAll('input[type=password]').length;var txt=(document.body&&document.body.innerText||'').slice(0,400);var hasLogin=/登录|登陆|sign in|log in|scan|扫码/i.test(txt);var w=window.innerWidth,h=window.innerHeight;var sh=document.documentElement.scrollHeight;var sw=document.documentElement.scrollWidth;var bg=getComputedStyle(document.body).backgroundColor;var ov=0;document.querySelectorAll('div,section,header').forEach(function(e){var s=getComputedStyle(e);if((s.position==='fixed'||s.position==='absolute')&&e.offsetWidth>w*0.85&&e.offsetHeight>h*0.5)ov++;});var sheets=document.styleSheets.length;var rules=0;try{for(var i=0;i<sheets;i++){rules+=document.styleSheets[i].cssRules.length;}}catch(e){}var links=document.querySelectorAll('link[rel="stylesheet"]');var dead=0;links.forEach(function(l){if(!l.sheet)dead++;});var appKids=(document.querySelector('#app')&&document.querySelector('#app').childElementCount)||0;var col=getComputedStyle(document.body).color;var app=document.querySelector('#app')||document.body.firstElementChild;var appBox=app?(app.offsetWidth+'x'+app.offsetHeight):'无';return [t,pwd,(hasLogin?1:0),w+'x'+h,sh,bg,ov,txt.replace(/\s+/g,' ').slice(0,60),sheets,rules,col,appBox,sw,links.length,dead,appKids].join('|');}catch(e){return 'ERR '+e;}})()"""

    const val TAP_LOGIN = """(function(){try{var info='';var probe=[document.querySelector('.right-login .login'),document.querySelector('div.login'),document.querySelector('.login')];for(var q=0;q<probe.length;q++){var e0=probe[q];info+=q+':'+(e0?('y '+Math.round(e0.getBoundingClientRect().width)+'x'+Math.round(e0.getBoundingClientRect().height)):'n')+' ';}var loginNodes=0;[].forEach.call(document.querySelectorAll('*'),function(e){if(e.children.length===0&&(e.textContent||'').trim().length<=4&&/登录|登陆/.test(e.textContent))loginNodes++;});var head=(document.body.innerText||'').replace(/\s+/g,' ').slice(0,180);var more='dom['+info+'] loginNodes='+loginNodes+' box='+Math.round(window.innerWidth)+'x'+Math.round(window.innerHeight)+' txt='+head;for(var i=0;i<probe.length;i++){if(probe[i]){probe[i].click();return 'clicked .login || '+more;}}var els=[].slice.call(document.querySelectorAll('a,button,div,span'));for(var j=0;j<els.length;j++){var e=els[j];var t=(e.textContent||'').trim();if((t==='登录'||t==='立即登录'||t==='登陆')&&e.offsetHeight>0){e.click();return 'clicked '+t;}}return '没找到登录按钮 || '+more;}catch(e){return 'ERR '+e;}})()"""

    const val PROBE_LAYERS = """(function(){try{if(!document.body||!document.documentElement)return 'not-ready';var pts=[[180,60],[180,277],[180,450],[40,277],[320,277]];var out=[];pts.forEach(function(p){var e=document.elementFromPoint(p[0],p[1]);if(!e){out.push('null');return;}var s=getComputedStyle(e);out.push((e.tagName||'')+'#'+(e.id||'-')+' op='+s.opacity+' vis='+s.visibility+' bg='+s.backgroundColor+' z='+s.zIndex+' h='+Math.round(e.getBoundingClientRect().height));});var app=document.querySelector('#app');var k='';if(app){var n=Math.min(app.children.length,4);for(var i=0;i<n;i++){var c=app.children[i];var s2=getComputedStyle(c);var r=c.getBoundingClientRect();k+=c.tagName+' h='+Math.round(r.height)+' w='+Math.round(r.width)+' op='+s2.opacity+' dis='+s2.display+' pos='+s2.position+' ov='+s2.overflow+' | ';}}var htmlS=getComputedStyle(document.documentElement);var bodyS=getComputedStyle(document.body);return 'html[hov='+htmlS.overflow+' hh='+htmlS.height+'] body[ov='+bodyS.overflow+' h='+bodyS.height+'] pts['+out.join(' ;; ')+'] kids['+k+']';}catch(e){return 'ERR '+e;}})()"""

    /**
     * 抖音登录到底成没成，只有页面自己说了算。
     *
     * 为什么不信 Cookie：实测游客开一次 www.douyin.com 就会被发一条 `sessionid` +
     * `sid_guard` + `login_time`，跟真登录长得一模一样（6 小时有效期、字段齐全），
     * 所以「requiredKeys 命中 sessionid」永远为真——这就是界面上一直喊「已保存」
     * 而服务器回 20003 的来源。把这份 Cookie 灌进干净浏览器打开首页，右上角照样
     * 是红色「登录」按钮，服务端 `profile/self` 回 status_code=8。
     *
     * 页面自身的表现是唯一的真话：未登录时右上角必然挂着一个「登录」按钮，
     * 登进去之后那个按钮就没了、头像出现。这里把这两件事一起数出来，
     * 顺带把二维码元素的状态带回来（有码/没码/尺寸），下次不用靠截图猜。
     */
    const val DY_STATE = """(function(){try{
      var btn=0,avatar='none',avatarSrc='',nick='';
      var els=document.querySelectorAll('button,a,div,span');
      for(var i=0;i<els.length;i++){var e=els[i];if(!e.offsetParent)continue;
        var t=(e.textContent||'').trim();if(t!=='登录'&&t!=='立即登录')continue;
        var r=e.getBoundingClientRect();if(r.width>0&&r.width<170&&r.height>0&&r.height<70)btn++;}
      var av=document.querySelectorAll('img[src*="aweme-avatar"]');
      for(var j=0;j<av.length;j++){var a=av[j];var b=a.getBoundingClientRect();
        if(b.width>20&&b.width<80&&b.height>20&&b.height<80){avatar='ok';avatarSrc=(a.src||'').slice(0,40);break;}}
      var panel=document.querySelector('#douyin_login_comp_flat_panel_header')?1:0;
      var qr='none';
      var box=document.querySelector('#douyin_login_comp_scan_code_qrcode');
      if(box){var qi=box.querySelector('img');
        if(!qi)qr='no-img';
        else if(!qi.complete)qr='loading';
        else if(!qi.naturalWidth)qr='broken';
        else qr=qi.naturalWidth+'x'+qi.naturalHeight;}
      var ck=(document.cookie||'');var n=0;var parts=ck.split('; ');
      for(var k=0;k<parts.length;k++){if(parts[k].indexOf('=')>0)n++;}
      var body=(document.body&&document.body.innerText||'').length;
      return 'btn='+btn+'|avatar='+avatar+'|avatarSrc='+avatarSrc+'|panel='+panel+'|qr='+qr+'|cookies='+n+'|cklen='+ck.length+'|body='+body+'|me='+(window.__ytMe||'');
    }catch(e){return 'ERR '+e;}})()"""


    /**
     * 抖音到底收不收这份会话——在**页面里同源**问一次身份接口。
     *
     * 为什么必须在这里问：登录在服务端是成功的（抖音 App「登录设备」里能看到
     * `Chrome / 抖音Web / 验证码登录 / 03:39:07`），但页面 UI 停在游客态没刷新。
     * 拿 Cookie 灌进别的浏览器、或者用 curl 问，只会得到"未登录"——抖音的会话和
     * `ttwid`、`s_v_web_id`、设备指纹绑在一起，换环境必然被判游客，那个结论不成立。
     * 同源 fetch 走的是同一个 WebView：同样的 TLS、同样的指纹、同样的 ttwid，
     * 服务端怎么判就是怎么判。
     *
     * 两个接口都试：`profile/self` 回 status_code=8 表示未登录、0 表示登录并带回
     * user（昵称/头像）；`webcast/user/me` 回 20003 表示未登录。两条都放行无签名请求
     * （宿主 Chromium 实测 status_code 原样返回，不是 verify_check）。
     * 结果只写进 `window.__ytMe`，原生每 2.5 秒读一次，不靠 console 回传。
     */
    const val DY_ME_WATCH = """(function(){try{
      if(window.__ytWatch)return 'on';
      window.__ytWatch=1;window.__ytMe='';
      function tick(){
        var p=fetch('/aweme/v1/web/user/profile/self/?aid=6383&device_platform=webapp&channel=channel_pc_web',{credentials:'include'})
          .then(function(r){return r.json()}).catch(function(){return null});
        var w=fetch('/webcast/user/me/?aid=6383&device_platform=web',{credentials:'include'})
          .then(function(r){return r.json()}).catch(function(){return null});
        Promise.all([p,w]).then(function(a){
          var j=a[0]||{},u=j.user||null;
          var k=a[1]||{},ku=(k.data&&k.data.user)||null;
          var nick=(u&&u.nickname)||(ku&&ku.nickname)||'';
          var av='';
          try{var at=(u&&u.avatar_thumb)||(ku&&ku.avatar_thumb);av=(at&&at.url_list&&at.url_list[0])||'';}catch(e){}
          window.__ytMe='p='+(j.status_code!=null?j.status_code:-1)
            +'|w='+(k.status_code!=null?k.status_code:-1)
            +'|nick='+encodeURIComponent(nick)
            +'|av='+encodeURIComponent(av).slice(0,300);
        });
      }
      tick();setInterval(tick,2500);
      return 'on';
    }catch(e){return 'ERR '+e;}})()"""

    /** 抖音首页不点「登录」就不出码：页面加载完替用户点一下，省掉一次踩不准的点击 */
    const val DY_OPEN = """(function(){try{
      if(document.querySelector('#douyin_login_comp_flat_panel_header'))return 'panel-open';
      var best=null,bestTop=1e9;
      var els=document.querySelectorAll('button,a,div,span');
      for(var i=0;i<els.length;i++){var e=els[i];if(!e.offsetParent)continue;
        var t=(e.textContent||'').trim();if(t!=='登录'&&t!=='立即登录')continue;
        var r=e.getBoundingClientRect();
        if(r.width<=0||r.width>170||r.height<=0||r.height>70)continue;
        if(r.top<bestTop){bestTop=r.top;best=e;}}
      if(!best)return 'no-button';
      best.click();
      var r2=best.getBoundingClientRect();
      return 'clicked at '+Math.round(r2.left)+','+Math.round(r2.top)+' '+Math.round(r2.width)+'x'+Math.round(r2.height);
    }catch(e){return 'ERR '+e;}})()"""

    /**
     * 抹掉站点写在 localStorage 里的**设备身份**，只留配置类。
     *
     * 为什么需要：localStorage 按 origin 共享，与是哪个 WebView 写的无关。常驻签名页
     * 长期用移动 UA 刷 `www.douyin.com`，写下的 `s_v_web_id` / `msToken` 登录页读到的是同一份 ——
     * 于是「桌面 Chrome 的 UA + 移动 WebView 生成的设备 id」一起去登录，服务端发得出会话
     * （设备详情记着「验证码登录」）却始终判游客（`profile/self` 回 8、`webcast/user/me` 回 20003）。
     * 登录页开工前先清一次，让它用自己这套身份重新生成，罐里就只有一条身份。
     *
     * 只按名字匹配删身份相关键，不 clear()：抖音的 localStorage 里还有 SLARDAR 配置、
     * 播放开关这类与身份无关的东西，全清等于把页面每次重置成首次访问。
     */
    const val CLEAN_IDENTITY = """(function(){try{var pat=['s_v_web_id','msToken','webid','__ac_','passport','sid_','uid_tt','sessionid','login_time','userInfo','user_info','odin_tt','sid_guard'];var out=[];var keys=[];for(var i=0;i<localStorage.length;i++){keys.push(localStorage.key(i));}for(var i=0;i<keys.length;i++){var k=keys[i]||'';for(var j=0;j<pat.length;j++){if(k.indexOf(pat[j])>=0){localStorage.removeItem(k);out.push(k);break;}}}var sk=[];for(var i=0;i<sessionStorage.length;i++){sk.push(sessionStorage.key(i));}for(var i=0;i<sk.length;i++){var k=sk[i]||'';for(var j=0;j<pat.length;j++){if(k.indexOf(pat[j])>=0){sessionStorage.removeItem(k);out.push('sess:'+k);break;}}}return (out.length?out.slice(0,10).join(','):'none')+' | 共清 '+out.length+' 项，剩 '+localStorage.length+' 项';}catch(e){return 'ERR '+e;}})()"""

    const val SCAN_STORAGE = """(function(){try{var out=[];for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);out.push(k+'='+localStorage.getItem(k));}for(var i=0;i<sessionStorage.length;i++){var k=sessionStorage.key(i);out.push('sess:'+k+'='+sessionStorage.getItem(k));}return out.join('\n');}catch(e){return '';}})()"""

    /**
     * 写穿：页面上每一次「写登录态」都当场交给原生，而不是等 App 每 2.5 秒扫一遍。
     *
     * 三处写入点是站点写登录态的实际路径（不是我们猜的）：
     *  - `document.cookie` 的 setter —— 站点下发/更新会话 cookie 就走这里；
     *  - `Storage.prototype.setItem` —— localStorage 与 sessionStorage 都继承它，覆盖原型一次管两个；
     *  - `fetch` 的 `init.headers` —— 抖音/汽水这类把 csrf token 放请求头。
     *
     * 只做「顺手通知」：不阻断、不改值，站点该写什么还是写什么，出错也绝不能影响页面
     * （整段包在 try 里，桥不在就静默跳过）。
     */
    const val WRITE_THROUGH = """(function(){try{if(window.__ytWrite)return 'on';window.__ytWrite=1;var B=window.YanHook;
function push(prefix,k,v){try{
  if(!B||v==null)return;
  var t=String(v);
  // 只推小值：抖音的 localStorage 里躺着整段私钥、SDK 配置这类几十 KB 的串，
  // 逐项过 JNI 同步推给原生会把渲染线程按住（表现是主框架请求 ERR_CONNECTION_ABORTED /
  // ERR_FAILED、登录后续被掐断），而且这些串对登录毫无用处。
  if(t.length>8192)return;
  B.storage(prefix,String(k),t);
}catch(e){}}
try{var d=Object.getOwnPropertyDescriptor(Document.prototype,'cookie')||Object.getOwnPropertyDescriptor(document,'cookie');
if(d&&d.set){Object.defineProperty(document,'cookie',{configurable:true,get:function(){return d.get.call(document)},set:function(v){d.set.call(document,v);try{B&&B.cookie(String(v))}catch(e){}}});}}catch(e){}
try{var s=Storage.prototype.setItem;if(s){Storage.prototype.setItem=function(k,v){var r=s.call(this,k,v);push(this===window.sessionStorage?'sess:':'',k,v);return r;};}}
catch(e){}
try{var sr=Storage.prototype.removeItem;if(sr){Storage.prototype.removeItem=function(k){var r=sr.call(this,k);try{B&&B.storageGone(this===window.sessionStorage?'sess:':'',String(k))}catch(e){}return r;};}}
catch(e){}
try{var f=window.fetch;if(f){window.fetch=function(input,init){try{var h=init&&init.headers;if(h){if(typeof h.forEach==='function'){h.forEach(function(v,k){try{B&&B.header(String(k),String(v))}catch(e){}});}else if(typeof h==='object'){Object.keys(h).forEach(function(k){try{B&&B.header(k,String(h[k]))}catch(e){}});}}}catch(e){}return f.apply(this,arguments);};}}
catch(e){}
try{for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);push('',k,localStorage.getItem(k)||'');}}
catch(e){}
try{for(var i=0;i<sessionStorage.length;i++){var k=sessionStorage.key(i);push('sess:',k,sessionStorage.getItem(k)||'');}}
catch(e){}
return 'on';}catch(e){return 'ERR '+e;}})()"""

}
