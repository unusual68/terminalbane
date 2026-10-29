# Changelog

## 修649 — 2026-10-29（看不清 / 滑动卡 / 上下按钮看不懂：用户实机截图反馈的三个问题）

> 用户 10:06 发来实机截图，三个反馈：**看不清**、**滑动有点卡**、**上下那两个按钮是干什么的**。
> 口径：selfcheck 全阶段通过（几何 1312 条 + S125~S128）；已装机、md5 双验。需重启游戏。
> 新增教训 L-32（滑动卡的真因）/ L-33（字号要按目标设备重定）。

### 1. 看不清 → 文字单独放大，几何不动

原因不是“面板太小”，是**参照物是 PC 界面**：它的 0.660 面板 + 9px 字是按“人眼离屏 50cm”定的，
塞进 6 寸手机就糊。改面板比例会破坏“像不像”，所以只放大**字**：

- 新增 `WanyueSkin.textScale()`：档位 0/1/2/3 ⇒ **1.00 / 1.15 / 1.30 / 1.45**，用 `PoseStack.scale` 在渲染层放大；
- 新配置键 `wanyueTextScale`（**默认 1**）+ 视觉页滑条 + 人话名，用户自己调到舒服；
- 说明文字从最淡灰 `TEXT_MUTED` 提到 `TEXT_DIM`（浅色面板上灰字糊着最伤可读性）；
- 徽标「剑 1/11」改成按**放大后**的标题宽度定位（否则字一放大就和标题叠在一起）。

### 2. 滑动卡 → 控件复用，只改坐标（这才是真因）

`relayoutContent` 原来是“删掉全部正文控件 → 按可见行重建”，拖动 60fps = 每秒上千次
`removeWidget` + `new` 控件 + 重注册监听。现在：**控件只建一次**，滚动只 `place()`/`setY()`/
`visible=false` 隐藏。另外 `flushScroll` 的丢弃条件从“且”改成“或”（慢速拖动不再攒到松手才生效）。

### 3. 「▲▼」看不懂 → 写成人话

那两个按钮是**正文翻页**（手机没有滚轮，内容超出一屏时才出现）。但只画箭头确实猜不出用途，
改成 **「▲ 上」/「▼ 下」**（教训：图标不是说明书，能写字就写字）。

### 4. 顺手修掉的截图缺陷

搜索框左边的“放大镜”原来连画 4 条直线边 ⇒ 截图里像个**复选框**。改成“细圆环 + 45° 短柄”。

### 5. 怎么知道它真的生效

| 判据 | 结果 |
|---|---|
| 文字放大接线 | ✅ S126：字段/读/写/人话名/界面入口 + 真的 `pose.scale` |
| 不漏画字 | ✅ S125：婉月分支里不许裸 `drawString`（除非自己乘了全局倍率） |
| 滚动不重建 | ✅ S127：`relayoutContent` 里不许出现 `buildWidget`/`removeWidget`/`addContentWidget` |
| 按钮有人话 | ✅ S128：必须含「▲ 上」「▼ 下」 |
| 门禁变异 | ✅ 四条全部实测判红（去掉 scale / 改回 buildWidget / 退回纯箭头 / 页签漏乘倍率） |
| 几何回归 | ✅ 1312 条仍全过（放大不动几何） |
| selfcheck | ✅ 全阶段通过 |
| 装机 | ✅ `STRICT_MD5_CHECK` 通过（本机 adf47fba… == 设备 adf47fba…） |

### 6. 落地状态

| 项 | 结果 |
|---|---|
| 构建 | ✅ mod `adf47fba18811360988de728f689fdef` |
| 回滚点 | `preCR649-*` |
| 经验账本 | ✅ 新增 L-32 / L-33 |

> 若放大 1 档仍嫌小：配置里把 `wanyueTextScale` 调到 2 或 3（或视觉页拖滑条），即时生效。
## 修648 — 2026-10-29（按参照物源码重做婉月皮肤：比例/配色/控件形态逐条对齐）

> 用户发来视频（BV1eqWF6nEC3《开源自定义UI》，源码就是他先前给的 `wanyue-n-key-ui.zip`），
> 并指出「成品应该是这个模样」。本轮**逐行读参照物源码**，把修647 里我自己发挥的东西全部撤掉。
> 口径：selfcheck 全阶段通过（几何断言 1312 条 + S121~S124）；已装机、md5 双验。需重启游戏。
> 新增教训 L-31。

### 1. 修647 错在哪（三条，都是“我自己发挥”）

| 我做的（修647） | 参照物实际 | 现在 |
|---|---|---|
| 面板占屏 0.92×0.92 | **0.660×0.780** | 改回参照物比例 |
| 行 = 白色圆角卡片 + 发丝边 | 行 = 字 + 右侧控件 + 一条细分隔线（**没有卡片**） | 去掉卡片 |
| 页签选中 = 实心近黑块 | 选中 = `0x1434383F` 淡灰底 + `0x24323840` 细边 | 改回淡灰 |
| 底栏一条「保存并关闭」大按钮 | 保存/重置在**顶栏**（46×18 胶囊） | 移到顶栏 |
| 深色暗幕背景 `0x66000000` | 极淡白纱 `0x18FFFFFF` | 改回白纱 |

### 2. 现在与参照物的对应关系（公式逐行翻译自 `updateGeometry()`）

```text
panelW = min(w-16, max(300, w*0.660))     panelH = min(h-16, max(260, h*0.780))
headerH = max(30, panelH*0.115)           sidebarW = clamp(panelW*0.205, 76, 116)
contentX = panelX + sidebarW + max(8, panelW/48)
contentRight = panelX + panelW - max(10, panelW/36)
searchH = max(20, min(28, panelH/12))     searchY = panelY + headerH + 10
行高：开关 28 / 数值 42 / 文本 44（参照物 drawOption 的三个分支）
```

**我方比参照物多出的只有一层页片**：它 4 个类目就装完，我方 8 类共 69 页 ——
页片固定一行 + 左右翻页（教训 L-30：折行会把正文带挤没）。

### 3. 有意保留的两处差异（都不是“没照做到”）

1. **顶栏放「刷新」而不是「重置」**：参照物是「重置/保存」，但“把全部配置恢复默认”
   在 `docs/20-危险开关清单.md` 里正是要防的动作 —— 会连带把安全模式、封印名单、保护键一起改掉。
   同一个位置放刷新（重读 agent 统计后重建本页），语义安全且真有用。门禁 **S124** 钉住“没有一键重置”。
2. **搜索框暂时是静态的**：参照物的搜索是输入框（可打字）；我方 69 页里页片已能定位，
   真输入框要接管 EditBox 与键盘焦点，属于下一轮的活。这一轮先把**外观与命中位置**做对，
   文案写“按页片切换”而不是假装能搜 —— 不制造“看着能用、点了没反应”的假象。

### 4. 怎么知道它真的生效

| 判据 | 结果 |
|---|---|
| 比例断言 | ✅ 用 1600×900 **反推**比例，与参照物 0.660/0.780/0.115/0.205 逐项相等 |
| 几何断言 | ✅ 1312 条（13 分辨率 × 7 页片数 + 反推链 + 行高常量） |
| 接线门禁 | ✅ S121 比例 / S121b 推导链 / S122 无实色黑 / S123 行高 28·42·44 / S124 无一键重置 |
| 门禁变异 | ✅ 比例改回 0.92⇒S121 红；改实色黑⇒S122 红；行高改 36⇒S123 红；塞回一键重置⇒S124 红 |
| selfcheck | ✅ 全阶段通过 |
| 装机 | ✅ `STRICT_MD5_CHECK` 通过（本机 bc3ef294… == 设备 bc3ef294…） |

### 5. 落地状态

| 项 | 结果 |
|---|---|
| 构建 | ✅ mod `bc3ef294e54e0ce1296157f463410af7` |
| 装机 | ✅ md5 双验一致 |
| 回滚点 | `preCR648-*`（配置里 `wanyueUi=false` 仍可立即回旧皮肤） |
| 经验账本 | ✅ 新增 L-31（参照物给了源码就必须抄数，不能凭“看着像”） |

> 仍然可用 `wanyueUi=false` 一键回旧皮肤；旧皮肤三条路径一行代码没删。
## 修647 — 2026-10-29（控制台换皮肤：纯白圆角面板，参照 wanyue-n-key-ui）

> 用户要求：把「我方模组」的界面换成参照物那套；按钮怎么调由助手按这个 UI 自行决定。
> 口径：selfcheck 全阶段通过（新增 ④w 几何回归 + S115~S120）；已装机。需要重启游戏生效。
> 新增教训 L-29（判据顺序）/ L-30（会增长的带会抢别人的预算）。

### 1. 换了什么

参照物是一套「纯白圆角面板 + 深色文字 + 胶囊页签 + 圆角开关/滑条」的 N 键设置界面。
我方控制台（BaneConfigScreen，69 页 / 8 大类）现在按它重排：

| 部位 | 旧（原版/终端皮肤） | 新（婉月皮肤） |
|---|---|---|
| 背景 | 不铺 / 青色玻璃暗幕 | 压暗世界 + 白色圆角面板 + 三层投影 |
| 大类导航 | 顶部一行 8 个小页签 | 左侧竖排 8 个胶囊（选中=近黑底白字） |
| 页片 | 顶部多行页片 | 内容区一行页片 + 左右翻页（窗口跟着当前页走） |
| 行 | 深色行底 + 青蓝描边 | 白色圆角卡片 + 发丝边，名称在左、控件在右 |
| 开关 | 原版灰按钮 / 青色轨道 | 圆角轨道 + 白圆钮（开=近黑，关=浅灰） |
| 滑条 | 原版滑条 / 6px 细轨 | 细轨 + 深色进度 + 白圆钮，数值画在名称行右端 |
| 枚举 | 「§e 值 (点击切换)」宽按钮 | 右侧胶囊（去掉「(点击切换)」尾巴） |
| 文本 | 深色 InputBox 边框 | 无边框 + 深字（白底上不会变成一块黑方块） |
| 底栏 | ▲/▼/⤒ + 保存并关闭（同色） | 同样三个小按钮 + 近黑主按钮「保存并关闭」 |

### 2. 按参照物「自己决定」的按钮调节（这几条是取舍，不是照抄）

1. 开关/枚举/按钮放到名称同一行右侧，滑条/文本框放下一行 —— 参照物就是这样分两类的，
   而「同一行」这个区分在手机上能多显示 2~3 行（行高 36 不涨，只是把控件挪到右边）。
2. 保存按钮做成「主按钮」（近黑实心白字），其余按钮浅灰 —— 参照物里主操作是唯一的黑块。
3. 页片只留一行 + 左右翻页（参照物里页片是一行滚动的）。多行页片会把正文带挤没，见 §3。
4. 文字颜色码整体映射（§f→§0、§7→§8、§a→§2…）。页面里有 600 多处文案带颜色码，
   它们全是按深色底挑的；铺到白底上会变成白字白底。映射成深色系等价物后语义不变、可读性保住，
   且这 600 处文案一行都没改。
5. 说明行按折行数算高度（ModernOption.heightFor）。白底上说明文字必须折行，
   固定 24px 会把下一行压掉 —— 这是「白底」和「深色条」在排版上的真实差别。

### 3. 过程中被机器抓到的两个真问题

① 新皮肤被旧开关挡住（→ 账本 L-29）
render 里原本是 if (vanillaUi) {...} else if (fancyUi) {...}，而上一轮把 vanillaUi 的默认值
改成了 true 并写进了用户配置 ⇒ 新皮肤那条分支永远走不到。
修法：新皮肤判定放在最前（WanyueSkin.active() 先于 vanillaUi），并单独一个键 wanyueUi，
关掉它才回落到旧皮肤。门禁 S115/S116 用位置比较钉住（出现过但排在后面 = 仍然无效）。

② 页片折行把正文带吃光（→ 账本 L-30）
第一版让页片按宽度自动折行。tests/TestWanyueLayout.java 第一次运行就报 43 条：
「正文带为正 480x270 chips=26」「大类页签不压底栏 300x200」。
折行是乘法（行数×行高），别的带是加法 ⇒ 屏幕越矮抢得越狠。
修法：页片固定一行 + 左右翻页；大类页签高度由可用高度反算（10px 下限 + 1px 间距兜底）。
现在每个带高度都是常数，正文带高度与内容无关。

### 4. 怎么知道它真的生效（不是「我觉得应该生效」）

| 判据 | 结果 |
|---|---|
| 编译 | ✅ mod 构建通过（build-mod/build/reobfJar/output.jar） |
| 几何回归 | ✅ tests/TestWanyueLayout.java 1100 条断言全过（13 种分辨率 × 7 种页片数） |
| 几何变异 | ✅ 把页片改回折行 ⇒ 立刻 21 条判红（含 240×180 / 300×200） |
| 接线门禁 | ✅ S115~S120 六条（判据顺序 / 每控件 / 每行类 / 配置五件套 / 几何类不依赖 MC / 页片不许折行） |
| 门禁变异 | ✅ 删掉婉月前置分支 ⇒ S115 判红；BaneTab 顺序改反 ⇒ S116 判红 |
| 交互自查（静态） | ✅ 补了右上角关闭钮的点击接管；行悬停矩形改用“该行自己的高度”（折行行的下半截不再失效） |
| selfcheck | ✅ 全阶段通过 |
| 装机 | ✅ 见 §5（md5 双验） |

### 5. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过 |
| 构建 | ✅ mod `fedd64ad712e8cdaf676db402ae25cc9`（2926375 B） |
| 装机 | ✅ `STRICT_MD5_CHECK` 通过（本机 fedd64ad… == 设备 fedd64ad…） |
| 回滚点 | `preCR647b-20261028-172233`（另：配置里 `wanyueUi=false` 立即回旧皮肤，不必回滚 jar） |
| 经验账本 | ✅ 新增 L-29 / L-30 |

> 回退开关：terminalbane.properties 里 wanyueUi=false ⇒ 立刻回到原版/终端皮肤。
> 旧皮肤的两条路径一行代码都没删，只是被排在了新皮肤后面。

## 修646 — 2026-10-28（星空灰白块的真因；护手补上星空）

> 用户要求：① 星空"先改成这一版"；② 护手也要有星空。
> 过程中发现上一版有个**渲染 bug**（灰白块），一并修掉。
> 口径：selfcheck 全阶段通过（新增 T1a）；已装机。**需要重启游戏生效。**
> 新增教训 L-28。

### 1. 灰白块的真因：半透明层的 rgb 不乘 alpha（L-28）

用户截图里剑上是**大片规律排列的灰白色方块**。查下来是 shader 的写法问题：

```glsl
// 修645 及之前
vec4 outColor = vec4(cosmic, cosmicMaskAlpha(color.a, star) * vertexColor.a * ColorModulator.a);
```

