#!/usr/bin/env python3
"""构建期 ASM 重定位（**零新依赖**）：把 `org/objectweb/asm/**` 改写成 `com/terminalbane/shaded/asm/**`。

背景（为什么要有这一步）
    本 agent 是 javaagent，由**系统类加载器**加载；它此前把 ASM 以**原名**打进包里。一旦游戏侧
    （ModLauncher/Forge）带的 ASM 版本不同，同名类就会在类加载器之间打架 —— 症状是最难查的那一类
    （链路错配 / LinkageError）。重定位后两边各用各的，与版本无关。

为什么不用 Shadow 插件 / 不用 asm-commons
    协议第 3 条：只用已有依赖，新依赖必须先说明并等确认。
      · Gradle Shadow 插件 = 新构建期依赖 ⇒ 不用；
      · ASM 自带的 `ClassRemapper`（最省事的做法）= 住在 **asm-commons**（另一个 artifact，容器里只有
        它的**core**）⇒ 也不用。
    于是这里直接做**常量池级重写**：类型引用在 class 文件里都以 Utf8 常量存在（类名、描述符、签名、
    内部类表、注解描述符、MethodType…），改写这些 Utf8 就够了。

字符串字面量：**分树处理**（这里连着踩了两次，把结论钉死）
    两个方向都要顾到，缺一个都是 bug：
      · ASM 自己的 `Constants.isWhitelisted(String)` 里有 `"org/objectweb/asm/"`（ASM 给**自己的**类做反射白名单）
        ⇒ ASM 那棵树里，**字面量也必须改**，否则重定位后的 ASM 留一个"白名单认不出自己"的半残状态；
      · 我方的 `NeverTouch.java:32` 里也有 `"org/objectweb/asm/"`（**世界里的** ASM 永不触碰）
        ⇒ 我方那棵树里，**字面量必须保留**，否则就变成只护住自己、放任对手/框架的 ASM 被我们改写。
    所以规则是：
      · 默认（我方类树）：只改**类型引用**，`CONSTANT_String` 指向的字面量一律不动（= 保留语义指纹）；
      · `--move`（ASM 自身类树）：类型引用**与**字面量一起改（= 让 ASM 自洽）。
    构建脚本里还有一条**指纹完整性断言**：重定位后的 `NeverTouch.class` 必须仍含 `org/objectweb/asm/`。

用法：
    python3 构建/relocate-asm.py <入目录> <出目录> [--move]
      --move：把 `org/objectweb/asm/` 下的类**搬到**新包路径（用于 ASM 自身的类树）
    退出码：0 = 全部重写成功；2 = 参数/IO 问题；3 = 有类未能重写（**按失败处理，不静默降级**）
"""
import os
import sys

FROM = b'org/objectweb/asm'
TO = b'com/terminalbane/shaded/asm'

def relocate_class(data, protect_strings):
    """返回 (新字节, 改写的 Utf8 个数)。解析失败抛 ValueError。"""
    if len(data) < 10 or data[:4] != b'\xca\xfe\xba\xbe':
        raise ValueError('不是 class 文件（magic 不符）')
    pos = 8
    cp_count = int.from_bytes(data[pos:pos + 2], 'big')
    pos += 2
    # ── 第一遍：把常量池条目**原样切片**，并记下 String 常量引用的 Utf8 索引 ──
    entries = []          # [(tag, raw_payload_bytes, utf8_index_or_None)]
    str_refs = set()      # CONSTANT_String 指向的 Utf8 索引（= 字符串字面量）
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        start = pos
        if tag == 1:      # Utf8
            ln = int.from_bytes(data[pos:pos + 2], 'big')
            pos += 2 + ln
            entries.append((tag, data[start:pos], i))
        elif tag in (5, 6):   # Long / Double：占两个槽位
            pos += 8
            entries.append((tag, data[start:pos], None))
            i += 1
        elif tag in (3, 4):
            pos += 4
            entries.append((tag, data[start:pos], None))
        elif tag in (7, 8, 16, 19, 20):
            pos += 2
            entries.append((tag, data[start:pos], None))
            if tag == 8:
                str_refs.add(int.from_bytes(data[start:start + 2], 'big'))
        elif tag in (9, 10, 11, 12, 17, 18):
            pos += 4
            entries.append((tag, data[start:pos], None))
        elif tag == 15:
            pos += 3
            entries.append((tag, data[start:pos], None))
        else:
            raise ValueError('未知常量池 tag %d（偏移 %d）' % (tag, pos - 1))
        i += 1
    rest = data[pos:]     # 常量池之后（字段/方法/属性）原样保留：里面全是**索引**，索引不变

    # ── 第二遍：改写 Utf8（我方树保留字面量；ASM 树字面量一起改；见文件头说明）──
    changed = 0
    out_entries = []
    for tag, raw, uidx in entries:
        if tag == 1 and uidx is not None and not (protect_strings and uidx in str_refs):
            body = raw[2:]
            if FROM in body:
                nb = body.replace(FROM, TO)
                raw = len(nb).to_bytes(2, 'big') + nb
                changed += 1
        out_entries.append(raw)

    # ── 重建：头部 + 常量池（内容变、**索引与顺序不变**）+ 其余原样 ──
    buf = bytearray()
    buf += data[:8]
    buf += cp_count.to_bytes(2, 'big')
    for (tag, _old, _u), raw in zip(entries, out_entries):
        buf += bytes([tag])
        buf += raw
    buf += rest
    return bytes(buf), changed


def main():
    if len(sys.argv) < 3:
        print('用法：relocate-asm.py <入目录> <出目录> [--move]')
        return 2
    src, dst = os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[2])
    move = len(sys.argv) > 3 and sys.argv[3] == '--move'
    # move 模式 = ASM 自身那棵树 ⇒ 连字面量一起改；默认 = 我方类树 ⇒ 保留字面量（语义指纹）
    if not os.path.isdir(src):
        print('入目录不存在：%s' % src)
        return 2
    written = skipped = changed_total = 0
    for root, _dirs, files in os.walk(src):
        for f in files:
            p = os.path.join(root, f)
            rel = os.path.relpath(p, src).replace(os.sep, '/')
            if not rel.endswith('.class') or rel.startswith('module-info') or rel.startswith('META-INF/'):
                skipped += 1
                continue
            try:
                with open(p, 'rb') as fh:
                    data = fh.read()
                new, ch = relocate_class(data, protect_strings=not move)
            except Exception as e:      # noqa: BLE001 —— 构建期工具：任何异常都算失败，不静默
                print('重写失败（跳过）%s：%s' % (rel, e))
                skipped += 1
                continue
            out_rel = (TO.decode() + rel[len(FROM.decode()):]) if (move and rel.startswith(FROM.decode() + '/')) else rel
            op = os.path.join(dst, out_rel)
            os.makedirs(os.path.dirname(op), exist_ok=True)
            with open(op, 'wb') as fh:
                fh.write(new)
            written += 1
            changed_total += ch
    print('重定位 %s ⇒ %s：写出 %d 个类（改写 Utf8 共 %d 处），跳过 %d'
          % (os.path.basename(src), os.path.basename(dst), written, changed_total, skipped))
    if skipped > 0:
        print('❌ 有类未能重写 ⇒ 按失败处理（不静默降级）')
        return 3
    return 0


if __name__ == '__main__':
    sys.exit(main())
