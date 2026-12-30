/*
 * 【修1293】TerminalBane native JVMTI bridge（aarch64 / 无 libc 依赖）。
 *
 * 为什么要有它（参考公开的 JVMTI ClassFileLoadHook 机制）：
 *   纯 Java 的 Instrumentation 有三件事做不到：
 *     ① 原生 ClassFileLoadHook 摘不掉——对手 removeTransformer 只能摘 Java 层注册的；
 *     ② 隐藏类（Lookup.defineHiddenClass）的**字节拿不到**，Java 侧无法 retransform/dump；
 *     ③ 无法证明"Java 层 transformer 还活着"以外的原生通道存在。
 *
 * 本文件只做两件**低风险**的事，不做字节改写：
 *   · 统计 ClassFileLoadHook 回调次数（原生心跳，能证明通道没被 Java 层摘）；
 *   · 把**隐藏类**（名字里带 "/0x" 的）的字节抓进一个有界环形缓冲，Java 侧事后 drain 落盘。
 * 不改任何类的字节（new_class_data 恒为 NULL）⇒ 不参与加载时序，不会把游戏搞崩。
 *
 * 设计约束（为了能同时跑在 FCL 的 bionic JRE 和容器的 glibc JDK 上）：
 *   · 不依赖 libc：自己实现 copy/len/contains，编译用 -nostdlib -fno-builtin -ffreestanding；
 *   · 只从 JNI_OnLoad 拿 JavaVM*，再 GetEnv 拿 jvmtiEnv*（GetEnv 在 live 阶段可用）；
 *   · 回调里**不调任何 JNI**（没有 reentrancy/类加载风险），只写静态环形缓冲；
 *   · 加载失败（Android 不接受这个 ELF 等）由 Java 侧 catch，功能自动关闭。
 */
#include <jni.h>
#include <jvmti.h>

#define TB_REC_MAX   256
#define TB_NAME_MAX  192
#define TB_DATA_MAX  2048
#define TB_TAIL_MAX  32

/* 【修1295】钉住表：Java 侧把"我封好的字节"交给 native，之后任何 retransform/重定义
 * 只要命中同名类，native 直接改回这份字节 —— 即使 Java transformer 被摘也能恢复。
 * 只钉 Java 侧主动登记的自有/通用目标字节，不按第三方包名或类名筛选。 */
#define TB_PIN_MAX        256
#define TB_PIN_NAME_MAX   192
#define TB_PIN_BYTES_MAX  262144

typedef struct {
    volatile int used;      /* 1 = 有效 */
    int len;
    unsigned char* bytes;   /* jvmti Allocate 出来的，替换时 Deallocate */
    char name[TB_PIN_NAME_MAX];
} TbPin;

static TbPin gPin[TB_PIN_MAX];
static volatile int gPinCount = 0;
static volatile int gPinHits = 0;

typedef struct {
    volatile int seq;           /* 写入完成标记 = idx+1（int 原子在 aarch64 上是内联指令，不会引 libgcc 的 __aarch64_ldadd8_relax） */
    int nameLen;
    int dataLen;
    int tailLen;
    char name[TB_NAME_MAX];
    unsigned char data[TB_DATA_MAX];
    unsigned char tail[TB_TAIL_MAX];
} TbRec;

static TbRec gRec[TB_REC_MAX];
static volatile int gSeq = 0;         /* 已产生记录数（int：避免 aarch64 64 位原子被 outline 成 libgcc 符号） */
static volatile int gHookCalls = 0;   /* CFLH 回调总次数 */
static volatile int gHidden = 0;      /* 其中隐藏类次数（/0x） */
static volatile int gWatched = 0;     /* 关注前缀命中次数 */
static volatile int gRedefCalls = 0;
static volatile int gRearms = 0;      /* 【修1297】重新武装次数（钩子被对手 DISABLE 后救回来） */  /* 其中"retransform/重定义"触发的回调次数（证明 JVM 真的在重定义） */
static volatile int  gReady = 0;
static volatile int  gAddAllCaps = 0;
static volatile int  gEarlyCaps = 0;
static jvmtiEnv* gJvmti = 0;