`rgb` 是**完整星空色**，只有 `a` 变小。在半透明混合下等于"用很小权重叠一层**完整亮度**的颜色"，
而剑身有多层 quad + 多帧动画叠加 ⇒ 低 alpha 处的亮色不断累积 ⇒ 灰白。

**我上一轮为了修"边缘那一格"把最外格 alpha 从 70 压到 8，反而让这个问题更显眼**
——alpha 越低，rgb 相对越亮。

**修法**（三个星空 shader 全改：item / entity / armor）：

```glsl
float maskA = cosmicMaskAlpha(color.a, star);
vec3 cosmicFaded = cosmic * maskA;
vec4 outColor = vec4(cosmicFaded, maskA * vertexColor.a * ColorModulator.a);
```

### 2. mask 重做：刃部照抄上一版，护手新增星空

| 区域 | 做法 |
|---|---|
| 刃部 y0..9 | **形状逐像素照抄修644**（用户"先改成这一版"），实测差异 = **0** |
| 护手/柄 y10..15 | **新增星空**：每行最宽段铺满，中心浓（182）两侧淡（90/2） |
| alpha 量级 | 统一成参照物量级 **2 / 90 / 182**（原来 8/60/185 混着两套值） |

实测：621 品红 / 覆盖率 82% / alpha 3 种 / 细段被铺 0 px / 刃部形状差异 0。

### 3. 门禁：新增 T1a（rgb 必须按 alpha 衰减）

扫描每个含 `cosmicMarkerType` 的 fsh，必须存在 `vec3 ...Faded = cosmic * ...maskA`。
**逐文件判定、逐文件报结论** —— 第一版用全局布尔，导致变异测试里同时出现
"✗ 失败"和"✓ 通过"两条自相矛盾的行（那是记录说谎）。

变异测试：去掉 `* maskA` ⇒ 立刻报"星空 rgb 未按 alpha 衰减（会出灰白块）"。

### 4. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过（新增 T1a） |
| 构建 | ✅ agent `d4d4e56c53ac3643474351e6db26e842`｜mod `d9f67820ed66d8ddb34c9b53cdff1e4c` |
| 装机 | ✅ md5 双验一致；装机 jar 里 T1a 三条全过、护手 alpha 已写入 |
| 回滚点 | `preCR646-*` |
| 经验账本 | ✅ 新增 L-28 |

### 5. 下一局验收（**必须重启**）

1. 剑上**不再有灰白方块**；
2. 刃部星空与上一版**观感一致**（形状没动）；
3. **护手/柄也有星空**了；
4. 边缘不再有"被占了一格"的突兀感（最外格 alpha=2，几乎透明）。

---

## 修645 — 2026-10-28（"生物看不见"的真根因：批准名单只增不减）

> 用户第四局。本轮新增的诊断日志**一次锁定根因**——不是护栏判据的问题，是批准名单被污染。
> 口径：selfcheck 全阶段通过（新增 ④q8）；已装机。**需要重启游戏生效。**
> 新增教训 L-27。

### 1. 诊断日志一次锁定（修644 埋的伏笔生效了）

本局日志头两行就是答案：

```
[修644 整类封印来源] …AdamanshockEntity ← sealClasses 条目 [AdamanshockEntity]（共 193 条）
[修644 护栏判定] …AdamanshockEntity#m_8107_ seal=true namedByUser=true isEntity=true ⇒ 放行
```

本局统计：**320 次护栏判定，全部放行**，其中 **299 次 `namedByUser=true`**。

而配置文件里 `sealClasses` **只写了 1 条**（`WardentitanEntity`）。
本机用 `AgentConfigLoader.load` 加载同一份真实配置：**7 条**。
运行时：**193 条**。

### 2. 根因：`Proposals.poll` 收集了 `now2` 却从未使用

```java
LinkedHashSet<String> now2 = new LinkedHashSet<String>();   // 收集"当前批准列表"
for (String ln : Files.readAllLines(ap.toPath(), ...)) {
    ...
    if (APPROVED_LAST.add(dot)) {        // 只 add，从不 remove
        cfg.sealClasses.add(dot);        // 加了就永久在
        cfg.sealClasses.add(slash);      // 而且点号+斜杠各一条 ⇒ 条数翻倍
    }
}
// now2 到这里都没被用过 —— 删文件里的条目不会撤销任何东西
```

后果链：历史点过的批准按钮 ⇒ 实体类进了 `sealClasses` ⇒ 护栏看到
`namedByUser=true` 就"尊重用户意图"放行 ⇒ 实体被整类封印 ⇒ **看不见**。
而那个"用户"早就忘了自己批过什么——`terminalbane-agent.log.old` 里有 **465 条**
`[修626-BJ 提议] 已按你的批准纳入封印`。

**修法**：文件是唯一真相源。每轮 poll 后，把本次**没读到**的条目从
`APPROVED_LAST` 与 `sealClasses`（点号+斜杠）里撤掉，并记 `[修645 撤销批准]`。

### 3. 顺带补的诊断：谁在往 sealClasses 里加

`[修645 谁加的]` —— 每个类第一次命中整类封印时打一次调用栈（最多 40 个类）。
这次没用到它（修644 的条目名已经够定位），但留着给下次。

### 4. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过（新增 ④q8 批准可撤销） |
| 构建 | ✅ agent `d4d4e56c53ac3643474351e6db26e842`｜mod `85f4110d37b89e6f2e3dd73f788db883` |
| 装机 | ✅ md5 双验一致 |
| 回滚点 | `preCR645-*` |
| 经验账本 | ✅ 新增 L-27 |

### 5. 下一局验收（**必须重启**）

1. **模组生物应当能看见了**（这是第一次真正对准根因）；
2. 日志里搜 `[修645 撤销批准]` —— 如果有，说明清掉了历史污染；
3. 日志里 `[修644 护栏判定]` 的 `namedByUser=true` 条数应当**大幅下降**
   （之前 299 条），降到只剩配置里真正写的那几条。

---

## 修644 — 2026-10-28（剑边框剩一格；护栏"没打日志"的二义性；取证切分错误）

> 用户第三局报两件事：① 剑的边框**有一格被星空占据**（"只需要修好它，不要把护手的星空弄没了"）；② 模组生物看不见。
> 口径：selfcheck 全阶段通过；已装机。**需要重启游戏生效。**
> 新增教训 L-26。

### 1. 我上一轮的取证结论是**错的**（L-26）

修643 之后我拿 `terminalbane-agent.log` 按时间切分（`awk '/21:43:45/,0'`），
统计出"本局仍有 52 个实体类被封 ⇒ 护栏没生效"，并准备再改护栏。

**这个结论是假的。** 该日志是多进程共用的，混了 20+ 个 session 标签
（`«3926»` `«a253»` `«bb4b»` `«83de»` `«7158»` …），而且**时间戳会倒退**
（21:50 的行后面跟着 14:13 的行）。按时间切出来的"本局"里混着历史局的记录。

按 **session 标签**重取后，真实情况是：

| 局 | 修640 | 修642 | 修643 |
|---|---|---|---|
| 实体类被封 | 0 | 13 | **本机复现：0** |

本机用装机 jar 模拟本局配置（`sealClasses` 只有 1 条）跑真实类：
`WardentitanEntity`（配置点名）⇒ 封 20 个方法；`BallEntity` / `StarlightDeathEntity` ⇒ **null，一个没封**。
**修643 的护栏是生效的。**

### 2. 护栏"没打日志"的二义性（本轮补上）

护栏日志 0 条有两种可能，修法完全不同，而旧日志分不出来：

- ① `seal=false`，**根本没走到**护栏（封印发生在别处）；
- ② 走到了，但判成"非实体"放行。

新增 `[修644 护栏判定]` 逐次留痕，一次打印四件事：
`seal` / `namedByUser` / `isEntity` / `injected` ⇒ 放行或拦下。
只在**有封印意图时**才打，量很小。可用 `-Dtb.entityGuardTrace=0` 关闭。

### 3. 剑的边框剩一格：只压边缘 alpha，形状一格不动

用户明确要求"不要把护手的星空弄没了"，所以这次**不删任何一格**，只改 alpha 曲线：

| 位置 | 修643 | 修644 |
|---|---|---|
| 最外一格 | 70 | **8**（≈3%，几乎只剩原贴图） |
| 次外 | 70 | 60 |
| 中心 | 185 | 185 |

形状规则**完全照抄修643**（每帧只铺上 10 行 / 只铺该行最宽段 / 宽度≤2 不铺 / y8..9 只铺右半）。
实测：405 品红 / 覆盖率 54%（参照物 51%）/ alpha 3 种 / **细段被铺 0 px** —— 与修643 逐格一致，
只是边缘那一格从"暗星空"变成"几乎看不见"。

### 4. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过 |
| 构建 | ✅ agent `4d6e3c3f23c798d25bfb3098be1163f7`｜mod `85f4110d37b89e6f2e3dd73f788db883` |
| 装机 | ✅ md5 双验一致；装机 jar 里 mask 审计通过（细段被铺 0 px） |
| 回滚点 | `preCR644-*` |
| 经验账本 | ✅ 新增 L-26 |

### 5. 下一局验收（**必须重启**）

1. 剑柄两侧的小装饰块**不再有星空格子**（护手/柄的星空应当还在）；
2. 日志里搜 `[修644 护栏判定]`：
   - 如果**有**这一行且显示 `isEntity=true ⇒ 拦下` ⇒ 护栏工作正常；
   - 如果**有**这一行但显示 `⇒ 放行` ⇒ 看 `namedByUser`/`injected` 哪个为真，我按它定因；
   - 如果**完全没有**这一行 ⇒ 封印绕过了护栏（`seal=false` 就走了别的路），我按这个方向查。

---

## 修643 — 2026-10-28（修642 的护栏**没生效**：类名大小写；剑的边框仍有一格星空）

> 用户开第二局报两件事：① 如图1，剑的边框**有一格被星空占据**；② 模组生物**还是看不见**，能杀一些杀不完全。
> 口径：selfcheck 全阶段通过（T1b 扩到四条判据）；已装机。**需要重启游戏生效。**
> 新增教训 L-24 / L-25。

### 0. 取证核对

本局日志 `[完整性] agent md5=9a146f6a…` / `mod md5=3571cc78…` —— 与修642 装机版一致 ⇒ 这一局验的是修642。

### 1. 修642 的实体护栏**一次都没生效**（L-24）

本局日志：`[修642 实体类护栏]` **0 条**，而实体照旧被整类封印 141 个（指纹追封 54 条/52 类）。
护栏没打日志 = 判据从未判定"这是实体类"。

**根因是大小写**：运行时取不到 mod 类的上层字节（`[修633 保活] 运行期字节读不到` 本局 40 条），
判据退化成"只看直接父类名的形状"。真实继承链：

    BallEntity → Titangodentity → AnimatedEntity → net.minecraft.world.entity.PathfinderMob

`Titangodentity` 结尾是**小写** `entity`，而判据写的是 `endsWith("Entity")`（大写 E、大小写敏感）
⇒ 漏掉它 ⇒ 它的**所有子类**都被判成"不是实体" ⇒ 护栏形同虚设。

更隐蔽：`Titangodentity` **自己**命中了 `contains("LivingEntity")`（另一条判据），
所以它被封时护栏是工作的——只有子类漏了。日志看起来完全正常。

**修法**：类名形状判据一律 `toLowerCase()` 后比较；补 `endsWith("mob")` / `pathfindermob` 等；
另加"已确认实体基类"缓存，父类先被见过时让子类也能命中。

**验证**（本机拿真实 jar 跑 `Repro.java`）：

| 类 | 修642 | 修643 |
|---|---|---|
| `Titangodentity` | true | true |
| `BallEntity` | **false** | true |
| `WardentitanEntity` | **false** | true |
| `AnimatedEntity` | true | true |

### 2. 剑的边框仍有一格星空（L-25）

修642 把 mask 从"全铺+纯255"改成了"两侧各留 1px + alpha 渐变"，但**规则理解错了**。
逐行对照参照物才得到真规则：

| 行 | 参照物做法 |
|---|---|
| y 0..7 | **只铺该行最宽的那一段**，整段铺满（装饰段 (2,3)/(2,4) 不铺） |
| y 8..9 | 只铺最宽段的**右半** |
| y 10..15 | **完全不铺**（护手/柄） |
| 边缘 | 靠 **alpha 渐变**（185→70）做过渡，**不是靠留白** |

我上一版按"两侧各留 1px"推广到所有段 ⇒ **宽度 3 的装饰段只剩中间 1 格被画成星空**
⇒ 正是用户报的"边框有一格被星空占据"。

**修法**：按上表重做。实测 405 品红 / 覆盖率 54%（参照物 51%）/ alpha 4 种 / 装饰段全部保留原贴图。

### 3. 门禁扩展（T1b 从三条加到四条）

新增第 4 条：**细段被铺必须为 0** —— 扫描 mask 每行的连通段，宽度 ≤2 的段若被铺星空即判红。
变异测试：把所有段都铺 ⇒ 报 `细段被铺 18 px` 并判红。

### 4. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过 |
| 构建 | ✅ agent `66be1367c9e8c723321cfad045f40da3`｜mod `babe7bcb83d72b983a878be709b21084` |
| 装机 | ✅ md5 双验一致；**装机 jar 里的 agent** 对 4 个真实类全部判为实体 |
| 回滚点 | `preCR643-*` |
| 经验账本 | ✅ 新增 L-24 / L-25 |

### 5. 下一局验收清单（**必须重启**）

1. 日志里应出现 **`[修642 实体类护栏] … 拒绝整类封印`**（这是护栏真的生效的唯一证据，上一局 0 条）；
2. 模组生物**能看见**、剑**能打死**；
3. 剑身装饰块（剑柄两侧的小凸起）**不再有星空格子**。

---

## 修642 — 2026-10-28（用户实机报三症状：剑边框 / 生物看不见 / 剑杀不死）

> 用户开了一局，报三件事：① 剑的边框有问题；② 别的模组生物看不见（`/say @e` 能搜到、`/forge entity list` 也能搜到）；③ 剑的左右键杀不了。
> 口径：selfcheck 全阶段通过（新增 ④q7 与 T1b）；已装机。**需要重启游戏生效。**
> 新增教训 L-21 / L-22 / L-23。

### 0. 取证核对（先做这个）

`terminalbane-agent.log` 本局启动行：agent `cc3e4692…`、mod `310720aa…`，与装机一致 ⇒ 这一局日志可作为当前代码的验收证据。

### 1. 症状②③是同一个根因：141 个实体类被整类封印（L-21）

本局日志统计，**141 个实体类被整类封印**，按判据拆分：

| 判据 | 条数 | 涉及实体类 |
|---|---:|---:|
| 修626-AM 指纹追封 | 114 | **52** |
| 修626-P 前缀封印 | 36 | 13 |
| 修330 攻击/清实体链 | 21 | 10 |
| 修326 渲染类 / 修626-AL 漂移 | 12 | 1 |

