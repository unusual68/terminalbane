/*
 * TerminalBane JS coremod（2026-12-26）
 *
 * 纯 Forge 核心入口（不需要 -javaagent / 原生库）：
 *   1) terminalbane_first_line：在 net.minecraft.client.main.Main#main 首条指令前插入
 *      com/terminalbane/core/TBFirstLine.ping()，整体 try/catch(Throwable)，异常绝不阻塞启动。
 *   2) terminalbane_enum_codec_tolerant：StringRepresentable 建表若使用两参
 *      Collectors.toMap(Function, Function)，重复 key 会让 <clinit> 抛 Duplicate key 崩启动。
 *      这里改成三参重载并补 BinaryOperator.minBy(naturalOrder())，先消除崩溃（保留较前 ordinal）。
 *
 * 约束（Forge Nashorn）：脚本里不能引用 java.lang.System；所有改动幂等、失败原样放行。
 */
var Opcodes = Java.type('org.objectweb.asm.Opcodes');
var InsnList = Java.type('org.objectweb.asm.tree.InsnList');
var MethodInsnNode = Java.type('org.objectweb.asm.tree.MethodInsnNode');
var InsnNode = Java.type('org.objectweb.asm.tree.InsnNode');
var LabelNode = Java.type('org.objectweb.asm.tree.LabelNode');
var JumpInsnNode = Java.type('org.objectweb.asm.tree.JumpInsnNode');
var TryCatchBlockNode = Java.type('org.objectweb.asm.tree.TryCatchBlockNode');

var TB_FIRST = 'com/terminalbane/core/TBFirstLine';
var TO_MAP_TWO = '(Ljava/util/function/Function;Ljava/util/function/Function;)Ljava/util/stream/Collector;';
var TO_MAP_THREE = '(Ljava/util/function/Function;Ljava/util/function/Function;Ljava/util/function/BinaryOperator;)Ljava/util/stream/Collector;';

function alreadyPatched(method, owner) {
    if (method == null || method.instructions == null) {
        return true;
    }
    var walk = method.instructions.getFirst();
    while (walk != null) {
        if (walk.getOpcode() == Opcodes.INVOKESTATIC && walk.owner == owner) {
            return true;
        }
        walk = walk.getNext();
    }
    return false;
}

/* 在 Main#main 第一条指令前插入：try { TBFirstLine.ping(); } catch (Throwable t) {} */
function firstLine(method) {
    try {
        if (method == null || method.instructions == null) {
            return method;
        }
        if (alreadyPatched(method, TB_FIRST)) {
            return method;
        }
        var insns = method.instructions;
        var begin = new LabelNode();
        var after = new LabelNode();
        var handler = new LabelNode();
        var head = new InsnList();
        head.add(begin);
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TB_FIRST, 'ping', '()V', false));
        head.add(new JumpInsnNode(Opcodes.GOTO, after));
        head.add(handler);
        head.add(new InsnNode(Opcodes.POP));
        head.add(after);
        insns.insert(head);
        if (method.tryCatchBlocks == null) {
            method.tryCatchBlocks = new java.util.ArrayList();
        }
        method.tryCatchBlocks.add(0, new TryCatchBlockNode(begin, handler, handler, 'java/lang/Throwable'));
        method.maxStack = Math.max(method.maxStack, 2);
        return method;
    } catch (e) {
        return method;
    }
}

/* 扫描 StringRepresentable 的全部方法：两参 Collectors.toMap -> 三参 + minBy(naturalOrder) */
function tolerantToMap(node) {
    try {
        if (node == null || node.methods == null) {
            return node;
        }
        for (var i = 0; i < node.methods.size(); i++) {
            var method = node.methods.get(i);
            if (method == null || method.instructions == null) {
                continue;
            }
            var insns = method.instructions.toArray();
            var touched = false;
            for (var k = 0; k < insns.length; k++) {
                var insn = insns[k];
                if (insn.getClass().getName() != 'org.objectweb.asm.tree.MethodInsnNode') {
                    continue;
                }
                if (insn.owner != 'java/util/stream/Collectors' || insn.name != 'toMap') {
                    continue;
                }
                if (insn.desc != TO_MAP_TWO) {
                    continue;
                }
                var push = new InsnList();
                /* 接口静态方法：常量池必须是 InterfaceMethodref，itf=true */
                push.add(new MethodInsnNode(Opcodes.INVOKESTATIC, 'java/util/Comparator', 'naturalOrder', '()Ljava/util/Comparator;', true));
                push.add(new MethodInsnNode(Opcodes.INVOKESTATIC, 'java/util/function/BinaryOperator', 'minBy',
                    '(Ljava/util/Comparator;)Ljava/util/function/BinaryOperator;', true));
                method.instructions.insertBefore(insn, push);
                insn.desc = TO_MAP_THREE;
                method.maxStack = Math.max(method.maxStack, 4);
                touched = true;
            }
        }
    } catch (e) {
        return node;
    }
    return node;
}

function initializeCoreMod() {
    return {
        'terminalbane_first_line': {
            'target': {
                'type': 'METHOD',
                'class': 'net.minecraft.client.main.Main',
                'methodName': 'main',
                'methodDesc': '([Ljava/lang/String;)V'
            },
            'transformer': firstLine
        },
        'terminalbane_enum_codec_tolerant': {
            'target': {
                'type': 'CLASS',
                'name': 'net.minecraft.util.StringRepresentable'
            },
            'transformer': tolerantToMap
        }
    };
}
