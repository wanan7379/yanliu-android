#!/usr/bin/env python3
"""带真实登录态打站点接口，只打印状态码/长度/关键字段，不打印 cookie 值。

用法: python3 tools/probe_auth.py [quark|xm|bili|all]
登录态来自 buildlogs/tmp/auth.json（App 导出的那份，勿提交）。
"""
import json, sys, urllib.request, urllib.error, gzip, io

AUTH = "buildlogs/tmp/auth.json"
UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
UA_ANDROID = "Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

ck_all = json.load(open(AUTH, encoding="utf-8"))["cookies"]

def get(url, host, ua=UA_DESKTOP, referer=None, method="GET", data=None, extra=None):
    req = urllib.request.Request(url, method=method, data=data)
    req.add_header("User-Agent", ua)
    req.add_header("Cookie", ck_all.get(host, ""))
    req.add_header("Accept", "application/json, text/plain, */*")
    if referer: req.add_header("Referer", referer)
    if method == "POST":
        req.add_header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        req.add_header("Origin", "https://www.douyin.com")
    for k, v in (extra or {}).items(): req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            raw = r.read()
            if r.headers.get("Content-Encoding") == "gzip":
                raw = gzip.decompress(raw)
            return r.status, raw
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except Exception as e:
        return -1, str(e).encode()

def show(tag, code, raw, keys=()):
    txt = raw.decode("utf-8", "replace")
    out = f"{tag:14s} HTTP {code}  {len(raw):7d}B"
    for k in keys:
        i = txt.find(f'"{k}"')
        if i >= 0: out += f'  {k}={txt[i+len(k)+3:i+len(k)+40].split(",")[0][:28]}'
    print(out)
    return txt

def quark():
    # 夸克网盘：文件列表（六步转存的第 2 步）。pdir_fid=0 是根目录
    u = ("https://drive-pc.quark.cn/1/clouddrive/file/sort?pr=ucpro&fr=pc&uc_param_str="
         "&pdir_fid=0&_page=1&_size=20&_fetch_total=1&_sort=file_type:asc,updated_at:desc")
    c, r = get(u, "pan.quark.cn", referer="https://pan.quark.cn/")
    t = show("quark/file", c, r, ["status", "code", "message"])
    if '"list"' in t: print("           有 list，条目数 ≈", t.count('"fid"'))

def xm():
    u = ("https://m.ximalaya.com/revision/search/seo?kw=%E6%99%B4%E5%A4%A9&core=track"
         "&page=1&rows=15&device=iPhone&spellchecker=true&condition=relation&live=true")
    c, r = get(u, "www.ximalaya.com", ua=UA_ANDROID, referer="https://www.ximalaya.com/")
    t = show("xm/search", c, r, ["ret", "msg"])
    i = t.find('"docs"')
    if i >= 0: print("           docs ≈", t[i:i+120].replace("\n"," ")[:110])

def bili():
    # 裸打 wbi 接口：本机出口若被标记，任何签名都回 -352
    u = "https://api.bilibili.com/x/web-interface/wbi/view?bvid=BV1EP4y1j7kV"
    c, r = get(u, "www.bilibili.com", referer="https://www.bilibili.com/")
    show("bili/wbi/view", c, r, ["code", "message"])
    u2 = "https://api.bilibili.com/x/web-interface/nav"
    c2, r2 = get(u2, "www.bilibili.com", referer="https://www.bilibili.com/")
    t2 = show("bili/nav", c2, r2, ["isLogin", "uname", "code"])

def douyin():
    u = ("https://www.douyin.com/aweme/v2/web/module/feed/?device_platform=webapp&aid=6383"
         "&channel=channel_pc_web&module_id=3003101&count=10&refresh_index=1")
    c, r = get(u, "www.douyin.com", referer="https://www.douyin.com/", method="POST", data=b"")
    show("dy/feed", c, r, ["status_code", "status_msg"])

for a in (sys.argv[1:] or ["all"]):
    if a == "all":
        for f in (quark, xm, bili, douyin): f()
    elif a == "quark": quark()
    elif a == "xm": xm()
    elif a == "bili": bili()
    elif a == "dy": douyin()