整类封印后：`tick`/渲染/同步全变 no-op ⇒ **看不见**；存活/移除判定恒为默认值 ⇒ `/say @e` 搜不到
（`/forge entity list` 走另一张表 ⇒ 还能搜到）；`hurt`/`die` 也成了 no-op ⇒ **剑打不死**。

**这是修639 的原样复发。** 修639 的修法是给「修330 清实体链」**一条路**加实体判据；
而把类送进封印的入口有 **9 处**，主凶恰恰是它没覆盖的「指纹追封」。这正是账本 L-11 的第二次复发。

**修法（不补路，找汇合点）**：9 处 `seal = true` 全部汇合到 `BytecodeEditor` 里
`decideMethod` 之前那一处 ⇒ 在那里加一次判据，覆盖全部自动判据。

新增 `agent/EntityGuard.java`：
- 沿**父类链**向上判（最多 16 层，用 loader 逐层取字节），**不是**只看直接父类（L-22，见下）；
- **用户显式点名放行**（这条护栏治的是"自动判据误判"，不是"不许手动封实体"）；
- **对手注入的方法照封**（`handler$…` / `yukari$…`）——拦的是"整类封掉实体"，不是"不许封注入代码"。

### 2. L-22：第一版判据对本局这 141 个实体**一个都拦不住**

拿设备上真实的 jar 看继承链：

    BallEntity → Titangodentity → AnimatedEntity → net.minecraft.world.entity.PathfinderMob

直接父类 `Titangodentity` 里**一个 entity 形状词都没有**。第一版"按名字形状判直接父类"的判据，
只对我自己用 ASM 造的、直接继承 `LivingEntity` 的替身有效 —— 典型的 L-13（替身必须复现事故）。

已改成沿父类链向上走；测试替身也改成**三级链**（含一个名字无形状词的中间层）。

### 3. 症状①：mask 铺满 + alpha 纯 255 ⇒ 硬边框

对照参照物 mask 的实测数据：

| | 品红像素 | 剑身不透明 | 覆盖率 | alpha 取值 | 边缘留白 |
|---|---:|---:|---:|---:|---:|
| 参照物 | 388 | 756 | **51%** | 124 种（2..182，**无 255**） | 有（每行两侧各留 1px） |
| 我们（修640/641） | 756 | 756 | **100%** | **1 种（全是 255）** | **0** |

⇒ 整把剑（含剑柄、护手、quad 边界）都被糊成星空，边缘没有任何过渡 ⇒ 看起来就是"有边框"。

**修法**：按参照物的规律重做 mask —— 每行只铺剑身**中间**那段（两侧各留 1px 给原贴图），
alpha 按离中心距离分 6 档渐变。实测结果：396 个品红像素 / 覆盖率 52% / alpha 6 种 / 边缘留白 360 px。

新增门禁 **T1b**（`tools/shader-protocol-audit.py`）：覆盖率必须 35%~70%、alpha 不许全是 255、
必须存在"剑身不透明但 mask 透明"的像素。变异测试：换回全铺+纯255 ⇒ 立刻报
`覆盖率 100%｜alpha 种类 1｜边缘留白 0 px` 并判红。

### 4. L-23：本轮两次"变异测试假绿"（都记进账本了）

1. 断言拿**整个类**的调用数统计，而替身有两个方法、只封了一个 ⇒ 判据恒为 false ⇒ 变异测试全绿；
   改成**逐方法**判（`isNeutralized(bytes, method)`）。
2. 变异脚本的字符串替换**根本没匹配上**（没加 assert）⇒ 那一轮变异测试什么都没测。
   现在变异脚本一律 `assert s != before`，并补一条前置断言"这条自动路径确实会封普通类"。

### 5. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过（新增 ④q7 实体护栏 + T1b mask 覆盖与渐变） |
| 构建 | ✅ agent `9a146f6a199c26602522d6c74bee2fa0`｜mod `3571cc780215baa745f1c45b0632709a` |
| 装机 | ✅ md5 双验一致；装机 jar 里 mask = 396 品红 / 覆盖 52% / alpha 6 种 |
| 回滚点 | `preCR642-*` |
| 经验账本 | ✅ 新增 L-21 / L-22 / L-23 |

### 6. 下一局验收清单（**必须重启**）

1. **模组生物能看见**（放一只 ultimateskeletons 的怪，确认可见、能被打）；
2. **剑能打死它们**（左键/右键各试一次）；
3. **剑身没有硬边框**：星空在剑身中间、边缘能看出原贴图的描边；
4. 日志里应出现 `[修642 实体类护栏] … 是实体/生物类本身 ⇒ 拒绝整类封印`，且**不再**有成批实体被整类封印。

---

## 修641 — 2026-10-28（修640 的星空**一次都没显示过**：mask 被旧图覆盖；顺带修 3 个静默失效）

> 上一轮修640 宣布「已装机、需重启生效」。这一轮逐字节读**装机 jar**，发现它根本没生效。
> 口径：selfcheck 全阶段通过（新增 2 道门禁）；已装机。**需要重启游戏生效。**
> 新增教训 L-16 ~ L-19。

### 1. 主结论：修640 的星空从未显示过（P0）

读 `build-mod/build/reobfJar/output.jar` 里的 `bane_sword_2d_mask.png`：

| 图 | 尺寸 | 非透明像素 | 品红标记像素 |
|---|---:|---:|---:|
| 修640 之前（旧灰度遮罩） | 16×144 | 2304 | **0** |
| 修640 声称的新图 | 16×144 | 270 | 270 |
| **实际进 jar 的那份** | 16×144 | 2304 | **0** |

⇒ `cosmicMarkerType()` 恒返回 -1 ⇒ 三个替换式 shader 永远走非标记分支 ⇒ **星空一次都没画出来**。

**根因**（L-16）：`构建/build-mod.sh` 先 `cp -r 源码/mod_res/.` 再 `cp -r 源码/mod_tex/.`，**后写覆盖先写**；
`bane_sword_2d_mask.png` 两个目录里都有，新图写进了 `mod_res`，旧灰度图一直在 `mod_tex`。
修640 的"验证"数的是 `mod_res` 里那张**没进 jar** 的图。

**修法**：二进制资源只留一份（放 `mod_tex`），删掉 `mod_res` 里的同名副本。

### 2. 照抄的非目标分支与 1.20.1 原版**不等价**（L-15 从"风险"变成"事故"）

把原版 `client.jar` 里的三个 shader 解出来逐行对照，发现照抄参照物包时改掉了这些**非目标**行为：

| 位置 | 原版 1.20.1 | 照抄后 | 后果（对**所有**物品） |
|---|---|---|---|
| item/entity vsh 雾距离 | `fog_distance(ModelViewMat, IViewRotMat * Position, …)` | 少了 `IViewRotMat` | 雾距离算错 |
| item/entity vsh 顶点色 | `minecraft_mix_light(…, Normal, Color) * lightmap` | 只有 `Color * lightmap` | **丢方向光**，掉落物/手持物变平 |
| 三个 fsh 的丢弃阈值 | 先 `color = tex*vertexColor*ColorModulator`，再 `if (color.a < 0.1)` | 乘法之前就 discard | 半透明边缘阈值变了 |
| 三个 fsh 的 overlay | 原版**不混** overlay | 混了 `overlayColor` | 受伤闪红/附魔覆盖被改 |
| armor json 的 blend | 有 `blend` 段 | **丢了** | `BlendMode` 走默认 `disableBlend()` ⇒ 半透明盔甲边缘变硬 |
| 三个 json 的 samplers | `[Sampler0, Sampler2]` | 多了 `Sampler1`；item/entity 还少了 `Light0/Light1_Direction` | 多占纹理单元 / 光照 uniform 不上传 |

**修法**：三个 `.json` **从原版复制**，只追加我们自己的 uniform；三个 `.vsh` / `.fsh` 的**非目标分支整段还原成原版**，
只有 `if (ctype >= 0)` 分支是我们自己的。

### 3. 新增总开关 `CosmicEnabled`（治"关掉 fancySword 也没用"）

替换式 shader 由**原版**注册，星空不再受"有没有挂附加层"控制 ⇒ 原来的 `fancySword` / `swordSpace`
会变成**死键**。改为：

- glsl 里 `uniform float CosmicEnabled;`，`< 0.5` 时标记像素**直接 discard**（不能掉进原版分支，否则品红会画到剑身上）；
- json 里**也要登记**（L-18：`ShaderInstance` 按 json 名单建 Uniform，只写 glsl 等于没接线）；
- `BaneCosmicShaders.tickFrame()` 每帧写；**同时判「实例身份变了」**——资源重载会重建 ShaderInstance，
  只判值变了会让开关静默回默认。

### 4. 删掉"注册了不存在的资源"（L-17）

`BaneCosmicShaders` 仍在注册 `bane_glow` / `bane_cosmic` / `bane_space`，而这三个的 9 个资源文件修640 已删
⇒ 每次启动刷三条"注册失败"。现在只注册资源确实存在的三个：`bane_lightning` / `bane_bolt_gold` / `bane_bolt_rainbow`。

### 5. 新增两道门禁（都做过变异测试）

| 工具 | 判据 | 接在哪 | 变异测试 |
|---|---|---|---|
| `tools/asset-conflict-audit.py` | ① `mod_res` 与 `mod_tex` 同名文件内容必须一致；② 代码 `registerShader` 的 id 必须有同名 `.json` | selfcheck `①b2` | 把旧灰度 mask 放回 `mod_res` ⇒ 报"同名不同内容"并判红 |
| `tools/shader-protocol-audit.py` | 从**jar** 里解：T1 mask 品红协议 / T2 `CosmicEnabled` glsl+json 双处 / T3 非目标分支原版等价 / T4 blend 与 samplers 保留 | selfcheck `⑧c` | 四类各做一次：旧 mask ⇒ T1 红；照抄 discard 顺序 ⇒ T3 红；json 删 CosmicEnabled ⇒ T2 红；json 删 blend ⇒ T4 红 |

> 关键差别：这两道门禁都读**构建产物**，不读源码目录 —— 修640 的假绿正是因为读错了地方。

### 6. 顺手修好的第 3 个"记录说谎"：`tag-align` 有两段根本没在审计视野里（L-20）

`tools/tag-align.py` 的正则只认 `## CRxxx`，而修640/修641 写成 `## 修NNN`
⇒ 这两段**从没被检查**，门禁却照旧打印 `OK: 每个 CHANGELOG 段落都有对应 tag`。
改成两种写法都认之后第一次跑就报 `CR640` 缺 tag —— 已补上 `CR640`。

### 7. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过（新增 ①b2 / ⑧c 两阶段） |
| 构建 | ✅ mod `310720aa0434ad0ecf40b8331b055076`（2,910,026 B） |
| 装机 | ✅ 装机 jar 里 mask = 非透明 270 / 品红 270；md5 双验一致 |
| 回滚点 | `preCR641-*`（已生成） |
| 提交 / tag | `3afddb7` / `CR641`（并补了漏掉的 `CR640`） |
| 经验账本 | ✅ 新增 L-16 / L-17 / L-18 / L-19 / L-20 |

### 8. 下一局验收清单（**必须重启**）

1. 剑身**有程序化星空**（星点/星云随视角流动，不是静态贴图）——这是修640 以来第一次真正可能生效；
2. **别家物品看起来没变**：半透明物品（玻璃板/药水）、掉落物、**盔甲**各看一眼（盔甲专门验 blend）；
3. `fancySword=false` + `swordSpace=false` 时星空**消失且不出现品红**（验 CosmicEnabled）；
4. 启动日志里**不再有** `剑辉光/星空/星空底 着色器注册失败` 这三条。

---

## 修640 — 2026-10-28（星空渲染改走参照物的替换式机制：删三层自定义 shader，mask 全铺品红）

> 用户选方案 A：「三层自定义删掉，剑身全铺」。
> 起因是上一轮解码发现：我们抄了贴图/帧序列/cosmic.glsl，但没抄**品红标记协议**和**替换式生效路径**。
> 口径：selfcheck 全阶段通过；已装机。**需要重启游戏生效。**

### 1. 做了什么

| 项 | 改动 |
|---|---|
| 替换原版 shader | 搬入 `assets/minecraft/shaders/core/{rendertype_item_entity_translucent_cull, rendertype_entity_translucent_cull, rendertype_armor_cutout_no_cull}.{vsh,fsh,json}`（9 个文件） |
| mask 改协议 | `bane_sword_2d_mask.png` 从「灰度遮罩 + 不透明底」改成品红标记 `(255,0,255,255)` + 透明底，**按剑身轮廓全铺**（270 个标记像素） |
| 模型简化 | `bane_sword.json` 从自定义 loader 退回普通 `minecraft:item/handheld` + 三槽 `layer0/1/2` |
| 删三层 shader | `bane_cosmic.*` / `bane_glow.*` / `bane_space.*`（9 个资源文件） |
| 删死代码 | `BaneCosmicLoader.java`（284 行）/ `BaneCosmicModel.java`（248 行）；`BaneCosmicSetup` 去掉 loader 注册；`HandRenderProbe` 去掉星空层计数 |
| 保留 | `bane_lightning` / `bane_bolt_gold` / `bane_bolt_rainbow` —— 那是**攻击特效**，与剑身星空无关 |

### 2. 关键：品红标记协议

参照物的 `cosmicMarkerType()` 判据：r>0.94 且 b>0.94 且 g<0.60 ⇒ 该像素画星空。
实测对比（同为 16×144）：

| 图 | 品红标记像素 |
|---|---:|
| 参照物 `infinity_sword_mask.png` | 388 |
| 我们改前 `bane_sword_2d_mask.png` | **0** |
| 我们改后 | **270**（剑形细一些，比例一致） |

### 3. 一个必须实机确认的风险（已写进账本 L-15）

替换式 shader 是**全局**的 —— 一覆盖，`item_entity_translucent_cull` 路径上**所有物品**都走我们的代码。
参照物的**非标记分支**是按它作者那版原版写的，与 1.20.1 原版不一定逐字等价
（例如 `if (color.a < (ctype >= 0 ? CM_MASK_CUTOUT : 0.1)) discard;` 里的 `0.1`）。

**所以验收必须包含「别家物品看起来没变」**，不能只看自己的剑对不对。

### 4. 落地状态

| 项 | 结果 |
|---|---|
| selfcheck | ✅ 全阶段通过（0 失败） |
| 构建 | ✅ mod `f055a81d6c1888c2722ec385e3aec90f`（2,912,783 B，比改前小 12KB） |
| 装机 | ✅ agent `cc3e4692fed1712e7c42f19318d8affc` / mod `f055a81d…` |
| 回滚点 | `preCR640-*` |
| 经验账本 | ✅ 新增 L-15（覆盖式改动要让非目标分支与原版等价） |
| 运行期验收 | ⏳ **必须重启游戏**（shader 是启动期注册的） |

### 5. 下一局验收清单