/* ---------------- 【P2-10】Java↔native 邮箱 + 原生看门线程 ---------------- */
/* 邮箱：Java 侧投递命令（cmd=1 PING / 2 REARM / 3 UNPIN_ALL），原生看门线程异步消费。
 * 为什么异步：对手若在 transform 回调里把 Java 层 Instrumentation 锁死/摘钩，Java 线程
 * 再去调 nativeRearm 可能被堵；原生线程不依赖 Java 回调，直接 SetEventNotificationMode。 */
#define TB_MB_MAX 32
typedef struct {
    volatile int state;   /* 0 空 / 1 待消费（release/acquire 配对） */
    int cmd;
    int arg;
} TbCmd;
static TbCmd gMb[TB_MB_MAX];
static volatile int gMbHead = 0;
static volatile int gMbTail = 0;
static volatile int gMbCount = 0;
static volatile int gMbSent = 0;
static volatile int gMbDone = 0;
static volatile int gWatchTicks = 0;
static volatile int gWatchRearms = 0;
static volatile int gWatchFails = 0;
static volatile int gWatchStarted = 0;
static jrawMonitorID gWatchMon = 0;

/* ---------------- 无 libc 的小工具 ---------------- */

static void tbCopy(void* dst, const void* src, int n) {
    unsigned char* d = (unsigned char*) dst;
    const unsigned char* s = (const unsigned char*) src;
    int i;
    for (i = 0; i < n; i++) {
        d[i] = s[i];
    }
}

static void tbZero(void* dst, int n) {
    unsigned char* d = (unsigned char*) dst;
    int i;
    for (i = 0; i < n; i++) {
        d[i] = 0;
    }
}

static int tbLen(const char* s) {
    int n = 0;
    if (s == 0) {
        return 0;
    }
    while (s[n] != 0) {
        n++;
    }
    return n;
}

/** 是否存在子串（子串很短，直接朴素匹配）。 */
static int tbHas(const char* s, const char* needle) {
    int i;
    int j;
    int nl = tbLen(needle);
    if (s == 0 || nl <= 0) {
        return 0;
    }
    for (i = 0; s[i] != 0; i++) {
        for (j = 0; j < nl; j++) {
            if (s[i + j] != needle[j]) {
                break;
            }
        }
        if (j == nl) {
            return 1;
        }
    }
    return 0;
}

/** 字符串相等（无 libc）。 */
static int tbEq(const char* a, const char* b) {
    int i = 0;
    if (a == 0 || b == 0) {
        return 0;
    }
    while (a[i] != 0 && b[i] != 0) {
        if (a[i] != b[i]) {
            return 0;
        }
        i++;
    }
    return a[i] == 0 && b[i] == 0;
}

/** 查钉住表；返回槽位（-1 = 没钉）。 */
static int tbPinFind(const char* name) {
    int i;
    if (name == 0) {
        return -1;
    }
    for (i = 0; i < TB_PIN_MAX; i++) {
        if (gPin[i].used) {
            if (tbEq(gPin[i].name, name)) {
                return i;
            }
        }
    }
    return -1;
}

/**
 * 需要抓字节的类：
 *   · 隐藏类（pkg/Foo/0x…）——任何来源的隐藏/匿名定义都按通用规则采集；
 *   · 自有命名空间：只额外采集 com/terminalbane/，避免把 JVM 启动的几千个类灌进来。
 * 不按任何第三方包名前缀筛选；如用户需要扩展观测范围，应在 Java 侧用户配置中提供通用目标，
 * 而不是在 native 源码中预置第三方名单。
 */
static const char* TB_WATCH[] = {
    "com/terminalbane/"
};

static int tbWatched(const char* name) {
    int i;
    if (tbHas(name, "/0x")) {
        return 1;
    }
    for (i = 0; i < (int) (sizeof(TB_WATCH) / sizeof(TB_WATCH[0])); i++) {
        if (tbHas(name, TB_WATCH[i])) {
            return 1;
        }
    }
    return 0;
}

/* ---------------- ClassFileLoadHook（只观测） ---------------- */

