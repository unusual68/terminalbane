# omnimobs 0.3.5 "面板外血量" 机制解析（2026-10-23）

> 样本：`运行取证/omnimobs-0.3.5.jar`（24.3MB）。反编译 CFR。
> 目的：解释「只改血 / 钉死为什么杀不动 omnimobs 的 boss」，以及怎么绕过。

## 一句话

它把 `getHealth / isAlive / isDeadOrDying` 三个**返回值**用自家 coremod 改写成了
`HealthManager._a/_b/_c`，而血量真正存在 **静态弱表 `HealthManager.healthValues`** 里，
并且这张表的 `put/remove/clear` 全部要过 `AccessChecker` 的**栈帧白名单校验**。

## 关键类

| 类 | 事实 |
|---|---|
| `coremod/GetHealthPatcherClassVisitor` | 只对 `BossEntity` 生效：把 `getHealth/isAlive/isDeadOrDying` 的 `return` 换成 `HealthManager._a/_b/_c` |
| `anticheat/HealthManager` | `private static final ProtectedWeakHashMap<BossEntity,Float> healthValues`；`_a`=`getOrDefault(e, e.getMaxHealth())`；`_b`=`!removed && _a>0`；`_c`=`_a<=0` |
| `anticheat/ProtectedWeakHashMap` | `put/putIfAbsent/replace/remove/clear/putAll/replaceAll` 先问 `AccessChecker.checkAccess()`，不通过就**静默不写** |
| `anticheat/AccessChecker` | 白名单 = `StackChecker.notCalledFromAllowedPackage` 判栈帧包名；`performPrivilegedAction(Runnable)` 用 ThreadLocal 临时放行 |
| `util/GetHealthModifyUtil` | 另有一个同步数据项 `DATA_MODIFY_GET_HEALTH_DELTA`（给“显示血量/死亡判定”打补丁用） |
| `entities/base/BossEntity` | `tick()`：`super.tick()`（含 baseTick 死亡检查）**之后**每 `healTimer` 周期 `heal(getHealAmount())` |
| `entities/iron_golem/IronGolem` | `extends BossEntity`；只 override `tick/hurt`，血量全部走 HealthManager |

## 为什么“只改血”杀不动

1. `setHealth(0)` 改的是原版同步项；`getHealth()` 被 coremod 改成读表 ⇒ 读回还是 160。
2. 字段指纹（HealthFieldProbe）写的是实体自己的数值字段 ⇒ 同样不在读路径上。
3. 反射 `healthValues.put(e, 0)` 被 `ProtectedWeakHashMap.put` → `AccessChecker` 拒绝，**静默不写**
   （它把 value 原样 return，看起来“成功”）。
4. 就算真写进去 0，`BossEntity.tick` 在 `super.tick()` 之后还会 `heal(...)`，下一 tick 血又回来
   —— 但死亡检查发生在 `super.tick()` 里，所以“每 tick 死亡检查前钉 0”仍然有效。

## 绕过办法（已实现 `OmniHealthBreaker.zeroHealthOnly`）

1. **直接读私有静态字段** `healthValues`（方法可能被 agent 类级封印，字段还在）；
2. 普通 `put` 后**读回验证**（不能信它返回的 value）；
3. 验证失败 ⇒ `Unsafe.staticFieldBase/Offset + putObject` 把整个字段换成**普通 `WeakHashMap`**
   （先 `putAll` 复制旧条目，再把目标放 0）。换表后它自己的 `put/get` 都走普通 map，
   不再受 `AccessChecker` 影响；
4. 顺带清 `iFrames / healTimer`；
5. 钉血 mixin 在 `baseTick` HEAD 再写一次 0 ⇒ `isDeadOrDying`（coremod 版读表）为真 ⇒
   `deathTime` 连续 +1 ⇒ 20 tick 后原版 `remove(KILLED)`。

## 边界

- 只对 `flashfur.omnimobs` 前缀生效（其它 mod 的自定义血量表仍需各自适配）；
- 换表是一次性写静态字段，若它自己在运行期重新赋值该字段（未见）会失效；
- 仍不调 die/remove，移除靠原版 deathTime ⇒ 无掉落。