1. 剑身**有程序化星空**（星点/星云会随视角或时间流动，不是静态贴图）；
2. **别家物品看起来没变**（半透明物品、发光物品、盔甲各看一眼）—— 这是替换式最大的风险；
3. 雷击特效仍正常（`bane_bolt_*` 没动过，但同一次构建，顺手确认）；
4. 日志里不应再有 `Model loader 'terminalbane:bane_cosmic' not found`（loader 已删，模型也不再引用它）。
��越糟。**

现在量的是三件事（`tools/complexity-report.py`）：

| 指标 | 实测基线 | 说明 |
|---|---|---|
| **键跨度**（一个键名出现在几个 .java 里） | 中位 **6** / 均值 6.35 / 最大 **42** | 42 = `safeMode`；`leftClickKill` 12 个、`healthTakeover` 8 个 |
| 单文件规模 | `TBAgent` 3056 / `BytecodeEditor` 2076 | 硬上限 2000（**存量不算新错**） |
| 空 catch | **1906** 处 / 335 个文件 | **不判红**，只用于决定"该给哪个子系统加 SilentWatch" |

**判红口径**：**棘轮** —— 已有存量只警告，**只判"比基线变差"**（`tools/complexity-baseline.json`）。
理由：拿一个立刻红的门禁去挡人，两天后就没人看了；而"不许变差"是能长期执行的。
已做变异测试：故意给 TBAgent 加 70 行 ⇒ 立刻红（"最大文件从 3056 涨到 3131"）。

### 2. 拆 TBAgent：3399 → 3055（三块，语义零改动）

| 新文件 | 行数 | 搬走了什么 | 为什么是它 |
|---|---:|---|---|
| `agent/LoadedIndex.java` | 234 | `GAME_LOADER` / 索引快照 / 扫描缓存 / 关心名单 / **TCCL 设置** | 最常被别处调用的一层（BridgePrecheck 3 处、8 处 `applyGameContextLoader`） |
| `agent/RetrofitQueue.java` | 146 | 补课队列（普通/优先/上限/取批/限频） | **策略改动最频繁**的一块，却埋在 3200 行文件里；**不含任何 retransform** |
| `agent/RuntimeTells.java` | 191 | 运行时痕迹扫描（attach 入口 / 伪仪器 / 隐藏类 / lambda 哨兵） | 99 行、7 个 try/catch、4 条降噪判据，与类加载通道完全无关 |

**外部调用点一个都没改**（`TBAgent.loadedBySlashName` / `TBAgent.applyGameContextLoader` 保留为转发）。
**自证**：`TestIsolationCopies` 4/4、`TestResealThrottle` 8/8、mod 冒烟 147/147 全过。

> 拆的过程中踩了一次自己的坑：`S50a/S50b` 两条冒烟断言原本查 TBAgent 里的队列实现，
> 拆走后立刻红。**这是门禁该有的样子** —— 修法是让断言去看 `RetrofitQueue.java`（验证语义，不是验证位置），
> 而不是删掉断言。

### 3. 「一局一行」：把 28 个自证类压成一条能对比的记录

**要治的病**：本工程有 28 个 `*Ledger/*Trace/*Audit/*Watch/*Pulse`，每个都自带 `line()`，
但**没有一个回答"这一局比上一局好还是坏"**。最刺眼的反例：`运行取证/lag-ledger.txt`
最后一条停在 **2026-10-09**（`tick 均 50ms / 峰 262~544ms`），半个月没人看 —— **没人盯着的数字等于没有**。

- 新增 `core/SessionDigest.java`：每 60 秒往 `FCL/terminalbane-digest.txt` 追加一行
  `[ts] 局=N 秒=N 静默=N 热点=… 否决=N 卡顿=N 峰=Nms 裁=… 链=…`；
  只在**服务端 tick** 写（客户端不落盘 ⇒ 不会两份数字打架）、超 2000 行轮转、写盘失败只报一次；
- 新增 `tools/session-digest.py`：读它出**「第 N 局 vs 第 N-1 局」的 Δ 表**，变差的项打 `← 变差`；
- 进入世界（`ReadyGate.markReady`）时 `beginWorld()` ⇒ "局"这一列 +1；
- 开关 `sessionDigest`（默认 true，只写一行文本，不改任何玩法）。

### 4. 两侧档位统一：agent 侧也有 `interceptionTier` 了

docs/52 §4 自己写着"拦截档位只覆盖 mod 侧 mixin；agent 侧仍有 `safeMode`/提议制两档，未合并"。
后果不是不整齐，而是**同一个概念两个刻度**：界面把 mod 侧拨到"0 观测"，agent 照旧封印**字节** ——
而 agent 才是"进不了游戏"的那一侧（修319 的 `duplicate abstract class definition`）。

- `AgentConfig.interceptionTier`（0 观测 / 1 防御 / 2 标准，**与 mod 侧同名同刻度**，默认 2 保持现状）；
- `AgentConfigLoader` 读它并**夹回 0..2**（写错数字不该变成"意外的全开/全关"）；
- `InterventionPolicy.decide()`：`tier <= 0` ⇒ `AUDIT_ONLY`（"拦截档 0 观测：只记录、不改字节"）；
- 默认模板补 `interceptionTier=2`（`check-defaults` 已验）。

### 5. 生产夹具 4 → 8 链 + CI 拆 fast/full

- `integration-fixture` 新增 4 条断言（每条对应一个真实事故）：
  **HMB 方向性放行**（往上给过 / 往下拦住 / 非 HMB 一律拦）、
  **MixinGate 逐项关闭**（写进去立刻拦、清空立刻放行 —— 治过"loaded 闩死"）、
  **safeMode 越过一切**（mixinGateOff 为空也不许动手）、
  **拦截档位**（tier0 不动手 / tier2 放行）；
- `tools/production-fixture.sh` 断言从 **4 条 → 12 条 check**；
- `tools/ci.sh` 拆 **fast / full**：`bash tools/ci.sh` = fast（静态门禁 + 两侧编译，不跑 GameTest），
  `--full` 才跑 GameTest + 生产夹具。**理由**：原来只有一条几分钟的路径 ⇒ 实际结果是"改一行也懒得跑"。

### 验证与装机

- `tools/selfcheck.sh` **EXIT=0**（**54** 阶段；新增 **①t 复杂度棘轮** 全绿）。
- 装机：agent `c806f3ed476617fdd4d76a496c6f7577` / mod `43050d64c2da2211f496bc9d68cc95a9`，
  回滚点 `preCR86a-20261024-085443`，`STRICT_MD5_CHECK` 通过。
- 夹具 jar 已重建（`integration-fixture` 编译通过）；**真服务端跑夹具需要单独一次**（`bash tools/ci.sh --full`）。

### 下一局验收（三条，跑 `python3 tools/verify-claims.py`）

1. `Could not find parent` = **0**（CR85z 的隔离副本修复，仍未实机验收）；
2. `TCCL=…PreSealVerify$1` = **0**；
3. `python3 tools/session-digest.py` 能读到**两局**并打出 Δ（证明 `SessionDigest` 真的在写）。

## CR85z — 2026-10-24（★修 CR85r 那个"声称修了其实没修"的回归★：隔离校验副本 + 六道新门禁 + 装机）

> 本轮是**按评审建议逐条落地**。改运行期的只有三处（隔离副本、热路径顺序、volatile），
> 其余都是"让记录不再说谎"的门禁。`tools/selfcheck.sh` **EXIT=0**（新增 6 道门禁全绿）。

### 1. 根因：我们自己造了一个假类加载器，然后把它当成真的

`PreSealVerify.ok()` 为了"改完字节先验证"会 `new ClassLoader(parent){defineClass(...)}` 一份**副本**。
这些副本**永久留在** `Instrumentation.getAllLoadedClasses()` 里，名字与真类**完全一样**，且从不登记。后果三条：

1. `hits.get(0).getClassLoader()` 可能拿到**副本的加载器**（parent = AppClassLoader）⇒ 设成 TCCL
   ⇒ Forge 的 `EventSubclassTransformer` 解析事件父类走 AppClassLoader ⇒ **每局 14 条**
   `Could not find parent …` / `An error occurred building event handler`。
   **CR85r 声称"消 28 条"，实际一条没消** —— 它自己的日志就写着
   `[断链·补课] … TCCL=com.terminalbane.agent.PreSealVerify$1`；
2. 拿副本去 `retransformClasses` 是**语义无效**的（没人用那个副本），白付一次 Forge 事件类重建；
3. 副本没有真实 `CodeSource` ⇒ "内容 mod 按来源 jar 豁免补封"判据会**漏判** ⇒ 把内容 mod 的类误补封。

**修法**：
- 新增 `agent/IsolationCopies.java`：登记定义副本的加载器（弱键，不泄漏）+ `isCopy(Class)` / `isCopyLoader(ClassLoader)` + 自证行；
- `PreSealVerify` 建完隔离加载器**立刻登记**，defineClass 成功后记下副本；
- **30 个 `getAllLoadedClasses()` 消费者逐个过滤**（TBAgent 11 处、LateSweep/InjectSweep/ByteSelfProof 各 2 处，
  HeldExempt、SealVerify、TableSilence、PatcherSilence、RenderSilence、RenderChainAudit、ReflectSentry、
  InjectorFingerprint、NativeFormAudit、Tripwire、FreezeLink、OppLoopWatch 各 1 处）；
- `retrofitClassesByNames0` 的 TCCL 三道守卫：副本不参与挑类 → 加载器是副本就退回 `GAME_LOADER`
  → 仍取不到就**保持原 TCCL**（错的 TCCL 比"不动"更糟：会污染 Forge 的事件类解析缓存）；
- 自检行新增 `隔离副本=登记N个加载器/挡下M次｜最近=…`（见 `SealAudit`）。

### 2. 六道新门禁（本轮真正的产出：让"声称"和"文档"都无法再说谎）

| 门禁 | 工具 | 治什么 |
|---|---|---|
| **①p 声称核查** | `tools/verify-claims.py` + `tools/claims.json` | CHANGELOG 写"消了 N 条"，就拿**最新一局实机日志**数一遍；`status=verified` 不符即红。CR85r 已经躺在表里（`known-bad`，n=14） |
| **①q 文档键存在性** | `tools/doc-key-audit.py` + `doc-key-allowlist.txt` | docs/21·45·70 点名的键必须在源码里查得到（59 个候选，0 失配） |
| **①r 段落↔tag** | `tools/tag-align.py` + `tag-align-ignore.txt` | 每个 `## CRxxx` 必须有同名 tag（否则"回滚到 CR85q"无法执行） |
| **①s 仓库卫生** | `tools/repo-hygiene.py` | 大文件/二进制入库只提示不判红（`hmb-1.0.0.jar` 8.13MB 等） |
| **④o 隔离副本回归** | `tests/TestIsolationCopies.java` | 4 条断言，含**反面对照**（真类不许被误判成副本） |
| **④o 覆盖审计** | `tools/isolation-copy-audit.py` | 每个 `getAllLoadedClasses()` 消费者必须过滤或写 `ISOLATION-COPY-OK: <理由>` |

### 3. 顺带修掉的两个"工具自己会说谎"

1. `tools/switch_audit_lib.py` 的 boolean 默认值正则把修饰符写死成 `public (static )?boolean` ⇒
   给 5 个键加 `volatile` 后，它们从统计里**凭空消失**（docs/20 的"代码共 238 个"变成 233）。
   现在允许任意顺序的 `public/static/volatile/final`。**审计工具把"加了 volatile"误报成"键没了"**，比不审计更危险。
2. `repo-hygiene.py` 非 strict 模式用 ❌ 输出，而 selfcheck 这一步是"只提示" ⇒ 读日志的人会以为门禁红了。改成 ⚠️。

### 4. 热路径与可见性（评审 §2.4 / §3.3）

- `LivingEntityHealthTakeoverMixin` 的 5 个 handler：**把最廉价的短路提到最前**
  （`if (!HealthTakeover.enabled()) return;`），再问 `MixinGate`。
  `getHealth / isAlive / isDeadOrDying` 是全服最高频的三个调用，绝大多数时候没有实体在被接管 ——
  原来每次都要付 `ensureLoaded` 的字符串比较 + `tierAllows` 的 `indexOf`/Map 查。语义完全不变。
- `BaneConfig` 六个键改 `volatile`：`leftClickKill` / `leftClickMode` / `healthTakeover` /
  `mixinGateOff` / `mixinAttack|Defense|Observe`（写方=客户端 UI 线程，读方=服务端 tick/mixin handler）。
  只给"服务端热路径真的会读"的这一撮加，不是给 301 个键都加。

### 5. 测试

- 新增 2 条 GameTest（**21 → 23**）：`healthTakeoverReadsAndWritesTable`（读=取表 / 写=进表 / 超上限与负值钳位 /
  `end()` 后放行）、`healthTakeoverIgnoresClientSide`（钉住"服务端对象必须先能读到"，防判据写反）。
  这两条补的正是 CR85t~CR85x3 那一整套**零测试覆盖**的新功能。

### 6. tag 对齐（评审 §3.5）

按 `git log` 把 20 个 CHANGELOG 段落补打了 tag（`CR85g`…`CR85x3`、`CR85e`/`CR85f` 合并到 `1bd702d`）；
删掉一个孤儿 tag `CR85c`（CHANGELOG 里没有这一段）。
`CR84/CR82/CR81/CR80/CR77/CR70/CR69` 在**当前历史里找不到对应提交**（仓库只保留 CR66 之后），
写进 `tag-align-ignore.txt` 冻结——瞎指一个提交比不打更糟。

### 验证与装机

- `tools/selfcheck.sh` **EXIT=0**（48→53 个阶段；新增 5 道门禁全绿）。
- 装机：agent `de1214d2…` / mod `77144b85…`，回滚点 `preCR85z-20261024-055231`，STRICT_MD5_CHECK 通过。

### 下一局验收（写进 claims.json，跑 `tools/verify-claims.py`）

1. `grep -c 'Could not find parent'` = **0**（现在是 14）；
2. `grep -c 'TCCL=com.terminalbane.agent.PreSealVerify\$1'` = **0**（现在是 5）；
3. 自检行里出现 `隔离副本=登记N个加载器/挡下M次`，且 N>0。
   三条都对上之后，把 `claims.json` 里 `CR85r` / `CR85z-TCCL` 的状态从 `known-bad`/`pending` 改成 `verified`。

## CR85y — 2026-10-24（★记录又一次说谎★：配置键总表被生成成"0 个键"并入库约一天；三份生成物补 --check 与门禁）

> 触发：本轮评审逐份核对 `docs/`，发现 `docs/30-配置键总表.md` 正文是 **"agent 侧（0 个键）/ mod 侧（0 个键）"**，
> 且这张空表**已入库且没有门禁**。同一类问题还有 `docs/50`（写 56 个 mixin，实际 60）。

### 定因（不是猜，是时间线）

