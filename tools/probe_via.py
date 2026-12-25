#!/usr/bin/env python3
"""
via 探针：在宿主机真 Chrome 上先验一遍「这个页面会不会把那条请求发出来」。

为什么需要它：声明式配置里的 `via`（借 WebView 的页面身份取数）在 App 里跑，
但**页面到底发不发那条请求、body 长什么样、字段路径是不是我想的那条**，
都能在电脑上先用真浏览器问清楚。这样写进 JSON 的 `listPath` / `fields` 是看过真实回包的，
不是猜的。

用法：
    python3 tools/probe_via.py --page "https://www.ximalaya.com/search/晴天" \
                              --match "revision/search" --mobile

    # 只看页面发了哪些请求（还没想好 match 写什么）
    python3 tools/probe_via.py --page "https://space.bilibili.com/546195" --list

    # 加 --json 打前 600 字符；--save 把原文存到 buildlogs/tmp/
    python3 tools/probe_via.py --page URL --match substr --json --save

输出里最要紧的三行：
    [hit]    截到的 URL（含它自己带的全套参数）
    [replay] 页内 fetch 复放的结果（状态 + 字节数）
    [body]   body 开头，用来确认是不是你想要的接口

退出码：0 = 截到且复放有 body；2 = 没截到；3 = 截到了但复放空。
"""
import argparse
import asyncio
import json
import os
import sys

try:
    from playwright.async_api import async_playwright
except ImportError:
    sys.exit("缺 playwright：python3 -m pip install playwright")

UA_MOBILE = ("Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 "
             "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
UA_DESKTOP = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")
CHROME = os.environ.get("PROBE_CHROME", "/opt/browser/chrome")


async def run(args) -> int:
    async with async_playwright() as p:
        browser = await p.chromium.launch(
            executable_path=CHROME,
            args=["--no-sandbox", "--disable-dev-shm-usage"],
        )
        ctx = await browser.new_context(
            viewport={"width": 1280, "height": 900},
            user_agent=UA_MOBILE if args.mobile else UA_DESKTOP,
        )
        page = await ctx.new_page()
        seen = []

        def on_request(req):
            if args.match and args.match in req.url:
                seen.append(req.url)
            elif args.list:
                seen.append(req.url)

        page.on("request", on_request)
        print(f"[page] {args.page}")
        try:
            await page.goto(args.page, wait_until="domcontentloaded", timeout=args.timeout * 1000)
        except Exception as e:
            print(f"[page] 打开失败：{e}")
        await page.wait_for_timeout(args.wait * 1000)

        if args.list:
            uniq = []
            for u in seen:
                key = u.split("?")[0]
                if key not in [x.split("?")[0] for x in uniq]:
                    uniq.append(u)
            print(f"[list] 页面发出 {len(seen)} 条请求，去重后 {len(uniq)} 个接口：")
            for u in uniq[:60]:
                print("  ", u[:150])
            await browser.close()
            return 0

        if not seen:
            print(f"[hit] 没截到含「{args.match}」的请求")
            print("[hint] 先跑 --list 看这个页面到底发了什么；也可能要登录，或 UA 选错了")
            await browser.close()
            return 2

        target = seen[0]
        print(f"[hit] {target[:220]}")
        try:
            params = target.split("?", 1)[1].split("&") if "?" in target else []
            print("[hit] 参数名：", ",".join(sorted({p.split('=')[0] for p in params}))[:400])
        except Exception:
            pass

        body = await page.evaluate(
            "async (u) => { const r = await fetch(u, {credentials:'include'}); return await r.text(); }",
            target,
        )
        print(f"[replay] 页内 fetch 复放 {len(body)} 字节")
        if not body:
            await browser.close()
            return 3

        print("[body]", body[:600].replace("\n", " "))
        try:
            j = json.loads(body)
            print("[json] 顶层键：", list(j.keys())[:12])
            for k, v in j.items():
                if isinstance(v, dict):
                    print(f"   {k}. 的子键：", list(v.keys())[:10])
                    for k2, v2 in v.items():
                        if isinstance(v2, dict) and isinstance(v2.get("docs"), list):
                            docs = v2["docs"]
                            print(f"   -> {k}.{k2}.docs = {len(docs)} 条；首条键：",
                                  list(docs[0].keys())[:12] if docs else [])
        except Exception:
            print("[json] 不是 JSON（可能是 HTML 或风控页）")

        if args.save:
            os.makedirs("buildlogs/tmp", exist_ok=True)
            name = args.save if args.save.endswith(".json") else args.save + ".json"
            path = os.path.join("buildlogs/tmp", name)
            with open(path, "w", encoding="utf-8") as f:
                f.write(body)
            print(f"[save] {path}")

        await browser.close()
        return 0


def main():
    ap = argparse.ArgumentParser(description="via 探针：先看真实页面会不会发那条请求")
    ap.add_argument("--page", required=True, help="先打开的页面 URL")
    ap.add_argument("--match", default="", help="页面请求 URL 里要含的子串")
    ap.add_argument("--list", action="store_true", help="只列页面发出了哪些请求（不写 match）")
    ap.add_argument("--mobile", action="store_true", help="用手机 UA（默认桌面）")
    ap.add_argument("--json", action="store_true", help="打 body 前 600 字符（默认也打）")
    ap.add_argument("--save", default="", help="把 body 存到 buildlogs/tmp/<名字>.json")
    ap.add_argument("--wait", type=int, default=9, help="页面打开后等几秒再收（默认 9）")
    ap.add_argument("--timeout", type=int, default=45, help="打开页面超时秒数")
    args = ap.parse_args()
    if not args.list and not args.match:
        ap.error("要么给 --match，要么用 --list")
    sys.exit(asyncio.run(run(args)))


if __name__ == "__main__":
    main()