static void JNICALL tbClassFileLoad(jvmtiEnv* jvmti_env, JNIEnv* jni_env,
                                    jclass class_being_redefined, jobject loader,
                                    const char* name, jobject protection_domain,
                                    jint class_data_len, const unsigned char* class_data,
                                    jint* new_class_data_len, unsigned char** new_class_data) {
    int seq;
    TbRec* r;
    int nl;
    int dl;
    int tl;
    (void) jvmti_env;
    (void) jni_env;
    (void) class_being_redefined;
    (void) loader;
    (void) protection_domain;
    /* 不改字节：明确把输出留空。 */
    if (new_class_data_len != 0) {
        *new_class_data_len = 0;
    }
    if (new_class_data != 0) {
        *new_class_data = 0;
    }
    __atomic_fetch_add(&gHookCalls, 1, __ATOMIC_RELAXED);
    if (class_being_redefined != 0) {
        __atomic_fetch_add(&gRedefCalls, 1, __ATOMIC_RELAXED);
    }
    /* 【修1295】钉住的类：无论谁触发（首载/retransform/对手重定义），一律换回我们封好的字节。 */
    if (name != 0) {
        int pi = tbPinFind(name);
        if (pi >= 0 && gPin[pi].used && gPin[pi].bytes != 0 && gPin[pi].len > 0) {
            if (new_class_data_len != 0) {
                *new_class_data_len = gPin[pi].len;
            }
            if (new_class_data != 0) {
                *new_class_data = gPin[pi].bytes;
            }
            __atomic_fetch_add(&gPinHits, 1, __ATOMIC_RELAXED);
            return;
        }
    }
    if (name == 0 || class_data == 0 || !tbWatched(name)) {
        return;
    }
    if (tbHas(name, "/0x")) {
        __atomic_fetch_add(&gHidden, 1, __ATOMIC_RELAXED);
    }
    __atomic_fetch_add(&gWatched, 1, __ATOMIC_RELAXED);
    seq = __atomic_fetch_add(&gSeq, 1, __ATOMIC_RELAXED);
    r = &gRec[seq % TB_REC_MAX];
    nl = tbLen(name);
    if (nl > TB_NAME_MAX - 1) {
        nl = TB_NAME_MAX - 1;
    }
    tbCopy(r->name, name, nl);
    r->name[nl] = 0;
    r->nameLen = nl;
    dl = (int) class_data_len;
    if (dl < 0) {
        dl = 0;
    }
    r->dataLen = dl;
    if (dl > TB_DATA_MAX) {
        dl = TB_DATA_MAX;
    }
    tbCopy(r->data, class_data, dl);
    tl = (int) class_data_len;
    if (tl > TB_TAIL_MAX) {
        tl = TB_TAIL_MAX;
    }
    if (tl < 0) {
        tl = 0;
    }
    r->tailLen = tl;
    if (tl > 0) {
        tbCopy(r->tail, class_data + (class_data_len - tl), tl);
    }
    __atomic_store_n(&r->seq, seq + 1, __ATOMIC_RELEASE);
}

/* ---------------- 【P2-10】原生看门/邮箱/自证 ---------------- */

static int tbRearmInternal(void) {
    jvmtiEventCallbacks cbs;
    if (!gReady || gJvmti == 0) {
        return 0;
    }
    tbZero(&cbs, (int) sizeof(cbs));
    cbs.ClassFileLoadHook = &tbClassFileLoad;
    if ((*gJvmti)->SetEventCallbacks(gJvmti, &cbs, (jint) sizeof(cbs)) != JVMTI_ERROR_NONE) {
        return 0;
    }
    if ((*gJvmti)->SetEventNotificationMode(gJvmti, JVMTI_ENABLE,
            JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, 0) != JVMTI_ERROR_NONE) {
        return 0;
    }
    __atomic_fetch_add(&gRearms, 1, __ATOMIC_RELAXED);
    return 1;
}

static void tbUnpinAllInternal(void) {
    int i;
    for (i = 0; i < TB_PIN_MAX; i++) {
        gPin[i].used = 0;
        gPin[i].len = 0;
        gPin[i].bytes = 0;
        gPin[i].name[0] = 0;
    }
    gPinCount = 0;
}