1. **CR85g `b67fdc0`** 把 `AgentConfig` 3491 → 1488，键的字面量（`w.println("key=值")`）搬进 **`AgentConfigTemplate.java`**；
2. **CR85h `dcbabc5`** 把 `BaneConfig` 2065 → 1250，读键的字面量（`readBool(properties, "key", …)`）搬进 **`BaneConfigIO.java`**；
3. `tools/gen-config-doc.py` 仍只扫 `AgentConfig.java` / `BaneConfig.java` ⇒ 两边都扫到 0；
   而它的正则在 CR85h 之前就已经匹配不到带形参的 `readBool(properties, "k")` 写法了（旧正则要求 `"k"` 紧跟括号）；
4. **`selfcheck.sh` 只给 docs/40（①d）和 docs/20（①e）配了 --check**，docs/30 没有 ⇒ 生成物"0 键"一路绿灯入库。

时间线（可复核）：
- `b67fdc0` / `dcbabc5`（10-22 05:55 / 06:36）拆文件 ⇒ 生成器从这一刻起**再也扫不到键**；
- 但文档直到 `570b207`（CR85s，10-23 04:03）**才被重跑**，那一次把"0 键"写进了库：
  `570b207^` 仍是 `159/290`，`570b207` 变成 `0/0`（`git show <c>:docs/30-配置键总表.md | sed -n 5p` 可验）。
  所以"空表"在库里待了约一天；而"扫不到键"这个状态，从拆文件那一刻起就已经存在。

后果：任何人按这张表查键，都会得到"**这个键不存在**"的错误结论 —— 与 `docs/00` 自己写的
"历史教训：手写的清单出现过 14 个不存在的条目"是同一类病，只是这次是**生成器说谎**。

### 修

1. `tools/gen-config-doc.py`
   - 扫描源改为**当前持有字面量的文件**：agent = `AgentConfigTemplate.java`（"用户能写的键"的口径），mod = `BaneConfigIO.java`；
   - 正则支持 `readBool(properties, "k", …)` / `readEnum(…)`；
   - 新增 `--check`；
   - 文档头写明扫描源（下次再拆文件，看头就知道该改哪一行）。
2. `tools/gen-mixin-doc.py` / `tools/gen-mixin-targets.py`：补 `--check`（原来只有"写"没有"核"）。
3. `tools/selfcheck.sh` 新增两道门禁：
   - **①o** Mixin 清单一致性（docs/50 + docs/60）；
   - **①n** 配置键总表一致性（docs/30）。
4. 三份生成物重跑：docs/30 = **agent 159 键 / mod 301 键**；docs/50 = **60 个 mixin**（补上 CR85q..CR85x3 期间新增的
   `ChunkLoadFreezeMixin` / `LivingEntityHealthPinMixin` / `LivingEntityHealthTakeoverMixin` / `ItemInHandProbeMixin`）；
   docs/60 = 39 个目标 / 多类共存 6 个；`交接材料/配置真读审计.md` 按当前 live 配置刷新。

### 验证

- `tools/selfcheck.sh` **EXIT=0**（含新增 ①n/①o，均绿）；两侧产物与装机 md5 仍一致（本次**不改 jar**，只改工具与文档）。

### 没做的事（本轮只修"记录"，不碰运行期）

- **28 条 `Could not find parent …` / `late-sweep` ERROR 仍在**：CR85r 的修复日志自己写出了根因 ——
  `TCCL=com.terminalbane.agent.PreSealVerify$1`，即 `hits.get(0).getClassLoader()` 拿到的是
  **PreSealVerify 的隔离校验器**，不是目标类自己的加载器。改法已定，但动的是 transformer 入口，下一轮单独做并实机验收。

## CR85x3 — 2026-10-24（评审方案落地：血量读写接管，单一真值源；按 1.20.1 事实修正 4 处）

### 采纳的（评审对的部分）

- 读/写必须**同时**接管，否则任一侧都会被对方还原；
- 实体生命周期清理（移除/超时清表），防 UUID 复用；
- 开关默认关、形状/登记不符一律 fail-open、每 handler 可单项关闭；
- 服务端写、客户端不维护第二份表。

### 修正的（评审与 1.20.1 事实不符的地方）

1. **「不改实体类、只改调用点」自相矛盾**：它后面又要求在方法 HEAD 里 setReturnValue —— 那就是改实体类。本实现选实体 API 边界（LivingEntity 的五个入口），不碰对方类；
2. **「写接管后它会帮我们维持」不成立**：它的 tick 写的是 `max(1, 读值)`，表里 0 会被写成 1 ⇒ 仍然要靠 tick 相位钉 0；
3. **「值 0 仍 isAlive=true」是错的**：原版 `isAlive = health>0`。不接手判活，很多 mod 的 tick 第一行就 return，deathTime 永远不涨（pig2 实测）——所以本实现**接管 isAlive/isDeadOrDying**：接管期 isAlive=`!removed`、isDeadOrDying=`表≤0`；
4. **读默认值不能写死 200**：用实体自己的 `getMaxHealth()`；
5. **不做表落盘**：钉死是 30 tick 的临时击杀状态，落盘会让状态跨存档残留；评审的“持久化”只对长期接管有意义，本模式不需要。

### 实现

- `core/HealthTakeover`：`UUID → float` 表，`begin/read/write/set/end`，上限 64，全部 try/catch fail-open；
- `mixin/LivingEntityHealthTakeoverMixin`（priority 3000，盖过对手打在 LivingEntity 上的 mixin）：getHealth/setHealth/heal/isAlive/isDeadOrDying 五个 HEAD，各自过 `MixinGate`；
- 开关 `healthTakeover`（默认 **关**）：K → 攻击页「血量读写接管（单一真值源）」；
- 只对「只改血·钉死」起钉的实体生效；移除/超时自动清表。

### 验证与装机

- `tools/selfcheck.sh` 全绿（MixinIds/GateNames/页面/文档全部重生成）。
- 装机：mod `dea418ec…` / agent `e60e86ba…`，回滚点 `preCR85x3-20261024-013910`。

### 怎么用

K → 攻击页打开「血量读写接管」→ 切「只改血·钉死」→ 打目标。日志会出现 `[只改血·钉死] 已起钉`；
若想确认接管在跑，可看 `HealthTakeover.line()` 的自证（血接管=表N/读X/写Y）。

## CR85x2 — 2026-10-24（切成只改血后左键仍走全链：剑自带判定绕过了 leftClickMode）

> 依据 `运行取证/rz-20261024-0902`（09:02–09:07）。配置 `leftClickMode=HEALTH_PIN`，但台账里仍有：
> `killTrace … 段=[拆甲][死卡][破壁][真伤][写血][die][移除/除名][存储强摘][压制]`。

### 定因

`SwordSweep.onSwing`（每次左键挥剑都会跑）在服务端自己找目标后**直接调 `BaneCore.execute`** ——
这条路径完全没读 `leftClickMode`，所以 `onLeftClickEntity`/`hurtEnemy` 里的只改血分支被它绕过去了。
它也不读 `leftClickKill`（关掉左键处决后仍会全链）。

### 修

1. `SwordSweep.sweepNow` 增加 `leftClickKill` 闸；
2. 按 `leftClickMode` 分流：
   - `EXECUTE` ⇒ 原样 `BaneCore.execute`；
   - `HEALTH_ONLY` ⇒ `HealthOnlyAttack.strike`；
   - `HEALTH_PIN` ⇒ `HealthOnlyAttack.strikePin`；
3. 命中判定、限速、日志都保留（只换“命中后做什么”）。

### 验证与装机

- `tools/selfcheck.sh` 全绿。
- 装机：mod `6b1bfe2b…` / agent `e60e86ba…`，回滚点 `preCR85x2-20261024-012056`。

### 下一局验收

- 切「只改血 / 只改血·钉死」后左键：台账里不应再出现 `killTrace` 全链；应出现 `[只改血]` / `[只改血·钉死] 已起钉`；
- 同时挥剑自带的“打不中也能命中”仍然有效（只是命中后只写血）。

## CR85x — 2026-10-23（★客户端也在写血★：打空拳/看见假位置/客户端 84–168 秒不 tick/K 打不开，全是它）

> 依据 `运行取证/rz-20261023-1950`（19:50–19:57）。玩家症状：**打不到本尊、打它旁边的空气才掉血；改血没用；结尾按 K 打不开界面**。

### 定因

- `HealthOnlyAttack.beforeBaseTick` 注入在 `LivingEntity.baseTick`，**客户端实体也会命中同一 UUID 的钉名单** ⇒ 客户端每 tick 也在 `setHealth(0)` + 反射字段探测 + `HealthManager` 表换写；
- 客户端 `getHealth()` 被写成 0 ⇒ 客户端把实体当“已死”：不再正常渲染/追踪，屏幕上是**旧位置的残影**；服务端判定箱仍在真实位置 ⇒ **点残影没伤害、点旁边空气反而命中**；
- 同一份每 tick 反射/换表的开销落在客户端 tick 上 ⇒ 日志里 `客户端已 84/96/…/168 秒没有 tick`；输入处理也在 tick 里 ⇒ **K 键打不开界面**。
- 面板血这一刀其实是成功的：本局 `[面板血] … entry=true｜表内值=0.0｜getHealth=0.0`（silverlight/iron_golem/alarm 都写穿）。

### 修

1. **所有写血只在服务端**：`strike` / `strikePin` / `beforeBaseTick` / `writeZero` 全部加 `level.isClientSide()` 早退；
2. 超时诊断补齐：`deathTime=…｜isDeadOrDying=…｜isAlive=…｜pos=…`（下一局能直接判断是“血没写穿”还是“deathTime 没推进”）。

### 验证与装机

- `tools/selfcheck.sh` 全绿。
- 装机：mod `66486850…` / agent `e60e86ba…`，回滚点 `preCR85x-20261023-121444`。

### 下一局

- 客户端应恢复正常：实体在本尊位置可见可打、K 能开；
- 只改血·钉死打 boss：若 `血=0.0` 但仍超时，看新增的 `deathTime=`：0 ⇒ 原版死亡检查没被触发（isDeadOrDying 被对手覆盖）；≥20 仍不消失 ⇒ 它的 remove 被拦，需要 agent 侧补。

## CR85w — 2026-10-23（omnimobs 面板血仍杀不动的第二刀：entrySet 绕过 + 失败留证）

> 依据 `运行取证/rz-20261023-1415`（14:15–14:19）：silverlight 与 flashfur 被钉死成功，但 **iron_golem 血=200.0 超时**（14:18:58 起钉 → 14:18:59 超时）。

### 推断（附证据）

- `HealthManager._a` 的兜底值是 `getMaxHealth()`；iron_golem 读到 **200.0 = 满血** ⇒ 要么表里这一项没被写成 0，要么 `_a` 走的兜底；
- `ProtectedWeakHashMap` 只保护 `put/putIfAbsent/replace/remove/clear/putAll/replaceAll`，**entrySet 没有覆盖**；
- 上一刀只做了「字段直读 + put 读回验证 + Unsafe 换表」，缺的是「**改 Entry 本身**」这条最直接的路 —— 一旦 `put` 被 `AccessChecker` 静默吞掉、Unsafe 换表又因字段/类型问题失败，就全线失守。

### 修

1. `zeroViaEntry()`：遍历 `entrySet()`，按**同一性**找到目标条目，直接 `Entry.setValue(0)`（不经过被保护的 put）；
2. 顺序改为：**entrySet → put+读回 → Unsafe 换表**，前一步成功就不做后一步；
3. 全链路留证（每实体 5 秒一条，`GuardEvents`）：
   - `[面板血] … 表=… ｜entry=… ｜表内值=… ｜getHealth=…`
   - `[面板血·未拿表] … 字段=… ｜表=null/getHealth=…`（区分“字段被摘/方法被封印”与“表在但写不进”）
4. 外层异常改为 `SilentWatch.note`（不再静默吞）。

### 验证与装机

- `tools/selfcheck.sh` 全绿（59 mixin / 113 注入点失败 0、冒烟 147/147）。
- 装机：mod `b6646a74…` / agent `e60e86ba…`，回滚点 `preCR85w-20261023-102152`。

### 下一局怎么读

- 看到 `[面板血] … entry=true ｜表内值=0.0 ｜getHealth=0.0` ⇒ 写成功，剩下只是 deathTime 走表；
- 看到 `entry=false ｜表内值=200.0` ⇒ 表里没有这一项（或 `_a` 走兜底），下一刀改“先把 maxHealth 写成 0 再钉”；
- 看到 `[面板血·未拿表] 字段=false` ⇒ `HealthManager` 被 agent 类级封印摘了字段，需先在配置里放行该类（`drillTargets` 去掉 omnimobs 或关 `seal...`）。

## CR85v — 2026-10-23（只改血对 omnimobs 失效定因：血量在受保护的静态表里；Unsafe 换表绕过）

> 依据 `运行取证/rz-20261023-1308`（13:08–13:16）：`铁傀儡 iron_golem 血=160.0 / 4.3`、`super_steve 血=20.0` 超时；而 healthtestentity 的 tier2/tier4 与 silverlight 都被钉死成功。

### 定因（反编译 omnimobs-0.3.5，非推测）

- `coremod/GetHealthPatcher*` 只对 `BossEntity` 生效：把 `getHealth/isAlive/isDeadOrDying` 的 return 改成 `HealthManager._a/_b/_c`；
- `HealthManager.healthValues` 是 `private static final ProtectedWeakHashMap`，`_a` = `getOrDefault(e, getMaxHealth())`；
- `ProtectedWeakHashMap.put/remove/clear/...` 全部先过 `AccessChecker.checkAccess()`（按**调用栈包名白名单**），
  不通过就**静默不写**（返回 value 但没写进去）⇒ 我们此前的 `map.put(e,0)` 看起来成功、实际没写；
- `BossEntity.tick()` 在 `super.tick()`（含死亡检查）之后按 healTimer 回血。

### 修（`OmniHealthBreaker.zeroHealthOnly`，只改血版本）

1. 直接读私有静态字段 `healthValues`（方法可能已被 agent 类级封印，字段还在）；
2. `put` 后**读回验证**（不信返回值）；
3. 验证失败 ⇒ `Unsafe.staticFieldBase/staticFieldOffset + putObject` 把整个字段换成**普通 WeakHashMap**（先 putAll 复制旧条目，再放 0）——换表后它自己的读写不再受 AccessChecker 影响；
4. 顺带清 `iFrames / healTimer`；
5. `HealthOnlyAttack` 的 strike 与钉血路径都接上它；钉血 mixin 在 baseTick HEAD 每 tick 重写 0。

### 验证与装机

- `tools/selfcheck.sh` 全绿（mixin 59/113 失败 0、冒烟 147/147、文档全部重生成）。
- 装机：mod `d9bb09cf…` / agent `e60e86ba…`，回滚点 `preCR85v-20261023-053335`。

### 待验

