package com.terminalbane.agent;

import java.io.File;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

/**
 * 【修645】批准名单必须可**撤销** —— 治「生物看不见」的最后一环。
 *
 * <h3>实机事故（10-28 22:57 局）</h3>
 * 用户报"模组生物看不见"。本轮新增的诊断日志一次锁定了根因：
 * <pre>
 *   [修644 整类封印来源] ...AdamanshockEntity ← sealClasses 条目 [AdamanshockEntity]（共 193 条）
 *   [修644 护栏判定] ...AdamanshockEntity#m_8107_ seal=true namedByUser=true isEntity=true ⇒ 放行
 * </pre>
 * `sealClasses` 里积了 **193 条**（配置文件只写了 1 条），其中大量是实体类。
 * 护栏判定 `isEntity=true` 是对的，但 `namedByUser=true` 让它放行 —— 而那个"用户"其实是
 * 历史上点过的批准按钮，**早就没人记得了**。
 *
 * <h3>根因：批准只增不减</h3>
 * `Proposals.poll` 里 `now2`（当前批准列表）被收集却**从未使用** ⇒ 从
 * `terminalbane-approved.txt` 删掉条目**不会撤销封印**，一旦批准过就永久生效。
 *
 * <h3>本测试锁住什么</h3>
 * ① 批准 → 进 sealClasses；
 * ② 从文件删掉 → 下一轮 poll **必须**把它从 sealClasses 撤掉；
 * ③ 反面对照：仍在文件里的条目**不许**被撤（否则批准功能等于废掉）。
 */
public final class TestApprovalRevoke {

    private static int pass;
    private static int fail;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("  ✗ " + what);
        }
    }

    public static void main(String[] args) throws Exception {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "tb-test-approve-" + System.nanoTime());
        tmp.mkdirs();
        System.setProperty("tb.stateDir", tmp.getAbsolutePath());

        File ap = new File(tmp, "terminalbane-approved.txt");
        AgentConfig cfg = new AgentConfig();

        // ---------- ① 批准一个类 ⇒ 进 sealClasses ----------
        String keep = "com.example.keep.KeepClass";
        String drop = "net.mcreator.ultimateskeletons.entity.BallEntity";
        writeLines(ap, keep + "\n" + drop + "\n");
        Proposals.poll(cfg);
        check("① 批准后：keep 进 sealClasses", cfg.sealClasses.contains(keep));
        check("① 批准后：drop 进 sealClasses", cfg.sealClasses.contains(drop));
        check("① 批准后：drop 的斜杠形式也在（旧行为，保持兼容）",
                cfg.sealClasses.contains(drop.replace('.', '/')));

        // ---------- ② 从文件删掉 drop ⇒ 必须被撤销 ----------
        // poll 有 10 秒节流，这里用反射把 lastPoll 归零（等价于"过了 10 秒"）
        resetPollThrottle();
        writeLines(ap, keep + "\n");
        Proposals.poll(cfg);
        check("② ★撤销：drop 已不在批准文件 ⇒ 从 sealClasses 撤掉", !cfg.sealClasses.contains(drop));
        check("② ★撤销：drop 的斜杠形式也撤掉", !cfg.sealClasses.contains(drop.replace('.', '/')));

        // ---------- ③ 反面对照：仍在文件里的 keep 不许被撤 ----------
        check("③ ★反面对照：keep 仍在批准文件 ⇒ 必须留在 sealClasses（否则批准功能废掉）",
                cfg.sealClasses.contains(keep));

        // ---------- ④ 撤销后不会被"重新批准"回灌 ----------
        resetPollThrottle();
        Proposals.poll(cfg);
        check("④ 再跑一轮：drop 不会被回灌（APPROVED_LAST 已清）", !cfg.sealClasses.contains(drop));

        deleteRec(tmp);
        System.out.println("== 修645 批准可撤销：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }

    private static void writeLines(File f, String content) throws Exception {
        try (PrintWriter w = new PrintWriter(f, "UTF-8")) {
            w.print(content);
        }
    }

    /** poll 的 10 秒节流：把 lastPoll 归零，模拟"时间过去了"。 */
    private static void resetPollThrottle() throws Exception {
        Field f = Proposals.class.getDeclaredField("lastPoll");
        f.setAccessible(true);
        f.setLong(null, 0L);
    }

    private static void deleteRec(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteRec(k);
            }
        }
        f.delete();
    }
}
