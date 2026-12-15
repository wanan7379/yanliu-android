#!/usr/bin/env python3
"""砚听 · 设备侧解析回归的断言（B10）

读 App 落下的 regress/latest.json（真实请求结果，不是 fixtures），按三条硬线判红绿：

1. 有结果：`n > 0`；
2. 字段还在：`id / title` 不能空（App 侧已统计，`ok` 里含着这条）；
3. 整体通过率不低于阈值（默认 75%，可用 --min-rate 调）。

时长、封面只做覆盖率提示，不判红：有的源本来就不给时长，覆盖掉下去才是信号。

用法：
    python3 tools/regress_assert.py regress-latest.json
    python3 tools/regress_assert.py regress-latest.json --min-rate 0.6

退出码：0 全绿；1 有红。
"""
import json
import sys


def main() -> int:
    args = sys.argv[1:]
    if not args:
        print("用法：regress_assert.py <latest.json> [--min-rate 0.75]")
        return 2
    path = args[0]
    min_rate = 0.75
    if "--min-rate" in args:
        min_rate = float(args[args.index("--min-rate") + 1])

    with open(path, encoding="utf-8") as f:
        doc = json.load(f)

    srcs = doc.get("sources", [])
    total = len(srcs)
    okc = sum(1 for s in srcs if s.get("status") == "pass" or (s.get("ok") and "status" not in s))
    warnc = sum(1 for s in srcs if s.get("status") == "warn")
    failc = sum(1 for s in srcs if s.get("status") == "fail")
    rate = okc / total if total else 0.0

    print(f"时间 {doc.get('time')}  关键词 {doc.get('query')!r}  源 {total} 个")
    print()
    print("源".ljust(28) + "条数".ljust(8) + "时长".ljust(10) + "封面".ljust(10) + "耗时".ljust(10) + "结果")
    for s in srcs:
        n = s.get("n", 0)
        dur = f"{s.get('durationOk', 0)}/{n}"
        cov = f"{s.get('coverOk', 0)}/{n}"
        st = s.get("status") or ("pass" if s.get("ok") else "fail")
        mark = {"pass": "PASS", "warn": "WARN", "fail": "FAIL"}.get(st, st.upper())
        line = (s.get("id", "?").ljust(28) + str(n).ljust(8) + dur.ljust(10)
                + cov.ljust(10) + f"{s.get('ms', 0)}ms".ljust(10) + mark)
        print(line)
        if st != "pass":
            print("    └ " + str(s.get("error")))

    # 覆盖率提示（不判红）
    thin = [s["id"] for s in srcs if s.get("n", 0) > 0 and s.get("coverOk", 0) * 2 < s["n"]]
    if thin:
        print("\n封面覆盖不足一半的源（提示，不判红）：" + "、".join(thin))

    print(f"\n通过 {okc}/{total} = {rate:.0%}（门槛 {min_rate:.0%}）；"
          f"空结果 {warnc} 个（WARN，不判红）；失败 {failc} 个")
    if failc > 0:
        print("✗ 有源抛异常或字段缺失")
        return 1
    if rate < min_rate:
        print("✗ 通过率低于门槛")
        return 1
    print("✓ 全绿")
    return 0


if __name__ == "__main__":
    sys.exit(main())