- omnimobs boss（iron_golem 等）应能在 20 tick 左右被钉死移除；若仍超时，看血值：
  - 仍=160 ⇒ 换表没生效（它把字段重新赋值/或表类型不符），下一刀改按 WeakHashMap 内部表直接写；
  - 变成个位数 ⇒ 只是回血竞争，缩短钉血周期/清 healTimer 即可。

## CR85u — 2026-10-23（加强改血：baseTick HEAD 钉血 + 泛化血量写入器 + 同步层钉 0）

> 目标：把「只改血·钉死」从“依赖 tick 相位顺序”升级为**顺序无关**，并把“只认 writeProtectedHealth 一个名字”扩成泛化写入。

### 1. 新增 LivingEntityHealthPinMixin（注入 LivingEntity.m_6075_ = baseTick HEAD）

原版死亡检查就在 baseTick 里（javap 核过：isDeadOrDying && isPositionEntityTicking ⇒ tickDeath）。
之前只在**服务端 tick 末**写 0，隐含假设“没有别的相位在更晚的时候回血”；现在在**死亡检查之前**再写一次：

- 目标在钉名单里 ⇒ baseTick 每次看到的都是 0 ⇒ deathTime 连续 +1（顺序无关，不再看谁后跑）；
- 不在钉名单 ⇒ 一次 Map 查询后立即返回（钉名单为空时连查询都不做）；
- ThreadLocal 重入闸：writeZero 里的探测会再读 getHealth，绝不递归。

### 2. 泛化血量写入器（不再只认一个方法名）

healthWritersOf(Class)：在类继承链上找**所有** `void xxxHealth(float)`（名字含 health、单 float、void），
排除 max/min/damage/heal/setHealth 这些会改错语义的；按类缓存。写入后由 getHealth() 是否下降自然筛掉无效的。
healthtestentity 的 writeProtectedHealth 仍会被命中，其它实现换名字也照样能写。

### 3. 同步层也钉 0

writeZero 追加 SyncHealthPin.pinDead(living, 0)（治“getHealth 读同步数据项”的实现）。

### 边界（不变）

仍然**不调 die/remove/discard**，移除由原版 deathTime 完成 ⇒ 没有掉落物；实体需在 ticking 区块；
若类已被 agent 类级封印，反射写会落到默认返回值上 ⇒ 钉血失败（改用全链）。

### 验证与装机

- tools/selfcheck.sh 全绿：mixin 审计 **59 个 mixin / 113 个注入点 ⇒ 失败 0**、冒烟 147/147、文档数字审计通过。
- 装机：mod 29c9cd86… / agent e60e86ba…，回滚点 preCR85u-20261023-050507。

## CR85t — 2026-10-23（改血击杀方案：`HEALTH_PIN`「只改血·钉死」）

> 目标：用**只写血**的方式杀掉 healthtestentity（该靶子每 tick 把血夹回 ≥1、isAlive/isDeadOrDying 被 mixin 接管）。

### 原版事实（javap 核过 `LivingEntity`，不是推测）

- `baseTick()`：`isDeadOrDying() && level.isPositionEntityTicking(this)` ⇒ `tickDeath()`；
- `tickDeath()`：`deathTime++`，**≥20** ⇒ `broadcastEntityEvent(60)` + `remove(KILLED)`。

⇒ 只要让 `isDeadOrDying()` 在**连续 20 个 tick 的 baseTick 时刻**都为真，实体就会被原版移除 —— 不需要调 `die()`。

### 为什么「写一次 0」不行、「每 tick 末钉 0」行

- 靶子的 `tick()` 在 `super.tick()` **之后**把血夹回 ≥1 ⇒ 单次写 0 会在下一次 baseTick 之前被擦掉（上一刀为此加了 2 tick 复核，看到的就是“回夹”）；
- 在**服务端 tick 末**（实体 tick 与夹回都已跑完）再写 0 ⇒ 下一 tick 的 baseTick 每次看到的都是 0 ⇒ deathTime 连续 +1。

### 实现（`leftClickMode=HEALTH_PIN`，K → 攻击页第三个档位）

- 命中起钉 30 tick；`GuardTicker`（`ServerTickEvent.END`）每 tick 末执行：
  `setHealth(0)` + `HealthFieldProbe.writeHealth(0)` + **反射调用目标自己的 `writeProtectedHealth(0)`**
  —— Tier1~4 的这个方法会把**全部存储层**一起写（字段 / XOR+Base64+AES / HealthBridge / HealthVault / 堆外 ByteBuffer / 同步项）；
- 被移除 ⇒ 报 `[只改血·钉死] … 已被移除（原版 deathTime 机制）`；30 tick 仍在 ⇒ 报失败与原因；
- 仍然**不调 die()/remove()/discard()** —— 移除由原版 deathTime 完成。

### 边界

- 没有掉落物/死亡事件（`remove(KILLED)` 不走 `die()`）；要掉落请用全链处决；
- 实体需在 ticking 区块（跑远则 deathTime 不走，30 tick 判失败）；
- 若 agent 已把这些类类级封印，反射写会落到“恒返回默认值”的方法上 ⇒ 钉血失败（改用全链/全返回）。

### 验证与装机

- `tools/selfcheck.sh` 全绿（mixin 58/112 失败 0、冒烟 147/147、文档全部重生成）。
- 装机：mod `164da875…` / agent `e60e86ba…`（未变），回滚点 `preCR85s3-20261023-043255`。

## CR85s — 2026-10-23（解析 healthtestentity + 左键攻击方式按钮：新增「只改血」）

> 样本 `healthtestentity-1.0.0-r3.jar`（28130 B）静态解析见 [逆向/healthtest/分析-healthtestentity.md](逆向/healthtest/分析-healthtestentity.md)；
> 只做离线反编译，未进游戏生成。

### 这个靶子是什么

4 个 tier 的蓝色蠹虫（maxHealth 200）：
- `getHealth / isAlive / isDeadOrDying` 被 `LivingEntityHealthMixin` 接管；
- 受伤单次 ≤10、冷却 10 tick、最低 1；**每 tick 把血夹回 ≥1 并写回全部存储**；
- 血的存储从“普通 float 字段”（Tier1）一路升级到「XOR + Base64 + AES + JNI/Map + 堆外 ByteBuffer 五处取最大」（Tier4）。

⇒ **纯伤害/纯改血对它必然无效**；要杀只能绕过死亡链（die/remove/除名）或中性化它的 mixin/存储。

### 新增：左键攻击方式

- 配置键 `leftClickMode`：`EXECUTE`（全链处决，默认）/ `HEALTH_ONLY`（只改血）。
- K 菜单 →「攻击」页新增按钮「左键攻击方式（点击切换）」，点一下切换、立即生效并存盘。
- `HEALTH_ONLY` 行为（`core/HealthOnlyAttack`）：`setHealth(0)` + `HealthFieldProbe` 行为指纹字段写；
  **不 die / 不除名 / 不拆甲 / 不触发掉落**，命中后把「血 X→Y｜字段写 N｜已死/仍活」发到聊天栏。
- 左键两个入口（`onLeftClickEntity` / `hurtEnemy`）都接了这个模式，避免原版再补一次伤害；
- 应用任何预设时强制拉回 `EXECUTE`（诊断档不被预设带进实战）。

### 验证与装机

- `tools/selfcheck.sh` 全绿（mixin 58/112 失败 0、冒烟 147/147、页面/键总表/危险开关清单均已重生成）。
- 装机：mod `cf89dcf2…` / agent `e60e86ba…`（未变），回滚点 `preCR85s-20261023-040304`。

### CR85s 补充（同日）：只改血加「2 tick 后复核」

- 原因：只改血对 **Tier1**（普通 float 字段）能当场写到 0，但目标 `tick()` 每 tick 把血夹回 ≥1 ——
  旧实现当场读 0 就报“已死”，是**假死**。现在命中后仍报“即时值”，并在 **2 tick 后**由
  `GuardTicker` 复核一次，发 `[只改血·2 tick 后] … 即时 0 → 复核 1｜★回夹`；
- 诊断口径由此和这个靶子的真实行为对齐：**只改血不能击杀本模组任何一档**（Tier2~4 连写都写不进去，
  Tier1 写了也会被回夹，且不调 die/remove 永远不会进入死亡态）。

### 用法

进游戏 → K → 攻击 → 点「左键攻击方式」切到**只改血** → 打 Tier1~4 各一下：
- 血读回 1.0/200 = 血没落下去（或每 tick 被夹回）；
- 血 0 但仍活 = 血写进去了、死亡链被架空。
## CR85r — 2026-10-23（按「仪表盘不可信」评审逐条核账：修 28 条自伤 ERROR / 停摆误报 / 幽灵重复登记）

> 依据 `运行取证/rz-20261023-1032`（10:32–10:37 一局）。评审的 8 条硬伤**逐条核过**：6 条成立并已修，2 条是读法/设计问题（见文末）。

### 1. 28 条 ERROR 是自己打的（已修）

**证据**：全树 33 条 ERROR，28 条是 `[terminalbane-late-sweep-Worker/ERROR] Could not find parent plz/lizi/…javassist/AttributeInfo … in classloader AppClassLoader`（+ `An error occurred building event handler`）。

**机制**：`retrofitClassesByNames0` 在 retransform 前把 TCCL 统一设成 `GAME_LOADER`；对手把 javassist 阴影进自己包，兄弟类在**它自己的加载器**里 ⇒ Forge 的 `EventSubclassTransformer` 按 TCCL 解析父类失败，一次刷 28 条。

**修**：retransform 期间 TCCL = **目标类自己的加载器**（取不到才退回 GAME_LOADER），结束后还原；日志带出 TCCL 类名便于复核。

### 2. 停摆哨兵把「加载期」当「被冻住」（已修）

**证据**：10:33:58 / 10:35:26 `客户端已 11/24 秒没有 tick`；10:35:07 `服务端已 6 秒没有 tick`；同期日志是 `准备生成区域中：0%` 连刷。线程快照里 Render thread 是 RUNNABLE。

**修**：`ClientPause.loading()`（反射 `Minecraft.getOverlay() != null`，500ms 缓存）。`ClientSentry` / `TickSentry` / `ChainMatrix` 三处统一在 **暂停 || 加载** 时重置基准、不计停摆；`ClientSentry.frozen()` 同步豁免。

### 3. 可疑栈点名点到了启动器（已修）

**证据**：`可疑线程栈：NanoHttpd Main Listener…`（FCL 自己的 HTTP 服务）、Netty `takeTask`、PluginGuardian。

**修**：两个哨兵的 `topThirdPartyFrames` 加 `infraThread()`：跳过 `NanoHttpd / PluginGuardian / Cacio / mio / Netty / JNA / GLFW / 信号/清理线程`，且**只留 RUNNABLE/BLOCKED**（WAITING/TIMED_WAITING 一律不算）；`fi.iki.elonen` 加入 isBoring。

### 4. 记忆对账被同一只幽灵反复触发（已修根，且可对号）

**证据**：10:35:19 / 10:35:40 / 10:36:07 三条 `摘掉 1 条`（10:36:30 一条 12）。

**机制**：目标已不在世界清单，但**每次攻击都会把它重新登记**进压制名单 ⇒ 6 秒后对账又摘一次，无限循环。

**修**：`Suppressor.register` 登记前查 `isRemoved()` / `level.getEntity(id) != target` ⇒ 幽灵不登记；`MemoryReconcile` 台账带上被摘 UUID 前 8 位（上次只有条数，无法对号才被判“不幂等”）。

### 5. 「移除未生效」21 条重复（已修）

同一 id 5 秒内只记一条台账，其余只计数（10:32 局 silverlight id=3 / iron_golem id=542 / pig2 id=593 各刷 5~7 条）。

### 6. 指标文案（已澄清，非接线错误）

`Mixin闸=放0/拦0` 是**闸门裁决次数**（高危注入点被闸门管住时才算），`混入应用=58` 是启动期挂载数 —— 两者本来不同源。自检行现在写明这一点。

### 评审里两条不算缺陷

- **`修626-BJ` 只提议不封**：这是 `proposeOnly` 的既定语义（audit-first：先看、先提议、你点头才动手），不是“演的”。要它直接封就设 `proposeOnly=false`，或在 K→提议页批准。
- **自证 `0/4`、`2/26`、`2/46` 跳变**：分母分别是「本侧（客户端 4）」「本侧（服务端 26）」「全局 46」，场景没触发就不加分子 —— 是口径不同，不是计数器乱跳。
- `封印前校验` 的 VerifyError 否决**每局一次**（00:56 / 08:23 / 10:33 三局各一条），是安全阀按设计工作，不是“还在反复动原版核心”。

### 验证与装机

- `tools/selfcheck.sh` 全绿（mixin 58/112 失败 0、冒烟 147/147、全树 hard findings 0）。
- 装机：mod `43016674…` / agent `e60e86ba…`，回滚点 `preCR85r-20261023-034904`。

### 下一局看什么

- ERROR 数应回到个位数（28 条自伤消失）；
- `客户端冻结` / `tick 停摆` 在世界加载期不再刷；
- `可疑栈` 里不再出现 NanoHttpd；
- 记忆对账台账带 id，且同一幽灵不再每 25 秒刷一条。

## CR85q — 2026-10-23（剑「星空/光效层看不见」定因：mask 太小 + 亮度不足；并加提交计数）

> 依据 `运行取证/rz-20261023-0821`（08:21–08:25 一局，CR85p 装机后首局）。玩家描述：**剑身看得见，星空/光效那层没了，一直如此**。

### 已经排除的

D14 探针（CR85p 修好 SRG 名之后）首次给出有效分段：

```
[D14 手持分段] 手持探针：进12800/完12800（剑6716/其它6084）
```

⇒ RenderHandEvent 在触发、`ItemInHandRenderer.renderArmWithItem` 每帧进且每帧完整返回、剑的 ItemStack 确实递到入口。
**不是**事件链断、**不是**提前 return、**不是**第一人称姿态（一直看不见，与右键无关）。吞点在「模型/附加层」这一侧。

### 定因（离线量化，非猜）

- `bane_sword_2d_mask.png` 是 **16×16**，`max(rgb) > 20` 的像素只有 **35 个**（细剑轮廓）；
- 按 `bane_cosmic.fsh` 的公式离线复算整层输出：**平均亮度 ≈ 16/255、峰值 118**，再经附加混合（one/one）落到屏幕上基本看不见；
- 原 `discard` 阈值 0.02 还会把轮廓边缘的半亮像素整片丢掉。

### 修

1. `bane_cosmic.fsh`：mask 阈值 **0.02 → 0.008**；亮度系数 **×1.15 → ×3.4**；基础 alpha **0.80 → 0.95**（目标平均亮度 ~48、峰值打满）。
2. 新增**提交计数**（诊断，不影响渲染）：`BaneCosmicModel.submitted()` 在每次附加层 `getRenderTypes` 被调用时 +1，随 D14 摘要行输出——
   `手持探针：进…/完…（剑…/其它…）｜星空层提交=N`。下一局即可区分两种"看不见"：**根本没提交**（模型/pass 链）vs **提交了但画出来是空**（着色器/纹理）。

