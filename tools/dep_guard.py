#!/usr/bin/env python3
"""依赖方向守护。

砚听按「模型 → 内核 → 数据 → 播放器 → 界面 → App」单向分层，靠 Gradle 的 project(":x")
把方向钉死。但这条线有两种常见的悄悄断法，编译不会报、review 也容易漏：

1. 某个模块的 build.gradle.kts 里多了一条反向依赖（比如 :data 引 :ui），
   Gradle 本身不禁止环，只要能编过就没人发现；
2. 源码 import 了没声明的模块——尤其是 `com.yanchi.music.data.model` 这组类
   其实住在 :model 里（包名带 data，模块不是 :data），光看包名很容易判错层。

这个脚本在 CI 里跑，两条都查，另外守住几条已经收口的包边界（比如界面不许直接
引声明式引擎内部实现）。纯静态扫描，不需要 Android SDK，也不需要联网。

用法：python3 tools/dep_guard.py
退出码：0 = 方向没坏；1 = 有越界（逐条打印）。
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# 允许的直接依赖（只写 next 一层，不写传递闭包：传递由 Gradle 自己给）
ALLOWED = {
    "model": set(),
    "core": {"model"},
    "data": {"core", "model"},
    "player": {"core", "model"},
    "ui": {"core", "data", "model", "player"},
    "app": {"core", "data", "model", "player", "ui"},
}

# 包级红线：(模块, 包前缀, 人话原因)
# 模块之间允许互相引用之后，仍然不该碰的「别的层的内脏」。
PACKAGE_BANS = [
    ("ui", "com.yanchi.music.data.source.decl", "声明式引擎内部实现（要走 SourceConfigs 门面）"),
]

# 包名 → 真正所属模块。`com.yanchi.music.data.model` 是 :model 的包，
# 不是 :data 的，先于「按第一段判层」处理。
PACKAGE_LAYER = [
    ("com.yanchi.music.data.model", "model"),
    ("com.yanchi.music.model", "model"),
    ("com.yanchi.music.core", "core"),
    ("com.yanchi.music.data", "data"),
    ("com.yanchi.music.player", "player"),
    ("com.yanchi.music.ui", "ui"),
]

IMPORT_RE = re.compile(r"^\s*import\s+(?:static\s+)?(com\.yanchi\.music\.[\w.]+)")
PROJECT_RE = re.compile(r'project\(":([\w-]+)"\)')

problems: list[str] = []


def layer_of(pkg: str) -> str | None:
    for prefix, layer in PACKAGE_LAYER:
        if pkg == prefix or pkg.startswith(prefix + "."):
            return layer
    return None


def declared_deps(module: str) -> set[str]:
    build = ROOT / module / "build.gradle.kts"
    if not build.exists():
        problems.append(f"[{module}] 找不到 build.gradle.kts")
        return set()
    return set(PROJECT_RE.findall(build.read_text(encoding="utf-8")))


def check_gradle_edges(module: str, deps: set[str]) -> None:
    for dep in sorted(deps):
        if dep not in ALLOWED[module]:
            problems.append(
                f"[{module}] build.gradle.kts 依赖了 :{dep}，"
                f"但允许的只有 {sorted(ALLOWED[module]) or '（无）'}"
            )


def check_imports(module: str, deps: set[str]) -> dict[str, int]:
    counts: dict[str, int] = {}
    for src_root in (ROOT / module / "src").glob("*/java"):
        for kt in src_root.rglob("*.kt"):
            for line in kt.read_text(encoding="utf-8", errors="ignore").splitlines():
                for pkg in IMPORT_RE.findall(line):
                    layer = layer_of(pkg)
                    if layer is None or layer == module:
                        continue
                    counts[layer] = counts.get(layer, 0) + 1
                    rel = kt.relative_to(ROOT)
                    if layer not in deps:
                        problems.append(
                            f"[{module}] {rel}: import {pkg} → 属于 :{layer}，"
                            f"但该模块没有声明 :{layer}"
                        )
                    for banned_module, banned_pkg, reason in PACKAGE_BANS:
                        if module == banned_module and (
                            pkg == banned_pkg or pkg.startswith(banned_pkg + ".")
                        ):
                            problems.append(f"[{module}] {rel}: 不许直接引 {banned_pkg}（{reason}）")
    return counts


def main() -> int:
    print("依赖方向守护（允许的直接依赖）")
    for module in ALLOWED:
        deps = declared_deps(module)
        check_gradle_edges(module, deps)
        counts = check_imports(module, deps)
        used = " ".join(f"{k}×{v}" for k, v in sorted(counts.items())) or "（无跨层 import）"
        print(f"  {module:<7} gradle={sorted(deps) or '[]'}")
        print(f"  {'':<7} import={used}")

    if problems:
        print()
        print(f"✗ 越界 {len(problems)} 处：")
        for p in problems:
            print(f"  - {p}")
        return 1

    print()
    print("✓ 依赖方向没坏")
    return 0


if __name__ == "__main__":
    sys.exit(main())