static void tbDrainMailbox(void) {
    while (__atomic_load_n(&gMbCount, __ATOMIC_ACQUIRE) > 0) {
        int slot = __atomic_load_n(&gMbTail, __ATOMIC_RELAXED) % TB_MB_MAX;
        int cmd;
        if (__atomic_load_n(&gMb[slot].state, __ATOMIC_ACQUIRE) != 1) {
            break;
        }
        cmd = gMb[slot].cmd;
        if (cmd == 2) {
            if (tbRearmInternal()) {
                __atomic_fetch_add(&gWatchRearms, 1, __ATOMIC_RELAXED);
            } else {
                __atomic_fetch_add(&gWatchFails, 1, __ATOMIC_RELAXED);
            }
        } else if (cmd == 3) {
            tbUnpinAllInternal();
        }
        __atomic_store_n(&gMb[slot].state, 0, __ATOMIC_RELEASE);
        __atomic_fetch_add(&gMbTail, 1, __ATOMIC_RELAXED);
        __atomic_fetch_sub(&gMbCount, 1, __ATOMIC_RELAXED);
        __atomic_fetch_add(&gMbDone, 1, __ATOMIC_RELAXED);
    }
}

static void JNICALL tbWatchThread(jvmtiEnv* jv, JNIEnv* jn, void* arg) {
    (void) jn;
    (void) arg;
    while (1) {
        if (gWatchMon != 0 && jv != 0) {
            if ((*jv)->RawMonitorEnter(jv, gWatchMon) == JVMTI_ERROR_NONE) {
                (*jv)->RawMonitorWait(jv, gWatchMon, 5000);
                (*jv)->RawMonitorExit(jv, gWatchMon);
            }
        }
        __atomic_fetch_add(&gWatchTicks, 1, __ATOMIC_RELAXED);
        tbDrainMailbox();
        /* 每 5s 重新 ENABLE CFLH：即便对手调 nativeDisable 或 Java Instrumentation 层
         * 被 removeTransformer，原生钩子最多 5s 内自动顶回。 */
        if (gJvmti != 0) {
            if ((*gJvmti)->SetEventNotificationMode(gJvmti, JVMTI_ENABLE,
                    JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, 0) == JVMTI_ERROR_NONE) {
                __atomic_fetch_add(&gWatchRearms, 1, __ATOMIC_RELAXED);
            } else {
                __atomic_fetch_add(&gWatchFails, 1, __ATOMIC_RELAXED);
            }
        }
    }
}

/* aarch64 原始 syscall（无 libc）。openat=56, read=63, close=57（Android/Linux 通用）。 */
static long tbSys4(long n, long a, long b, long c, long d) {
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x8 __asm__("x8") = n;
    __asm__ volatile("svc #0" : "+r"(x0)
                     : "r"(x1), "r"(x2), "r"(x3), "r"(x8)
                     : "memory");
    return x0;
}