### 验证

- `tools/selfcheck.sh` 全绿：mixin 审计 58/112 失败 0、冒烟 147/147、全树审计 hard findings 0。
- 装机：mod `6f8c4f0b…` / agent `f0864af0…`（未变），回滚点 `preCR85q-20261023-032330`。

### 待验（下一局）

- D14 行里的 `星空层提交=` 是否随帧增长；
- 星空层是否已经看得见；若仍不可见但提交数在涨 ⇒ 转做「原版 RenderType 兜底层」（不用自研 shader）。

## CR85p — 2026-10-23（CR85o 首局实测：D14 探针 SRG 名写错定因 + 审计「假绿灯」收紧）

> 依据 `运行取证/rz-20261023-0054`（00:54–00:58 一局，CR85o 装机后第一次进世界；取证含 agent.log / game.log / actions.log / stats）。

### CR85o 四项实机结论

| 项 | 结论 | 证据 |
|---|---|---|
| #3b agent 墙钟同口径 | ✅ **成立**：整局 0 条「墙钟前跳」（上一局 5 条） | stats `trustedClock=时间源=正常` |
| #1b 渲染哑火「命中 N / 换 0」 | ✅ 会说原因了：`1 个拿不到 Context`（不再静默 0）；但空渲染器仍 0、**隐身兜底也 0** ⇒ 这条链本局仍无实际效果，只是"不再说谎" | game.log 00:57:49/00:58:00 |
| D14 探针 | ❌ **仍 apply failed**：`could not find any targets matching 'm_109367_'` ⇒ CR85o 修的形参只是表层，**名字本身写错** | game.log 00:55:22 |
| C8b 后台线程闸 | ⚠️ **残留 1 次**：`Could not find parent … Checkbox` 仍在 `terminalbane-late-sweep-Worker`；FreezeLink 的闸管不到「retransform → Forge 重建 event handler」这条路 | game.log 00:56:24 |

### 修

1. **`ItemInHandProbeMixin` 目标名 `m_109367_` → `m_109371_`**。1.20.1 SRG jar 里 `ItemInHandRenderer` **没有** `m_109367_`；`renderArmWithItem` 的真名是
   `m_109371_(AbstractClientPlayer,float,float,InteractionHand,float,ItemStack,float,PoseStack,MultiBufferSource,int)`（javap 实查，非记忆）。
2. **`MixinTargetAudit` 不再对「原版 jar 里没有」无条件降级**。旧逻辑：查不到 ⇒ 记「可能是 Forge 新增方法（待运行时确认）」⇒ selfcheck 全绿，实机才炸（本次事故）。
   现在只有**白名单**（`PersistentEntitySectionManager#addNewEntityWithoutEvent`）能降级，其余一律 `✗ 失败`、`exit 2`。

### 验证

- `tools/selfcheck.sh` 全绿：mixin 注入点审计 **58 个 mixin / 112 个点 ⇒ 失败 0**（白名单待确认 1）、mod 冒烟 147/147、④ 系列回归全过。
- 反向验证过闸门真的会响：把探针名临时改回 `m_109367_` ⇒ 审计报 `✗ 2 处`。
- 装机：mod `9017ca3e…`（变了）/ agent `f0864af0…`（未变），回滚点 `preCR85p-20261022-171639`（容器时钟 UTC）。
- `docs/40-代码地图.md` 由 `tools/gen-codemap.py` 重新生成。

### 未决（下一局看）

- D14 探针能否真跑起来（`HandRenderProbe` 的 entered/completed 计数）——这决定「手上空」卡在哪一段。
- 空渲染器的 `Context` 获取（`EntityRendererProvider.Context` 造不出来）；隐身旁路为何 0 个。
- C8b：`retransform` 前把 TCCL 换成**目标类自己的 loader**，或跳过会被 Forge 重建 handler 的第三方类。

## CR85o — 2026-10-22（第三局实测后的三项修正）

> 依据 `运行取证/rz-20261022-2236`（22:32–22:37，新包第一局）逐项核过再改。

- **#1b 渲染哑火「命中 N / 换 0」定因**：实机 `命中 3（类名0/注册名3）⇒ 换成空渲染器 0 个` —— 注册名匹配已生效，但 `blankRenderer()` 需要 `EntityRendererProvider.Context`，对手渲染器取不到该字段 ⇒ 构造不出空渲染器。现在**明说原因并计数**（N 个拿不到 Context / 隐身兜底 M 个），隐身旁路也单独计数。
- **D14 探针修复**：第一版 handler 写了完整形参 ⇒ `Mixin apply failed … ItemInHandProbeMixin`（整条失效，日志里只有旧的 266 探针）。改为**只收 CallbackInfo**（Mixin 允许不声明目标形参），物品名从客户端玩家主手取。
- **#3b agent 侧墙钟同口径**：`agent/TrustedClock` 里还是「裸墙钟增量 >60s」⇒ 每 60 秒一条「墙钟前跳 60031ms」（本局 5 条）。改成与 mod 侧一致的「墙钟增量 − nanoTime 增量」。
- **C8b 后台线程再收紧**：`FreezeLink.resolve()` 也加「terminalbane-* 线程只查已加载类」闸（本局仍有 1 条 `Could not find parent … Checkbox` 落在 late-sweep 线程）。

验证：selfcheck 全绿；GameTest 20/20；已装机（mod `cee1bd71…` / agent `f0864af0…`，回滚点 `preCR85o-20261022-150531`）。

## CR85n — 2026-10-22（实机回归第二批：#1 渲染哑火 / #8 死键 / #6b mixin 自证 / #2 空窗计量 / #7 自attach / #3 时钟假跳 + D14 探针）

- **#1 渲染器哑火两段式匹配**：实机自检 `在案=flashfur...Silverlight` vs `表内样例基类=net.minecraft.world.entity.Entity` ⇒ 只比类名永远 0 命中。新增 `matchKind()`：①具体类名；②基类被泛化成 Entity/Mob 时用「注册名末段 vs 类简名」归一化比对；日志分开报「类名N/注册名M」。
- **#8 死键清理**：`save()` 落盘前摘掉 8 个确知死键（typeBanVanilla/allowDowngrade/sealVanilla/fix610Applied/codeDefense/immortalSlay/selfCheckSnap/lootImmortal），并留一行`已移除 N 个死键`；其它未知键照旧保留。
- **#6b mixin 自证换口径**：不再用 `Class.forName` 数 mixin（应用后 Mixin 会把类标 invalid ⇒ 每局「0/46」假警报），改为 **AppliedMark 注入点自证** 为唯一口径；真的一个都没跑过才报警。
- **#2 transformer 空窗可计量**：每次重挂记录「本次空窗 ms / 累计次数 / 累计 ms / 最长 ms」，失败时也报连续空窗时长。
- **#7 自 attach 一次为限**：attach 能力是**进程级事实**，首次不可用即记 verdict 并停手（不再每局白试、白刷日志）。
- **#3 墙钟假跳变**：检测口径从「墙钟增量 >60s」改成「墙钟增量 − nano 增量 >60s」——原来 tick 每 60 秒跑一次就必然触发一次假`前跳 60133ms`（实机一局几十条）。
- **D14 探针**：新增 `HandRenderProbe` + `ItemInHandProbeMixin`（只计数、不 cancel），把 `ItemInHandRenderer.renderArmWithItem` 的进入/完成分开计数 ⇒ 能判定`手上空`卡在「没进方法 / 进了没走完 / 走完了但没画出来」三段中的哪一段；每 10 秒一条摘要。

验证：selfcheck 全绿；mod 冒烟 147/147；GameTest 20/20。

## CR85m — 2026-10-22（实机回归修复：C8 / C11 / B7 / A1）

> 依据 19:45–19:52 那局的三份日志（`运行取证/rz-20261022-1945/`）逐条核过再改的。

- **C8 · 后台线程不再触发首次类加载（自伤）**：实机 `terminalbane-late-sweep-Worker` 触发 `flashfur/omnimobs/screen/EntityRemoverCheckbox` **首次**加载 ⇒ Forge `EventSubclassTransformer` 用 AppClassLoader 解析父类 `Checkbox` 失败（`Could not find parent…` + `An error occurred building event handler`），对手界面类加载被污染。现在 `TBAgent.tryLoad` 在 `terminalbane-*` 线程上**只查已加载类**（`findLoadedOnly`），查不到就返回 null（调用方按“还没出现”处理）。
- **C11 · 自定义包闸按通道退避**：同一通道 10 秒内被拒 ≥20 次 ⇒ 该通道**静默 5 秒**（照样拒收，只记一次“进入静默”），台账/告警不再逐条刷。实测那局 66 秒 143 条同通道记录。摘要行加 `静默` 计数。
- **B7 · 区块补登记单一来源**：`VoidPlatformGuard` 里原来**又**补了一次 `ChunkMap.updatePlayerStatus` 并单独打日志（两套幂等集合各认一次 ⇒ 同玩家同坐标 1 秒两条）。现在补登记只在 `ChunkTrackingHeal`（自带 HEALED 幂等 + 失败降级），`TRACKED` 整套删除；`VoidPlatformGuard` 只保留 `ChunkMap.move`。
- **A1 · 客户端幽灵清除加冷却**：同一 UUID 连续清 8 次仍在 ⇒ 冷却 30 秒再试（服务端被对手拦住、不发移除包时不再忙等）。实测那局 6 分钟同一只幽灵被“已摘”到 180 次。

验证：selfcheck 全绿；GameTest 20/20。

## CR85k — 2026-10-22（4.2 第一批：GameTest 16 → 20）

新增 4 条 GameTest，全部在真服务端跑通（`All 20 required tests passed`）：

| # | 用例 | 钉住什么 |
|---|---|---|
| 17 | `entryDedupeSameTick` | 同一玩家+目标在同一窗口内只放行一次入口（`SwordEntry.claim` 的契约） |
| 18 | `safeModeSkipsKillFinish` | safeMode 下收尾链一次都不执行，ECHO 闸保持复位 |
| 19 | `safeModeBlocksInteractEntry` | safeMode 下**右键实体**这个新入口同样不进处决链 |
| 20 | `hardRemovalSkippedForPlainMob` | 收窄后普通生物仍被收尾（收窄只影响`补移除包`，不影响击杀） |

## CR85j — 2026-10-22（4.1 拆文件第四刀：BaneTransformer 2751 → 1318）

| 文件 | 行数 | 内容 |
|---|---:|---|
| `BaneTransformer.java` | **1318**（原 2751） | 配置字段 / 统计 / 判据 / 规则表声明 / 小工具方法 |
| `BanePipeline.java` | 1459 | `transform()` 的 1437 行主体（JVMTI 顺序流水线） |

- 搬法：**方法体整体搬出**，`BaneTransformer.transform` 只留一行委托；流水线内部按 `owner.xxx` 访问实例成员、`BaneTransformer.xxx` 访问静态成员。逻辑一行未改。
- 可见性：为跨文件协作，BaneTransformer 的成员改为包内可见（同包协作，行为不变）；14 条 `RuleTable.Rule` 声明同样放宽，规则表体检的声明正则随之接受非 private。
- 审计同步（搬家后仍要看得见同一批事实）：
  - `preseal-veto-audit.py`：扫 BanePipeline + BaneTransformer 两处调用点（否则会因搬家而误报「没有 process 调用点」）；
  - `smoke-mod.py`：新增 `bt_all()`，S45d/S48/S49a/S67 等改写判据合读两个文件；S67 不再锁死变量名；
  - `rule-table-audit.py`：声明正则接受包内可见；
  - `catch-baseline.txt` 按新文件重算。

**4.1 完成：四个大文件全部 < 1500 行。**

| 原文件 | 原行数 | 现在 |
|---|---:|---:|
| AgentConfig.java | 3491 | 1493 |
| BaneTransformer.java | 2751 | 1318 |
| BanePages.java | 2271 | 1459 |
| BaneConfig.java | 2065 | 1250 |

## CR85i — 2026-10-22（4.1 拆文件第三刀：BanePages 2271 → 1459）

| 文件 | 行数 | 内容 |
|---|---:|---|
| `BanePages.java` | **1459**（原 2271） | 页面构建器 + 共享控件工厂（包内可见） |
| `BanePagesExtra.java` | 846 | 10 个页面（剑术/疑点/体检/召唤/审计/闸门/应急/信息/范围/提议） |

- `PAGE_TABLE` 的 10 条引用改为 `BanePagesExtra::buildXxx`；页面仍由同一张表驱动，界面行为不变。
- 共享控件工厂仍留在 `BanePages`，新类按 `BanePages.xxx(...)` 调用 —— 不做复制粘贴。
- 审计同步：`smoke-mod.py` 新增 `pages_all()`（两个页面文件合读），页面断言不再因为搬家而漏检。

## CR85h — 2026-10-22（4.1 拆文件第二刀：BaneConfig 2065 → 1250）

| 文件 | 行数 | 内容 |
|---|---:|---|
| `BaneConfig.java` | **1250**（原 2065） | 302 个配置字段 + 对外 API（`load/save` 薄委托） |
| `BaneConfigIO.java` | 853 | `load()` / `save()` 与读值工具（readBool/readDouble/readInt/readEnum） |

- 行为零 diff：搬方法体、不搬字段；`BaneConfig.load()/save()` 保留同名委托。
- 可见性调整：`file()` / `readGuardBool()` / `guardSalt()` / `applyFxLevel()` 由 `private` 放宽到包内（跨类调用必需）。
- 审计同步：`smoke-mod.py` 新增 `cfg_all()`（BaneConfig + IO 合读），S28 读值签名改包内 `static`；其余引用点统一走 `cfg_all()`；`catch-baseline.txt` 按新文件重算。

## CR85g — 2026-10-22（4.1 拆文件 · 第一刀：AgentConfig 3491 → 1488）

> 路线 4.1 要求「最大文件 < 1500 行、行为零 diff」。本轮只拆 `AgentConfig`，拆完 selfcheck 全绿。

| 文件 | 行数 | 内容 |
|---|---:|---|
| `AgentConfig.java` | **1488**（原 3491） | 字段 + 对外 API（薄委托） |
| `AgentConfigLoader.java` | 1317 | `load()`（约 1100 行）、`readBool/Int/Long`、`stripComment`、`sanitizeConfigFile` |
| `AgentConfigTemplate.java` | 338 | 默认模板写出 `writeDefault` / `writeKeyManifest` / `join` |
| `AgentConfigGuard.java` | 238 | 令牌签发/校验、同域调用者校验、关键项降级拦截、差异摘要 |
| `AgentConfigViews.java` | 310 | 三个只读视图 + 对练靶范围 + mixin 守卫命中 |

