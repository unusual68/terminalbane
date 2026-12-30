package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * C-F 离线自测：附近活体类型扫描 + 随身禁生场 + 显式全局禁生入口（纯逻辑，不启动游戏）。
 */
public final class SpawnFieldSelfTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String name) {
        if (cond) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(Object actual, Object expected, String name) {
        check(java.util.Objects.equals(actual, expected),
                name + " (expected=" + expected + ", actual=" + actual + ")");
    }

    public static void main(String[] args) {
        testTypeKeyNormalize();
        testRadiusAndDim();
        testFieldHitsAndLifecycle();
        testPersistenceRoundTrip();
        testFileNameHash();
        testNearbyFilterAndDefaultSelect();
        testRanking();
        testPreviewToggleSnapshot();
        testExtinctionManualEntry();
        testClearAllAndReset();
        System.out.println("==== SpawnFieldSelfTest: passed=" + passed + " failed=" + failed + " ====");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testTypeKeyNormalize() {
        eq(SpawnField.normalizeTypeKey(" Minecraft:Zombie "), "minecraft:zombie", "类型 key 去空白转小写");
        eq(SpawnField.normalizeTypeKey("mod:critter"), "mod:critter", "第三方命名空间 key 合法");
        eq(SpawnField.normalizeTypeKey("terminalbane:own"), null, "拒绝自有命名空间");
        eq(SpawnField.normalizeTypeKey("terminalbane"), null, "拒绝自有命名空间裸名");
        eq(SpawnField.normalizeTypeKey("minecraft:player"), null, "拒绝玩家类型 key");
        eq(SpawnField.normalizeTypeKey("player"), null, "拒绝 player 裸名");
        eq(SpawnField.normalizeTypeKey("mod:player"), null, "拒绝 :player 后缀");
        eq(SpawnField.normalizeTypeKey(""), null, "拒绝空 key");
        eq(SpawnField.normalizeTypeKey("   "), null, "拒绝纯空白 key");
        eq(SpawnField.normalizeTypeKey("mod:bad key"), null, "拒绝含空白 key");
        eq(SpawnField.normalizeTypeKey("mod:bad\tkey"), null, "拒绝含制表符 key");
        eq(SpawnField.normalizeTypeKey(null), null, "拒绝 null key");
        check(SpawnField.normalizeTypeKey("mod:" + "x".repeat(300)) == null, "拒绝超长 key");
    }

    private static void testRadiusAndDim() {
        eq(SpawnField.clampRadius(0), 8, "半径下钳制 8");
        eq(SpawnField.clampRadius(8), 8, "半径下界 8");
        eq(SpawnField.clampRadius(128), 128, "半径默认 128");
        eq(SpawnField.clampRadius(256), 256, "半径上界 256");
        eq(SpawnField.clampRadius(999), 256, "半径上钳制 256");
        eq(SpawnField.normalizeDim(" minecraft:overworld "), "minecraft:overworld", "维度去空白");
        eq(SpawnField.normalizeDim(""), null, "空维度非法");
        eq(SpawnField.normalizeDim("mine craft:overworld"), null, "含空格维度非法");
        eq(SpawnField.normalizeDim(null), null, "null 维度非法");
        check(!SpawnField.shouldDropForDim("minecraft:overworld", "minecraft:overworld"), "同维不清理");
        check(SpawnField.shouldDropForDim("minecraft:overworld", "minecraft:the_nether"), "换维清理");
        check(SpawnField.shouldDropForDim(null, "minecraft:overworld"), "缺维度清理");
        check(SpawnField.shouldKeepField(true, "minecraft:overworld", "minecraft:overworld"), "在线同维保留");
        check(!SpawnField.shouldKeepField(false, "minecraft:overworld", "minecraft:overworld"), "下线清理");
        check(!SpawnField.shouldKeepField(true, "minecraft:overworld", "minecraft:the_nether"), "在线换维清理");
    }

    private static void testFieldHitsAndLifecycle() {
        Set<String> types = new LinkedHashSet<String>(Arrays.asList("mod:critter"));
        check(SpawnField.hits("mod:critter", "minecraft:overworld", 10.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "同维+类型+距离内命中");
        check(!SpawnField.hits("mod:critter", "minecraft:overworld", 20.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "距离外不命中");
        check(SpawnField.hits("mod:critter", "minecraft:overworld", 16.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "距离等于半径命中");
        check(!SpawnField.hits("mod:critter", "minecraft:the_nether", 2.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "不同维度不命中");
        check(!SpawnField.hits("minecraft:zombie", "minecraft:overworld", 2.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "类型未选中不命中");
        check(!SpawnField.hits("mod:critter", "minecraft:overworld", 10.0D, 74.0D, 10.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "三维距离超半径不命中");
        check(!SpawnField.hits("mod:critter", "minecraft:overworld", 2.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, Collections.<String>emptySet()), "空类型集不命中");
        check(!SpawnField.hits(null, "minecraft:overworld", 2.0D, 64.0D, 0.0D,
                "minecraft:overworld", 0.0D, 64.0D, 0.0D, 16, types), "null 类型不命中");

        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        SpawnField.Field f = new SpawnField.Field(id, "minecraft:overworld", 1.5D, 70.0D, -3.0D, 999,
                1234L, Arrays.asList("Mod:Critter", "minecraft:zombie", "terminalbane:own", "bad key"));
        eq(f.playerUuid(), id, "Field playerUuid");
        eq(f.dim(), "minecraft:overworld", "Field dim");
        eq(f.radius(), 256, "Field 构造钳制半径");
        eq(f.typeCount(), 2, "Field 过滤非法类型并去重（2 类）");
        check(f.types().contains("mod:critter") && f.types().contains("minecraft:zombie"), "Field 类型归一化");
        eq(f.armedAt(), 1234L, "Field armedAt");
        boolean unmodifiable;
        try {
            f.types().add("x:y");
            unmodifiable = false;
        } catch (UnsupportedOperationException expected) {
            unmodifiable = true;
        }
        check(unmodifiable, "Field.types() 只读视图");
    }

    private static void testPersistenceRoundTrip() {
        UUID id = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        List<String> types = Arrays.asList("mod:critter", "Minecraft:Zombie", "mod:critter", "terminalbane:own");
        String line = SpawnField.encodeFieldLine(id, "minecraft:the_nether", types);
        eq(line, id + "\tminecraft:the_nether\tminecraft:zombie,mod:critter", "持久化行：UUID TAB dim TAB 排序去重 csv");
        SpawnField.Field parsed = SpawnField.parseFieldLine(line, 999);
        check(parsed != null, "持久化行可解析");
        if (parsed != null) {
            eq(parsed.playerUuid(), id, "解析 UUID 往返");
            eq(parsed.dim(), "minecraft:the_nether", "解析 dim 往返");
            eq(parsed.typeCount(), 2, "解析类型数量往返");
            eq(parsed.radius(), 256, "解析半径按 fallback 钳制");
            check(parsed.types().contains("minecraft:zombie") && parsed.types().contains("mod:critter"), "解析类型内容往返");
            String line2 = SpawnField.encodeFieldLine(parsed.playerUuid(), parsed.dim(), parsed.types());
            eq(line2, line, "编码→解析→编码稳定");
        }
        SpawnField.Field parsedLow = SpawnField.parseFieldLine(line, 1);
        check(parsedLow != null && parsedLow.radius() == 8, "解析半径低端钳制 8");
        eq(SpawnField.parseFieldLine(null, 128), null, "解析 null 行");
        eq(SpawnField.parseFieldLine("", 128), null, "解析空行");
        eq(SpawnField.parseFieldLine("# comment", 128), null, "解析注释行");
        eq(SpawnField.parseFieldLine("not-a-uuid\tminecraft:overworld\tminecraft:zombie", 128), null, "解析坏 UUID");
        eq(SpawnField.parseFieldLine(id + "\tminecraft:overworld\t", 128), null, "解析空类型");
        eq(SpawnField.parseFieldLine(id + "\tminecraft:overworld\tterminalbane:own,bad key", 128), null, "解析全非法类型");
        eq(SpawnField.parseFieldLine(id + "\tminecraft:overworld\tterminalbane:own,minecraft:zombie", 128).typeCount(), 1,
                "解析过滤非法类型保留合法");
        eq(SpawnField.parseFieldLine(id + "\tminecraft:overworld\tminecraft:zombie\textra", 128).typeCount(), 1,
                "解析忽略多余列");
        eq(SpawnField.parseFieldLine(id + "\tbad dim\tminecraft:zombie", 128), null, "解析非法维度");
        eq(SpawnField.encodeFieldLine(id, "minecraft:overworld", Arrays.asList("terminalbane:own", "")), null, "编码全非法返回 null");
        eq(SpawnField.encodeFieldLine(id, "bad dim", Arrays.asList("minecraft:zombie")), null, "编码非法维度返回 null");
    }

    private static void testFileNameHash() {
        String a = SpawnField.fileNameFor("/saves/My World");
        String b = SpawnField.fileNameFor("/saves/My World");
        String c = SpawnField.fileNameFor("/saves/Other World");
        eq(a, b, "同名路径哈希稳定");
        check(!a.equals(c), "不同路径哈希不同");
        check(a.matches("terminalbane-spawnfield-[0-9a-f]{16}\\.txt"), "文件名格式 terminalbane-spawnfield-<hash>.txt: " + a);
        String empty = SpawnField.fileNameFor(null);
        check(empty.matches("terminalbane-spawnfield-[0-9a-f]{16}\\.txt"), "null 路径也有稳定文件名");
    }

    private static void testNearbyFilterAndDefaultSelect() {
        eq(NearbyTypeField.clampScanRange(0), 16, "扫描半径下钳制 16");
        eq(NearbyTypeField.clampScanRange(16), 16, "扫描半径下界 16");
        eq(NearbyTypeField.clampScanRange(128), 128, "扫描半径默认 128");
        eq(NearbyTypeField.clampScanRange(999), 256, "扫描半径上钳制 256");
        check(!NearbyTypeField.defaultSelected(true), "原版默认不选中");
        check(NearbyTypeField.defaultSelected(false), "非原版默认选中");
        check(NearbyTypeField.keepScanTarget(false, false, false, false, false), "普通非原版活体保留");
        check(!NearbyTypeField.keepScanTarget(true, false, false, false, false), "玩家不入选");
        check(!NearbyTypeField.keepScanTarget(false, true, false, false, false), "我方类不入选");
        check(!NearbyTypeField.keepScanTarget(false, false, true, false, false), "盟友不入选");
        check(!NearbyTypeField.keepScanTarget(false, false, false, true, false), "已移除不入选");
        check(!NearbyTypeField.keepScanTarget(false, false, false, false, true), "已死不入选");
        check(NearbyTypeField.isVanillaKey("minecraft:zombie"), "minecraft 命名空间=原版");
        check(!NearbyTypeField.isVanillaKey("mod:critter"), "其他命名空间=非原版");
        check(!NearbyTypeField.isVanillaKey("minecraft2:zombie"), "前缀相似不算原版");
    }

    private static void testRanking() {
        Map<String, Integer> counts = new HashMap<String, Integer>();
        counts.put("mod:b", 2);
        counts.put("minecraft:zombie", 2);
        counts.put("mod:a", 5);
        counts.put("minecraft:creeper", 1);
        counts.put("Mod:A", 3);
        counts.put("terminalbane:own", 9);
        counts.put("bad key", 4);
        counts.put("mod:zero", 0);
        Map<String, String> names = new HashMap<String, String>();
        names.put("mod:a", "Critter A");
        names.put("minecraft:zombie", "Zombie");
        List<NearbyTypeField.BaseRow> rows = NearbyTypeField.buildRows(counts, names);
        eq(rows.size(), 4, "排行过滤非法/零计数（4 行）");
        eq(rows.get(0).typeKey, "mod:a", "数量降序第一名 mod:a");
        eq(rows.get(0).count, 8, "同名归一化合并计数 5+3=8");
        eq(rows.get(0).displayName, "Critter A", "显示名取映射");
        check(!rows.get(0).vanilla, "非原版行 vanilla=false");
        eq(rows.get(1).typeKey, "minecraft:zombie", "同数量按名称升序（minecraft:zombie 在 mod:b 前）");
        eq(rows.get(2).typeKey, "mod:b", "同数量名称排序第二名");
        eq(rows.get(3).typeKey, "minecraft:creeper", "最后一名");
        check(rows.get(1).vanilla && rows.get(3).vanilla, "minecraft 行标原版");
        eq(rows.get(2).displayName, "mod:b", "无显示名回退 typeKey");

        Map<String, Integer> many = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < 70; i++) {
            many.put(String.format(java.util.Locale.ROOT, "mod:t%02d", i), 70 - i);
        }
        List<NearbyTypeField.BaseRow> capped = NearbyTypeField.buildRows(many, null);
        eq(capped.size(), NearbyTypeField.MAX_TYPES, "排行截断到 64 类");
        eq(capped.get(0).typeKey, "mod:t00", "截断保留最高计数");
        eq(capped.get(63).typeKey, "mod:t63", "截断保留第 64 名");
        check(NearbyTypeField.buildRows(null, null).isEmpty(), "null 计数返回空排行");
    }

    private static void testPreviewToggleSnapshot() {
        Map<String, Integer> counts = new HashMap<String, Integer>();
        counts.put("minecraft:zombie", 2);
        counts.put("mod:a", 5);
        List<NearbyTypeField.BaseRow> rows = NearbyTypeField.buildRows(counts, null);
        Set<String> selected = ConcurrentHashMap.newKeySet();
        for (NearbyTypeField.BaseRow r : rows) {
            if (NearbyTypeField.defaultSelected(r.vanilla)) {
                selected.add(r.typeKey);
            }
        }
        eq(selected.size(), 1, "默认选中仅非原版（1 类）");
        NearbyTypeField.StoredPreview sp = new NearbyTypeField.StoredPreview(
                System.currentTimeMillis(), 128, "minecraft:overworld", 7, 2, rows, selected);
        NearbyTypeField.Preview snap0 = NearbyTypeField.snapshot(sp);
        check(snap0 != null, "快照非空");
        if (snap0 != null) {
            eq(snap0.selectedCount, 1, "快照 selectedCount=1");
            eq(snap0.rows.size(), 2, "快照行数 2");
            eq(snap0.totalTypes, 2, "快照 totalTypes");
            eq(snap0.scannedEntities, 7, "快照 scannedEntities");
            eq(snap0.radius, 128, "快照 radius");
            eq(snap0.dimension, "minecraft:overworld", "快照 dimension");
            for (NearbyTypeField.Row row : snap0.rows) {
                if ("minecraft:zombie".equals(row.typeKey)) {
                    check(!row.selected, "原版默认未选");
                    check(row.vanilla, "原版标记");
                }
                if ("mod:a".equals(row.typeKey)) {
                    check(row.selected, "非原版默认已选");
                    check(!row.vanilla, "非原版标记");
                }
            }
            boolean immutable;
            try {
                snap0.rows.add(null);
                immutable = false;
            } catch (UnsupportedOperationException expected) {
                immutable = true;
            }
            check(immutable, "快照 rows 不可变");
        }
        check(NearbyTypeField.toggleIn(sp, "minecraft:zombie"), "勾选原版类型后返回 true");
        NearbyTypeField.Preview snap1 = NearbyTypeField.snapshot(sp);
        check(snap1 != null && snap1.selectedCount == 2, "原版显式勾选后 selectedCount=2");
        check(!NearbyTypeField.toggleIn(sp, "minecraft:zombie"), "再次切换取消选中返回 false");
        check(!NearbyTypeField.toggleIn(sp, "mod:missing"), "不在预览内的类型拒绝切换");
        check(!NearbyTypeField.toggleIn(sp, "terminalbane:own"), "非法 key 拒绝切换");
        check(!NearbyTypeField.toggleIn(null, "mod:a"), "null 预览拒绝切换");
        NearbyTypeField.Preview snap2 = NearbyTypeField.snapshot(sp);
        check(snap2 != null && snap2.selectedCount == 1, "取消后 selectedCount 回到 1");
    }

    private static void testExtinctionManualEntry() {
        try {
            ExtinctionStore.clear();
            eq(ExtinctionStore.manualTypeCount(), 0, "清空后显式禁生类型 0");
            check(!ExtinctionStore.markTypeKey("", "test"), "空 key 返回 false");
            check(!ExtinctionStore.markTypeKey("   ", "test"), "纯空白 key 返回 false");
            check(!ExtinctionStore.markTypeKey(null, "test"), "null key 返回 false");
            check(!ExtinctionStore.markTypeKey("terminalbane:own", "test"), "拒绝自有命名空间");
            check(!ExtinctionStore.markTypeKey("minecraft:player", "test"), "拒绝玩家类型");
            check(!ExtinctionStore.markTypeKey("mod:bad key", "test"), "拒绝含空白 key");
            eq(ExtinctionStore.manualTypeCount(), 0, "非法 key 不入库");
            check(!ExtinctionStore.hasAnyType(), "非法 key 后 hasAnyType=false");
            check(ExtinctionStore.markTypeKey(" Mod:Critter ", "附近扫描确认"), "合法 key 首次加入返回 true");
            check(!ExtinctionStore.markTypeKey("mod:critter", "附近扫描确认"), "重复加入返回 false");
            eq(ExtinctionStore.manualTypeCount(), 1, "显式禁生类型计数 1（归一化）");
            check(ExtinctionStore.hasAnyType(), "extinctionPersist 关时手动类型也计入 hasAnyType");
            check(ExtinctionStore.line().contains("手动1"), "ExtinctionStore.line() 含手动计数");
            int cleared = ExtinctionStore.clear();
            check(cleared >= 1, "clear() 计入并清掉手动类型");
            eq(ExtinctionStore.manualTypeCount(), 0, "clear() 清空 MANUAL_TYPES");
            check(!ExtinctionStore.hasAnyType(), "clear() 后 hasAnyType=false");
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL testExtinctionManualEntry threw " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void testClearAllAndReset() {
        try {
            SpawnField.reset();
            check(!SpawnField.any(), "reset 后 any()=false");
            eq(SpawnField.fieldCount(), 0, "reset 后活跃场 0");
            eq(SpawnField.pendingCount(), 0, "reset 后待上线场 0");
            eq(SpawnField.clearAll(), 0, "空场 clearAll 返回 0");
            String line = SpawnField.line();
            check(line != null && line.contains("随身禁生场=场0") && line.contains("覆盖类型0"), "line() 含场数/覆盖类型");
            check(line.contains("拦截0") && line.contains("冻结0"), "line() 含拦截/冻结计数");
            check(SpawnField.line() != null && SpawnField.line().contains("更新0"), "line() 可重复读取");
            NearbyTypeField.reset();
            eq(NearbyTypeField.clearAllPreviews(), 0, "空预览 clearAllPreviews 返回 0");
            check(NearbyTypeField.preview(null) == null, "null 玩家预览返回 null");
            check(NearbyTypeField.selectedKeys(null).isEmpty(), "null 玩家已选为空");
            check(!NearbyTypeField.clearPreview(null), "null 玩家清预览返回 false");
            check(!SpawnField.clear(null), "null 玩家清场返回 false");
            check(NearbyTypeField.line().contains("附近扫描=预览0"), "附近扫描 line() 摘要");
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL testClearAllAndReset threw " + t);
            t.printStackTrace(System.out);
        }
    }
}