/* 入口 */
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    jvmtiEnv* env = 0;
    jvmtiCapabilities caps;
    jvmtiEventCallbacks cbs;
    jint rc;
    (void) reserved;
    if (vm == 0) {
        return JNI_VERSION_1_8;
    }
    if ((*vm)->GetEnv(vm, (void**) &env, JVMTI_VERSION_1_2) != JNI_OK) {
        if ((*vm)->GetEnv(vm, (void**) &env, JVMTI_VERSION_1_1) != JNI_OK) {
            return JNI_VERSION_1_8;   /* 拿不到 JVMTI：功能关闭，但 .so 加载成功 */
        }
    }
    if (env == 0) {
        return JNI_VERSION_1_8;
    }
    tbZero(&caps, (int) sizeof(caps));
    caps.can_generate_all_class_hook_events = 1;
    rc = (*env)->AddCapabilities(env, &caps);
    if (rc == JVMTI_ERROR_NONE) {
        gAddAllCaps = 1;
    }
    /* 早期类钩子（live 阶段多半加不上；加不上就算了） */
    tbZero(&caps, (int) sizeof(caps));
    caps.can_generate_early_class_hook_events = 1;
    if ((*env)->AddCapabilities(env, &caps) == JVMTI_ERROR_NONE) {
        gEarlyCaps = 1;
    }
    tbZero(&cbs, (int) sizeof(cbs));
    cbs.ClassFileLoadHook = &tbClassFileLoad;
    if ((*env)->SetEventCallbacks(env, &cbs, (jint) sizeof(cbs)) != JVMTI_ERROR_NONE) {
        return JNI_VERSION_1_8;
    }
    if ((*env)->SetEventNotificationMode(env, JVMTI_ENABLE,
            JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, 0) != JVMTI_ERROR_NONE) {
        return JNI_VERSION_1_8;
    }
    gJvmti = env;
    gReady = 1;
    /* 【P2-10】创建原生看门线程（失败只降级：Java 侧仍可显式 nativeRearm）。 */
    if (gWatchMon == 0
            && (*env)->CreateRawMonitor(env, "tb-native-watch", &gWatchMon) == JVMTI_ERROR_NONE
            && gWatchMon != 0) {
        if ((*env)->RunAgentThread(env, 0, &tbWatchThread, 0,
                JVMTI_THREAD_NORM_PRIORITY) == JVMTI_ERROR_NONE) {
            gWatchStarted = 1;
        }
    }
    return JNI_VERSION_1_8;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeReady(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return gReady;
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeHookCalls(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gHookCalls, __ATOMIC_RELAXED);
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeWatchedSeen(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gWatched, __ATOMIC_RELAXED);
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeHiddenSeen(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gHidden, __ATOMIC_RELAXED);
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeSeq(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gSeq, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeCaps(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (gAddAllCaps ? 1 : 0) | (gEarlyCaps ? 2 : 0);
}

/**
 * 读第 idx 条记录。
 * nameOut/dataOut/tailOut 由 Java 侧按固定长度准备；meta 出参：meta[0]=dataLen, meta[1]=tailLen, meta[2]=nameLen。
 * @return 1 = 成功；0 = 记录不存在/已被覆盖（读撕裂）；-1 = 参数错
 */
JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeReadRecord(
        JNIEnv* e, jclass c, jlong idx, jbyteArray nameOut, jbyteArray dataOut,
        jbyteArray tailOut, jintArray meta) {
    int cur;
    TbRec* r;
    jbyte* nb;
    jbyte* db;
    jbyte* tb;
    jint* mb;
    int nl;
    int dl;
    int tl;
    (void) e;
    (void) c;
    if (nameOut == 0 || dataOut == 0 || tailOut == 0 || meta == 0 || idx < 0) {
        return -1;
    }
    cur = __atomic_load_n(&gSeq, __ATOMIC_ACQUIRE);
    {
        long curL = (long) (unsigned int) cur;
        if (idx >= curL || curL - idx > TB_REC_MAX) {
            return 0;
        }
    }
    if (0) {
        return 0;
    }
    r = &gRec[idx % TB_REC_MAX];
    if (__atomic_load_n(&r->seq, __ATOMIC_ACQUIRE) != (int) (idx + 1L)) {
        return 0;   /* 已被新记录覆盖 */
    }
    nl = r->nameLen;
    dl = r->dataLen;
    tl = r->tailLen;
    if (nl < 0 || nl >= TB_NAME_MAX) {
        nl = 0;
    }
    if (dl < 0) {
        dl = 0;
    }
    if (tl < 0) {
        tl = 0;
    }
    if (dl > TB_DATA_MAX) {
        dl = TB_DATA_MAX;
    }
    if (tl > TB_TAIL_MAX) {
        tl = TB_TAIL_MAX;
    }
    nb = (*e)->GetByteArrayElements(e, nameOut, 0);
    if (nb == 0) {
        return 0;
    }
    tbZero(nb, (*e)->GetArrayLength(e, nameOut));
    tbCopy(nb, r->name, nl);
    (*e)->ReleaseByteArrayElements(e, nameOut, nb, 0);
    db = (*e)->GetByteArrayElements(e, dataOut, 0);
    if (db == 0) {
        return 0;
    }
    tbCopy(db, r->data, dl);
    (*e)->ReleaseByteArrayElements(e, dataOut, db, 0);
    tb = (*e)->GetByteArrayElements(e, tailOut, 0);
    if (tb == 0) {
        return 0;
    }
    tbCopy(tb, r->tail, tl);
    (*e)->ReleaseByteArrayElements(e, tailOut, tb, 0);
    mb = (*e)->GetIntArrayElements(e, meta, 0);
    if (mb == 0) {
        return 0;
    }
    mb[0] = dl;
    mb[1] = tl;
    mb[2] = nl;
    mb[3] = (jint) r->dataLen;
    (*e)->ReleaseIntArrayElements(e, meta, mb, 0);
    return 1;
}

/* ---------------- 【修1295】钉住（native 侧强制回写我们封好的字节） ---------------- */

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativePin(
        JNIEnv* e, jclass c, jbyteArray nameArr, jbyteArray dataArr) {
    int nl;
    int dl;
    int slot;
    int cnt;
    int i;
    char name[TB_PIN_NAME_MAX];
    unsigned char* mem = 0;
    jbyte* nb;
    jbyte* db;
    (void) c;
    if (!gReady || e == 0 || nameArr == 0 || dataArr == 0 || gJvmti == 0) {
        return 0;
    }
    nl = (*e)->GetArrayLength(e, nameArr);
    dl = (*e)->GetArrayLength(e, dataArr);
    if (nl <= 0 || nl >= TB_PIN_NAME_MAX || dl <= 0 || dl > TB_PIN_BYTES_MAX) {
        return 0;
    }
    nb = (*e)->GetByteArrayElements(e, nameArr, 0);
    if (nb == 0) {
        return 0;
    }
    tbCopy(name, nb, nl);
    name[nl] = 0;
    (*e)->ReleaseByteArrayElements(e, nameArr, nb, JNI_ABORT);
    if ((*gJvmti)->Allocate(gJvmti, (jlong) dl, &mem) != JVMTI_ERROR_NONE || mem == 0) {
        return 0;
    }
    db = (*e)->GetByteArrayElements(e, dataArr, 0);
    if (db == 0) {
        (*gJvmti)->Deallocate(gJvmti, mem);
        return 0;
    }
    tbCopy(mem, db, dl);
    (*e)->ReleaseByteArrayElements(e, dataArr, db, JNI_ABORT);
    slot = tbPinFind(name);
    if (slot < 0) {
        slot = -1;
        for (i = 0; i < TB_PIN_MAX; i++) {
            if (!gPin[i].used) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            slot = 0;   /* 表满：覆盖 0 号（旧字节故意不 Deallocate，防回调并发读到已释放内存） */
        }
    } else if (gPin[slot].len == dl && gPin[slot].bytes != 0) {
        /* 同长度同内容：直接用旧的，避免每 tick 反复分配 */
        int same = 1;
        for (i = 0; i < dl; i++) {
            if (gPin[slot].bytes[i] != mem[i]) {
                same = 0;
                break;
            }
        }
        if (same) {
            (*gJvmti)->Deallocate(gJvmti, mem);
            return 1;
        }
    }
    gPin[slot].len = dl;
    gPin[slot].bytes = mem;
    tbCopy(gPin[slot].name, name, nl + 1);
    gPin[slot].used = 1;
    cnt = 0;
    for (i = 0; i < TB_PIN_MAX; i++) {
        if (gPin[i].used) {
            cnt++;
        }
    }
    gPinCount = cnt;
    return 1;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeUnpin(
        JNIEnv* e, jclass c, jbyteArray nameArr) {
    int nl;
    int i;
    int slot;
    char name[TB_PIN_NAME_MAX];
    jbyte* nb;
    (void) c;
    if (e == 0 || nameArr == 0) {
        return 0;
    }
    nl = (*e)->GetArrayLength(e, nameArr);
    if (nl <= 0 || nl >= TB_PIN_NAME_MAX) {
        return 0;
    }
    nb = (*e)->GetByteArrayElements(e, nameArr, 0);
    if (nb == 0) {
        return 0;
    }
    tbCopy(name, nb, nl);
    name[nl] = 0;
    (*e)->ReleaseByteArrayElements(e, nameArr, nb, JNI_ABORT);
    slot = tbPinFind(name);
    if (slot < 0) {
        return 0;
    }
    gPin[slot].used = 0;   /* 先摘链，旧字节留给可能正在跑的回调 */
    gPin[slot].len = 0;
    gPin[slot].bytes = 0;
    gPin[slot].name[0] = 0;
    gPinCount = 0;
    for (i = 0; i < TB_PIN_MAX; i++) {
        if (gPin[i].used) {
            gPinCount++;
        }
    }
    return 1;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeUnpinAll(JNIEnv* e, jclass c) {
    int i;
    int n = 0;
    (void) e;
    (void) c;
    for (i = 0; i < TB_PIN_MAX; i++) {
        if (gPin[i].used) {
            n++;
        }
        gPin[i].used = 0;
        gPin[i].len = 0;
        gPin[i].bytes = 0;
        gPin[i].name[0] = 0;
    }
    gPinCount = 0;
    return n;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativePinned(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return gPinCount;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativePinHits(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jint) (unsigned int) __atomic_load_n(&gPinHits, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeRedefCalls(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jint) (unsigned int) __atomic_load_n(&gRedefCalls, __ATOMIC_RELAXED);
}

/* ---------------- 【20261225】隐藏类解锁（清 Klass::_access_flags 的 JVM_ACC_IS_HIDDEN_CLASS 位） ----------------
 * 背景：JDK17 的 JVMTI 拒绝 retransform 隐藏类（InstanceKlass::is_hidden() ⇒ is_modifiable_class=false），
 * 且隐藏类首载不走 CFLH（KlassFactory::create_from_stream 里 !is_hidden 才 check_class_file_load_hook）。
 * 本机 OpenJDK 17 aarch64 实测（/tmp/hprobe）：
 *   · JNI 的 jclass 是句柄：mirror = *(void**)jc
 *   · mirror + 16 处是该 Class 的 Klass*（JDK17 固定布局，压缩 oops 下同样为 16）
 *   · Klass + 164 是 32 位 _access_flags；隐藏类该值含 0x04000000（JVM_ACC_IS_HIDDEN_CLASS）
 *   · 仅清这一位 ⇒ Class.isHidden() 立刻 false、Instrumentation.isModifiableClass 变 true，
 *     随后 Java 侧 retransformClasses 成功（CFLH name 形如 pkg/Cls+0x…，classBeingRedefined 非 null）
 * 安全边界：只碰隐藏位；仅当该位为 1 时清零并返回 1（否则返回 0，不写任何内存）。
 * 不依赖 libc（纯 volatile 读写，不引 __atomic 64 位/RFU 辅助符号）。JDK 布局改变时最坏情况是
 * 返回 0/读到无效值 —— 因此 Java 侧先 isHidden() 判定、调用后再核验，绝不盲写。
 */
#define TB_JDK17_MIRROR_KLASS_OFF   16
#define TB_JDK17_KLASS_FLAGS_OFF    164
#define TB_JVM_ACC_IS_HIDDEN_CLASS  0x04000000u

/** 只读探针：返回目标 Class 的 Klass::_access_flags（失败/null 返回 -1）。不写内存。 */
JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeClassFlagsRead(
        JNIEnv* e, jclass c, jclass target) {
    unsigned long handle;
    unsigned long mirror;
    unsigned long klass;
    unsigned int flags;
    (void) e;
    (void) c;
    if (target == 0) {
        return -1;
    }
    handle = (unsigned long) target;
    mirror = *(volatile unsigned long*) handle;
    if (mirror == 0) {
        return -1;
    }
    klass = *(volatile unsigned long*) (mirror + TB_JDK17_MIRROR_KLASS_OFF);
    if (klass == 0) {
        return -1;
    }
    flags = *(volatile unsigned int*) (klass + TB_JDK17_KLASS_FLAGS_OFF);
    return (jlong) (unsigned int) flags;
}

/**
 * 清隐藏位：仅当 JVM_ACC_IS_HIDDEN_CLASS 位为 1 时清 0 并返回 1；否则返回 0（不写别的内存）。
 * 调用前 Java 侧必须确认目标确实是隐藏类（Class.isHidden()）且 native 已就绪。
 */
JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeUnhideClass(
        JNIEnv* e, jclass c, jclass target) {
    unsigned long handle;
    unsigned long mirror;
    unsigned long klass;
    unsigned int flags;
    (void) e;
    (void) c;
    if (target == 0) {
        return 0;
    }
    handle = (unsigned long) target;
    mirror = *(volatile unsigned long*) handle;
    if (mirror == 0) {
        return 0;
    }
    klass = *(volatile unsigned long*) (mirror + TB_JDK17_MIRROR_KLASS_OFF);
    if (klass == 0) {
        return 0;
    }
    flags = *(volatile unsigned int*) (klass + TB_JDK17_KLASS_FLAGS_OFF);
    if ((flags & TB_JVM_ACC_IS_HIDDEN_CLASS) == 0) {
        return 0;   /* 不是隐藏类 / 已清过：不写任何内存 */
    }
    *(volatile unsigned int*) (klass + TB_JDK17_KLASS_FLAGS_OFF) = flags & ~TB_JVM_ACC_IS_HIDDEN_CLASS;
    return 1;
}

/* ---------------- 【修1297】重新武装（自愈） ---------------- */

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeRearm(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    if (!gReady || gJvmti == 0) {
        return 0;
    }
    return tbRearmInternal();
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeDisable(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    if (!gReady || gJvmti == 0) {
        return 0;
    }
    return (*gJvmti)->SetEventNotificationMode(gJvmti, JVMTI_DISABLE,
            JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, 0) == JVMTI_ERROR_NONE ? 1 : 0;
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeRearms(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jint) (unsigned int) __atomic_load_n(&gRearms, __ATOMIC_RELAXED);
}

/* ---------------- 【P2-10】邮箱 / 看门 / jar 自证 ---------------- */

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeMailboxSend(
        JNIEnv* e, jclass c, jint cmd, jint arg) {
    int slot;
    (void) e;
    (void) c;
    if (!gReady) {
        return 0;
    }
    if (__atomic_load_n(&gMbCount, __ATOMIC_ACQUIRE) >= TB_MB_MAX) {
        return 0;
    }
    slot = __atomic_load_n(&gMbHead, __ATOMIC_RELAXED) % TB_MB_MAX;
    if (__atomic_load_n(&gMb[slot].state, __ATOMIC_ACQUIRE) != 0) {
        return 0;
    }
    gMb[slot].cmd = (int) cmd;
    gMb[slot].arg = (int) arg;
    __atomic_store_n(&gMb[slot].state, 1, __ATOMIC_RELEASE);
    __atomic_fetch_add(&gMbHead, 1, __ATOMIC_RELAXED);
    __atomic_fetch_add(&gMbCount, 1, __ATOMIC_RELAXED);
    __atomic_fetch_add(&gMbSent, 1, __ATOMIC_RELAXED);
    return 1;
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeMailboxSent(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gMbSent, __ATOMIC_RELAXED);
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeMailboxDone(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gMbDone, __ATOMIC_RELAXED);
}

JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeWatchTicks(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jlong) (unsigned int) __atomic_load_n(&gWatchTicks, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeWatchRearms(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jint) (unsigned int) __atomic_load_n(&gWatchRearms, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeWatchFails(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return (jint) (unsigned int) __atomic_load_n(&gWatchFails, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_com_terminalbane_agent_NativeBridge_nativeWatchStarted(JNIEnv* e, jclass c) {
    (void) e;
    (void) c;
    return gWatchStarted;
}

/* 【P2-10】native 直接读文件算 FNV-1a 64 指纹（jar 自证）：读不到返回负数。
 * Java 侧用同样算法算一遍并比对，确保 native 看到的字节 == Java 看到的字节。 */
JNIEXPORT jlong JNICALL Java_com_terminalbane_agent_NativeBridge_nativeFileHash(
        JNIEnv* e, jclass c, jbyteArray pathArr) {
    char path[512];
    jbyte* pb;
    int nl;
    int fd;
    unsigned char buf[1024];
    unsigned long long hash = 14695981039346656037ULL;
    long n;
    (void) c;
    if (e == 0 || pathArr == 0) {
        return -1;
    }
    nl = (*e)->GetArrayLength(e, pathArr);
    if (nl <= 0 || nl >= 511) {
        return -1;
    }
    pb = (*e)->GetByteArrayElements(e, pathArr, 0);
    if (pb == 0) {
        return -1;
    }
    tbCopy(path, pb, nl);
    path[nl] = 0;
    (*e)->ReleaseByteArrayElements(e, pathArr, pb, JNI_ABORT);
    /* openat(AT_FDCWD=-100, path, O_RDONLY=0, 0) */
    fd = (int) tbSys4(56, -100, (long) (unsigned long long) (unsigned long) path, 0, 0);
    if (fd < 0) {
        return -1;
    }
    while (1) {
        long i;
        n = tbSys4(63, (long) fd, (long) (unsigned long long) (unsigned long) buf, 1024, 0);
        if (n < 0) {
            tbSys4(57, (long) fd, 0, 0, 0);
            return -2;
        }
        if (n == 0) {
            break;
        }
        for (i = 0; i < n; i++) {
            hash ^= (unsigned long long) buf[i];
            hash *= 1099511628211ULL;
        }
    }
    tbSys4(57, (long) fd, 0, 0, 0);
    return (jlong) hash;
}
