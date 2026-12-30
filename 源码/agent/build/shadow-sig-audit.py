#!/usr/bin/env python3
"""【修1119】影子源码 ↔ mod 真件：**签名一致性门禁**。

背景
----
`build/mod_core-shadow/` 里的 6 个文件是"Java 8 兼容的编译用影子"（真件用了模式匹配等
Java 16+ 语法，混进 `--release 8` 那一趟会编崩），因此两份**允许在实现体上漂移**。
但**签名不允许漂移**：agent 是按影子编译的，运行期真正被调用的却是 mod jar 里的真件
（真件由 FML 的类加载器加载）。影子多出一个真件没有的 public static 方法 ⇒
agent 编译期绿灯、运行期 `NoSuchMethodError` 或静默不生效——正是"整场哑火但日志全绿"的成因。

判据（保守，只拦危险方向）
--------------------------
* 影子有、真件没有的 `public/protected` 方法或字段 ⇒ **FAIL**（危险：编译期存在、运行期没有）
* 真件有、影子没有 ⇒ **WARN**（agent 只是看不到新 API，不会崩）
* 真件不存在（独立 agent 包）⇒ 整体 SKIP，退出 0

用法
----
    python3 build/shadow-sig-audit.py <shadow 目录> <真件目录>
退出码：0 = 通过/跳过；1 = 有 FAIL
"""
import re
import sys
from pathlib import Path

# public/protected 的方法或字段声明（去掉注解、泛型不影响"名字"判定）
DECL = re.compile(
    r"^[ \t]*(?:public|protected)[ \t]+"
    r"(?:(?:static|final|synchronized|abstract|native|transient|volatile|default)[ \t]+)*"
    r"(?:[\w.$<>\[\], ?]+[ \t]+)?"
    r"([A-Za-z_$][\w$]*)[ \t]*(\(|=|;)",
    re.M,
)


def signatures(path: Path):
    """返回 {'m:name': 行号, 'f:name': 行号}；解析失败返回 None。"""
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None
    # 去掉块注释与行注释，避免把注释里的示例当成声明
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    text = re.sub(r"//[^\n]*", "", text)
    out = {}
    for m in DECL.finditer(text):
        name = m.group(1)
        kind = "m" if m.group(2) == "(" else "f"
        if name in ("if", "for", "while", "switch", "return", "new", "class", "interface"):
            continue
        out.setdefault("%s:%s" % (kind, name), text[:m.start()].count("\n") + 1)
    return out


def main() -> int:
    if len(sys.argv) < 3:
        print("usage: shadow-sig-audit.py <shadow_dir> <real_dir>")
        return 2
    shadow_dir = Path(sys.argv[1])
    real_dir = Path(sys.argv[2])
    if not shadow_dir.is_dir():
        print("  SKIP 缺影子目录 %s" % shadow_dir)
        return 0
    if not real_dir.is_dir():
        print("  SKIP 缺真件目录 %s（独立 agent 包属正常）⇒ 签名门禁未执行" % real_dir)
        return 0

    fails, warns, checked = [], [], 0
    for shadow in sorted(shadow_dir.glob("*.java")):
        real = real_dir / shadow.name
        if not real.is_file():
            print("  · %-32s 真件不存在（影子独有，仅编译用）" % shadow.name)
            continue
        s_sig = signatures(shadow)
        r_sig = signatures(real)
        if s_sig is None or r_sig is None:
            warns.append("%s：解析失败，未校验" % shadow.name)
            continue
        checked += 1
        missing = sorted(set(s_sig) - set(r_sig))
        extra = sorted(set(r_sig) - set(s_sig))
        if missing:
            fails.append((shadow.name, missing))
        if extra:
            warns.append("%s：真件多出 %s（agent 看不到，无害）" % (shadow.name, ", ".join(extra)))
        if not missing and not extra:
            print("  · %-32s 签名一致 ✓（%d 项）" % (shadow.name, len(s_sig)))

    if checked == 0:
        print("  SKIP 没有可比对的真件 ⇒ 签名门禁未执行")
        return 0

    for name, missing in fails:
        print("  FAIL %s 影子有、真件没有：%s" % (name, ", ".join(missing)))
        print("       ⇒ agent 按影子编译会成功，运行期调真件必 NoSuchMethodError / 静默失效")
    for w in warns:
        print("  WARN " + w)

    if fails:
        print("\n❌ 影子签名门禁未通过（%d 个文件）⇒ 不编译" % len(fails))
        return 1
    print("\n影子签名门禁通过（比对 %d 个文件，%d 条 WARN）" % (checked, len(warns)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
