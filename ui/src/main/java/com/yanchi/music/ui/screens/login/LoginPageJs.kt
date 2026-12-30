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
try{var d=Object.getOwnPropertyDescriptor(Document.prototype,'cookie')||Object.getOwnPropertyDescriptor(document,'cookie');
if(d&&d.set){Object.defineProperty(document,'cookie',{configurable:true,get:function(){return d.get.call(document)},set:function(v){d.set.call(document,v);try{B&&B.cookie(String(v))}catch(e){}}});}}catch(e){}
try{var s=Storage.prototype.setItem;if(s){Storage.prototype.setItem=function(k,v){var r=s.call(this,k,v);try{B&&B.storage(this===window.sessionStorage?'sess:':'',String(k),String(v))}catch(e){}return r;};}}
catch(e){}
try{var sr=Storage.prototype.removeItem;if(sr){Storage.prototype.removeItem=function(k){var r=sr.call(this,k);try{B&&B.storageGone(this===window.sessionStorage?'sess:':'',String(k))}catch(e){}return r;};}}
catch(e){}
try{var f=window.fetch;if(f){window.fetch=function(input,init){try{var h=init&&init.headers;if(h){if(typeof h.forEach==='function'){h.forEach(function(v,k){try{B&&B.header(String(k),String(v))}catch(e){}});}else if(typeof h==='object'){Object.keys(h).forEach(function(k){try{B&&B.header(k,String(h[k]))}catch(e){}});}}}catch(e){}return f.apply(this,arguments);};}}
catch(e){}
try{for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);B&&B.storage('',k,localStorage.getItem(k)||'');}}
catch(e){}
try{for(var i=0;i<sessionStorage.length;i++){var k=sessionStorage.key(i);B&&B.storage('sess:',k,sessionStorage.getItem(k)||'');}}
catch(e){}
return 'on';}catch(e){return 'ERR '+e;}})()"""

}