- **行为零 diff**：搬的是方法体；`AgentConfig` 保留全部同名 public 方法作薄委托 ⇒ 全工程调用点一处未改。
- **不搬字段**：字段是兼容面（配置键名/审计脚本都按它数），仍全部留在 `AgentConfig`。
- 搬动带来的可见性调整三处：`trim`、`sanitizeConfigFile`、`DEFAULT_LOG` 由 `private` 放宽到包内（跨类调用必需）；`sanitizeConfigFile` 另留同名委托，回归测试按反射找的入口不变。
- **审计脚本同步**（拆文件后仍要能看见同一批事实，而不是放宽）：
  - `check-defaults.py`：字段(AgentConfig) + 读端(Loader) + 模板(Template) 三处拼起来比；
  - `smoke-mod.py` S44a 同时读 AgentConfig/Loader；S63 把「点名判据走 NameMatch」的扫描点改到 `AgentConfigViews`；
  - `catch-baseline.txt` 按新文件重算（总量 1931 未变，只是分布变了）。

## CR85f — 2026-10-22（属性地基 / 校验预算 / 收尾收窄：路线 4.3）

> 对应 [docs/53-评分提升路线-CR85-20261022.md](docs/53-评分提升路线-CR85-20261022.md) 的 4.3（性能预算）。仍不加攻击开关。

- **属性基线不再「第一次看到就采信」（治基线投毒）**：新增 [VanillaAttributes](源码/mod_src/com/terminalbane/core/VanillaAttributes.java) —— 基线取 `EntityType.PLAYER.getDefaultAttributes()`（引擎注册的玩家默认属性表），缺项退到 `Attribute#getDefaultValue()`；**不在源码里手抄数字**（抄错会真把玩家属性写成错的）。`GuardTicker.checkAttr` 改为与该基线比对。
- **对账周期 5 秒 → 1 秒**：对手每 tick 写 2048/1024 时，5 秒一次的对账永远输；1 秒一次才有机会在两次写之间把地基按回去。
- **attrGuard 从死键变成真闸**：之前它没被任何代码读过；现在关掉=不检测也不写回（少一个「界面拨了不生效」）。
- **属性守护可单测**：`GuardTicker.checkAttributesFor(Player)` 公开（无节流），GameTest 15/16 直接验「基线来自引擎」与「先被投毒成 2048/1024 也能按回 1.0/20」。
- **PreSealVerify 加时间/规模预算**：每类 ≤20ms、≤2000 个方法；超了**放行并记账**（`预算跳过=` / `方法上限截断=`），不让一次类加载被超大类的逐方法强制解析拖住。
- **KillFinish 硬移除收窄**：只对**真/假玩家与幽灵候选**补发移除包与 `EntityLeaveLevelEvent`；普通生物原版 remove 自己会广播，不再重复发。

## CR85e — 2026-10-22（可观测 / 安全闸 / 报告流水线：分数路线的阶段 1）

> 对应 [docs/53-评分提升路线-CR85-20261022.md](docs/53-评分提升路线-CR85-20261022.md) 的 3.2 / 3.4 / 3.5 / 5.2 四项。
> 原则不变：**先修「知道哪里坏」，再修「让它不坏」**；本轮不加任何攻击开关。

- **静默异常带因（可观测）**：`SilentWatch.count(String, Throwable)` 新增 —— 每个点位**首次**出现时记「异常类 + 消息 + 栈顶 8 帧」并 `warn` 一次，之后只计数；内存有界（每点位一份，≤256 点位，约 65KB）。全工程 **178 处** catch 内的计数已改带因（`tools/silent-attr-audit.py` 钉死，禁止再退化成「只记桶名」）。
- **点位名按方法细分**：`EntityPurge`（45 处）/ `Suppressor`（84 处）/ `EntityPurgeClient`（27 处）的桶名改为 `类#方法`（如 `EntityPurge#onServerTick`）—— 实机 `EntityPurge=439` 从此能落到具体方法，而不是一个 439 的桶。
- **展示面**：`GuardPulse` 自检行新增「静默定因＝tag×次数 → 异常类 @ 栈顶」；`[修365-W31 守卫异常]` 告警本身带上定因，不必再翻日志。
- **HMB 写血改为方向性放行（安全闸）**：`hmbAttackCompat` 不再是「包名前缀全放」（那等于把 `setHealth(0)` 秒杀自己的钥匙一起给了对手）。新判定收进 `PlayerHealthWrite`：HMB 命名空间 + **新值 ≥ 当前值** 才放行；往下写（含 0 / NaN / ±Inf）一律拦；非 HMB 命名空间照拦。纯逻辑单测 13 项（`tests/TestPlayerHealthWrite.java`）。
- **`MixinGate` 原子替换**：`mixinGateOff` 从 `final Set + clear()/addAll()`（有 fail-open 空窗）改成**发布不可变快照**（`volatile` 换引用）；`lastList` 改在快照发布**之后**写，避免并发线程看到「串已更新、集合还是旧的」而把新配置静默丢掉。
- **6 个总闸 `volatile`**：`safeMode / labMode / combatMaster / defenseEnabled / dataWriteGuard / interceptionTier` —— 运行期切闸后 mixin/包闸/tick 线程下一次读就能看见。三个审计脚本的字段正则同步支持 `public static volatile`。
- **会话报告流水线（可观测）**：新增 `tools/session-report.py` —— 一条命令解析 agent/game/actions，只统计**最新会话**，输出 JSON + Markdown + sha256，并自动与上一份 diff（新出现 / 消失了 / 变多 / 变少）。`--selftest` 用合成日志自检口径，已进 `selfcheck`。
- **CI 修复**：`BaneCosmicLoader` 里与 `feedCosmicUvs()` 重复的星图集 UV 代码整段删除（少 24 行 + 一个裸空 catch，`catch-audit` 恢复绿）。

## CR85b — 2026-10-22（剑改 2D / 寰宇外观）

- **剑改 2D**：物品模型改为 `item/handheld` + `terminalbane:bane_cosmic`，直接使用「寰宇支配之剑」同款 16×144 动画底图 + 16×144 mask（`bane_sword_2d*.png`），cosmic 星图只画在 mask 轮廓内。
- **3D OBJ 整体停用**：`BaneSwordClientExtensions.getCustomRenderer()` 恒返回 null；`bladeObjModel` 即使为 true 也不再挂 TEISR。
- **右键只保留手持动作**：复刻砧板之剑的 `UseAnim.BLOCK` + `startUsingItem`，不再附带全维度清场/闪电/吸物品（`SwordPurge` 已移除）；原有蓄力/时序删去/松开处决逻辑照旧。
- 资产来源：EndlessChaos 的 `infinity_sword.png` / `infinity_sword_layer.png` / `endless_chaos_sword_mask.png`，重命名为 `bane_sword_2d*`，仅本地研究使用。

## CR85 — 2026-10-22（取长补短：HMB 四点）

- **剑契·本局绑定**（`swordPactSticky`）：拿过一次剑 ⇒ 本局一直算“自己人”，剑被清后仍保护并自动补剑（HMB `FunnyP` 的等价物；默认开，研究档自动关）。
- **右键实体入口**（`swordInteractKill`）：`interactLivingEntity` 也走处决链；新增 `SwordEntry` 同 tick 去重（左键/hurtEnemy/右键实体只打一条链）。顺手修 `hurtEnemy` 不读 `leftClickKill` 的旧 bug。
- **收尾硬移除**（`killFinishHard`）：补移除包 + `EntityLeaveLevelEvent` + 假玩家血量/经验包；可选 `killFinishEcho` 伪造 `LivingDeathEvent`（默认关，ECHO 闸防递归）。
- **防御事件先手**：`BaneGuard` 的 `onAttack/onHurt/onLivingDamage/onDeath` 提到 `EventPriority.HIGHEST`，先于普通订阅者判定。
- **GameTest 夹具修复**：`UnkillableZombie` 移出 `com.terminalbane` 包（否则被 `ClassOrigin.isSelfClass` 判成自家实体，`unkillableFixtureIsSuppressed` 永远红）；新增右键实体、粘性剑契两条用例。

## CR84 — 2026-10-21（挖掘 / 虚空 / 剑皮肤 / HMB）

- 挖掘诊断只跑生存模式，创造瞬破不再刷假日志；节流 5s。
- 虚空平台不再在平台上方玩家脚下每 20 tick 垫石板；只修已跌到平台面或以下的玩家。
- 设备配置 `bladeObjModel=true` / `fancySword=true`，3D 剑真正挂载并显示星空贴图。
- 新增 `hmbAttackCompat`：只放行 `com.hnhn.hmb.*` 写玩家血量，HMB 攻击不再被数据写守卫全拦。

## CR82 — 2026-10-21（硬预算 / 静默失败面板）

- `LoadShed.noteTickLag`：tick >1s 进 15s 降载，暂停高开销巡检；`SealGate` 既有重封节流保留。
- 防线体检页显示 `SilentWatch.summary()` 与最忙点位，吞异常不再只进日志。

## CR81 — 2026-10-21（配置拉满 / 星空皮肤 / 对手）

- 真机配置改为全防护：`clientHooks/containerSweep/containerStaticScan/dataWriteGuard=true`，`tableSilence=false`、`opponentJarAllReturn=false`（原文件 `.preCR81-config` 备份）。
- 新增 `starSwordSkin`（默认 true）与 `model/stredgeuniverse_star.png`：星空物品的绿黑星尘色板应用到 3D 剑体；视觉页可关。
- `Happy_Moon_Beach` 作为对手装到客户端 `mods/hmb-1.0.0.jar`；探测确认它 dedicated-server 不安全（`HMBItem.<clinit>` 的 `Minecraft` 触发 `RuntimeDistCleaner`），因此不进生产夹具服务端。

## CR80 — 2026-10-21（生产夹具）

- 新增 `integration-server` + `integration-fixture` + `tools/production-fixture.sh`：真 Forge 服务端 + reobf jar，验证 CallerGuard / safeMode / `EntityAddGuardMixin` 四条。
- 生产启动暴露并修复：10 个 client-only mixin 从 common 移到 `client` 段；`InventoryGuardMixin` 改用 `ClientReflect.player()`，不再符号引用 `Minecraft`。
- `docs/52-设计哲学-三层优先级.md` 对齐；agent 默认 `tableSilence=false` / `opponentJarAllReturn=false`。

## CR77 — 2026-10-21（评审修复）

- 客户端存活心跳（`ClientLiveness`）与 `clientHooks` 解耦；`ChainMatrix` 不再把「客户端功能关」误判成「链停摆」，专用服不监控客户端链。
- `ContainerObjectGuard` 基线按 UUID 分桶并在重生/换维度/登出重置；修 36 条/12 分钟的重生误报。
- 35 个行为型 `@Inject` handler 补 `MixinGate.allow` 运行期闸；`MixinGate`/`FreezeDeny` 同权支持 `labMode`；新增 `mixin-gate-audit` 门禁（81/81）。
- `PreSealVerify` 校验全部方法（不再只解析第一个）；新增多方法反例测试。
- `gen-dangerous` 优先读设备实机配置；`docs/20` 如实报告 3 个保护键被关。
- 配置读取改 UTF-8；行内注释从列表值剥离；修 `heldNsExtra` 乱码 token。
- `AgentPerf` 连续 3 次取不到 fps 后停止重试；启动文案不再写死 1008。

## CR76 — 2026-10-21

- 新增 `ClientReflect` 反射桥；`TypePurge` / `WardenKeeper` / `CommandUnblock` / `AgentSilenceWatch` /
  `LagLedger` 不再符号引用 client 类；`ChunkIdentityGuard` 客户端半边拆到 `client/ChunkIdentityClient`。
- GameTest 8/8，**全程零 RuntimeDistCleaner**。
- 装机 CR76（mod `bb0810f1…`）。

## CR74 — 2026-10-21

- 新增 `ClientPause`：单机暂停时 `TickSentry` / `ChainMatrix` 不再误报“服务端停摆/客户端链停摆”。
- 实机 threaddump 复核：12:55 告警是暂停误报，不是死锁。
- 装机 CR74（mod `92ac9a29…`）。

## CR73 — 2026-10-21

- 迁移提示进聊天栏（一次性 `consumeMigrationNote()`）。
- `WipeSentinel` 客户端计数改反射 + dist 门控；`BaneBytecodeGuard.quickClientInfo` 拆到 `client/ClientDiag`。
- 实机复核 CR72：`[配置迁移]` 执行、自检 75/75、无崩溃；残留 section 警告/链停摆。
- 装机 CR73（mod `fbb5e3c7…`）。

## CR72 — 2026-10-21

- 配置版本 `configVersion=2` + 旧上帝档自动迁移（护盾/20/16-64-64/护盾 80/档位 1/地板关），写盘留 `.bak`。
- GameTest 6→8：配置迁移、`ChunkLoadFreezeMixin` 声明检查。
- `EntityPurge.tickMoveDiag` 专用服 dist 门控。
- 装机 CR72（mod `a890f9ca…`）。

## CR71 — 2026-10-21

- 默认档收紧：护盾模式、剑伤害 20、范围 16/64/64、护盾 80、档位 1、地板默认关；实战/护盾预设同步。
- `ChunkLoadFreezeMixin` 补进 `terminalbane.mixins.json`（此前静默未挂）。
- `EntityPurge` 客户端半边拆到 `client/EntityPurgeClient`；服务端注册不再加载 client 类。
- `GuardPulse` 专用服不再反射 client 摘要。
- 补 `LICENSE`、`CHANGELOG`、Gradle wrapper；装机 CR71（mod `ea23c58f…`）。

## CR70 — 2026-10-21

- 新增 6 条 Forge GameTest：处决、持剑金身、护盾破盾、清包还原、安全模式、研究档基线。
- 新增 CI 入口：`tools/ci.sh`、`tools/gametest.sh`、`.github/workflows/ci.yml`（self-hosted）。
- 界面：去掉 `底层键①…⑦ / 设置①…⑫` 数字页签，新增「高级」8+8 语义页。
- 默认档收紧：护盾模式、剑伤害 20、范围 16/64/64、护盾 80、档位 1、地板默认关。
- 修复专用服 client 类加载：`BaneCore`（LocalPlayer 反射）、`KlassGuard`（拆出 client 半边）、
  `InventoryGuard`（Minecraft 反射）、`EntityPurge` 幽灵渲染改为客户端手写注册。
- 修复 `ChunkLoadFreezeMixin` 未注册（已加入 mixins.json）。
- 文档：`docs/40`、`docs/20`、`docs/48` 第 9 节。

## CR69 — 2026-10-20

- 统一 ModeGate；安全/研究档全链路让路；安全/研究档不再注册 tick 监听。
- 配置原子落盘 + 可复现 jar；handler-gate 审计。

## CR66 — 2026-10-20

- 独立评审与第一批修复（见 `docs/48-剑-独立评审-CR66-20261020.md`）。
