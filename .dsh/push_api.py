#!/usr/bin/env python3
"""通过 GitHub Git Data REST API 推送（keep-alive 连接池 + 并发）。

背景：本机 github.com:443（Git 智能 HTTP / SSH）被阻断，只有 api.github.com 通。
用 REST API 逐对象传（blob -> tree -> commit -> ref），sha 与本地逐一对齐，
历史不被重写。缓存到 /tmp/push_api_cache.json，中断可续。
"""
import base64, json, os, subprocess, sys, threading, time
import http.client
import urllib.parse

REPO = "unusual68/terminalbane"
HOST = "api.github.com"
API = f"/repos/{REPO}"
CACHE = "/tmp/push_api_cache.json"
CWD = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORKERS = 2
LOCK = threading.Lock()


def token():
    line = open(os.path.expanduser("~/.git-credentials")).read().splitlines()[0]
    return urllib.parse.urlparse(line).password


class Pool:
    """每线程一条 keep-alive HTTPS 连接。"""

    def __init__(self):
        self.local = threading.local()

    def conn(self):
        c = getattr(self.local, "c", None)
        if c is None:
            c = http.client.HTTPSConnection(HOST, timeout=180)
            self.local.c = c
        return c

    def _once(self, method, path, body):
        # 每次新建短连接：keep-alive 会被中间设备静默丢弃，
        # 复用时请求会一直挂在 poll 上直到 180s 超时（实测卡死点）。
        c = http.client.HTTPSConnection(HOST, timeout=90)
        payload = json.dumps(body).encode() if body is not None else None
        headers = {
            "Authorization": f"token {TOKEN}",
            "Accept": "application/vnd.github+json",
            "Content-Type": "application/json",
            "User-Agent": "dsh-push-api",
            "Connection": "close",
        }
        try:
            c.request(method, API + path, body=payload, headers=headers)
            r = c.getresponse()
            return r.status, r.read()
        finally:
            try:
                c.close()
            except Exception:
                pass

    def call(self, method, path, body=None, retries=8):
        for attempt in range(retries):
            try:
                status, data = self._once(method, path, body)
            except Exception:
                if attempt == retries - 1:
                    raise
                time.sleep(1.5 * (attempt + 1))
                continue
            if 200 <= status < 300:
                return json.loads(data) if data else {}
            text = data.decode()[:600]
            # 次级限速也是 403，必须和权限失败区分开
            secondary = status == 403 and "secondary rate limit" in text
            if secondary or status in (429, 502, 503, 504):
                wait = min(60, 10 * (attempt + 1))
                print(f"  [backoff] {status} 等待 {wait}s 后重试 {path}", flush=True)
                time.sleep(wait)
                continue
            if status in (401, 403, 404, 422):
                raise SystemExit(f"[FAIL] {method} {path} -> {status}: {text}")
            raise SystemExit(f"[FAIL] {method} {path} -> {status}: {text}")
        raise SystemExit(f"[FAIL] {method} {path} 重试耗尽")


POOL = Pool()


def git(*args, binary=False, raw=False):
    """raw=True 时保留首尾空白/换行（commit 原文必须逐字节保真）。"""
    out = subprocess.run(["git", *args], cwd=CWD, capture_output=True)
    if out.returncode != 0:
        raise SystemExit(f"git {' '.join(args)} 失败: {out.stderr.decode()[:300]}")
    if binary:
        return out.stdout
    return out.stdout.decode() if raw else out.stdout.decode().strip()


def load_cache():
    if os.path.exists(CACHE):
        return json.load(open(CACHE))
    return {"blobs": {}, "trees": {}, "commits": {}}


def save_cache(c):
    with LOCK:
        tmp = CACHE + ".tmp"
        json.dump(c, open(tmp, "w"))
        os.replace(tmp, CACHE)


def push_blob(obj, cache):
    with LOCK:
        if obj in cache["blobs"]:
            return obj
    raw = git("cat-file", "blob", obj, binary=True)
    content = base64.b64encode(raw).decode()
    res = POOL.call("POST", "/git/blobs", {"content": content, "encoding": "base64"})
    if res["sha"] != obj:
        raise SystemExit(f"[FAIL] blob sha 不符 本地={obj} 远端={res['sha']}")
    with LOCK:
        cache["blobs"][obj] = obj
    save_cache(cache)
    return obj


def parse_tree(raw):
    entries, i = [], 0
    while i < len(raw):
        j = raw.index(b" ", i)
        k = raw.index(b"\0", j)
        mode = raw[i:j].decode().zfill(6)
        name = raw[j + 1:k].decode("utf-8", "surrogateescape")
        sha = raw[k + 1:k + 21].hex()
        i = k + 21
        typ = "tree" if mode == "040000" else "blob"
        entries.append((mode, name, sha, typ))
    return entries


_TREES = None


def all_trees():
    """返回**子级在前的后序** tree 列表。

    顺序很重要：GitHub 建 tree 时会递归解析其引用的子树，
    若先交父树（子树还没建），整张图要在一次请求里展开 —— 直接 422 超时。
    子级先建好后，每棵父树只需要一层引用，稳定通过。
    """
    global _TREES
    if _TREES is not None:
        return _TREES
    seen, order = set(), []

    def visit(t):
        # 真正的后序：先把子树全部建好，再建自己。
        # （之前把 append 放在压栈处，等于前序 —— 父树先建，引用未建子树，
        #  GitHub 存下悬挂引用的树，随后 404，整条提交图不可解析。）
        if t in seen:
            return
        seen.add(t)
        for mode, _name, sha, typ in parse_tree(git("cat-file", "tree", t, binary=True)):
            if typ == "tree":
                visit(sha)
        order.append(t)

    for c in git("rev-list", "origin/main..HEAD").split():
        visit(git("rev-parse", f"{c}^{{tree}}"))
    _TREES = order
    return order


def push_tree(tree_sha, cache):
    """子树的 blob 已全部上传后才调用（main 里先跑完 parallel_blobs）。"""
    with LOCK:
        if tree_sha in cache["trees"]:
            return tree_sha
    entries = []
    for mode, name, sha, typ in parse_tree(git("cat-file", "tree", tree_sha, binary=True)):
        if typ == "tree":
            sha = push_tree(sha, cache)
        entries.append({"path": name, "mode": mode, "type": typ, "sha": sha})
    res = POOL.call("POST", "/git/trees", {"tree": entries})
    if res["sha"] != tree_sha:
        raise SystemExit(f"[FAIL] tree sha 不符 本地={tree_sha} 远端={res['sha']}")
    with LOCK:
        cache["trees"][tree_sha] = res["sha"]
    save_cache(cache)
    return tree_sha


def iso(when):
    ts, _, tz = when.partition(" ")
    sign, hh, mm = tz[0], int(tz[1:3]), int(tz[3:5])
    total = int(ts) + (hh * 3600 + mm * 60) * (1 if sign == "+" else -1)
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(total))


BASE = set()


def push_commit(commit_sha, cache):
    """递归建提交；origin/main 已存在的提交直接返回其 sha（不重建其历史树）。"""
    if commit_sha in BASE:
        return commit_sha
    with LOCK:
        if commit_sha in cache["commits"]:
            return commit_sha
    raw = git("cat-file", "commit", commit_sha, raw=True)
    head, _, message = raw.partition("\n\n")
    meta, parents = {}, []
    for line in head.splitlines():
        key, _, val = line.partition(" ")
        if key == "parent":
            parents.append(val)
        else:
            meta[key] = val

    def ident(k):
        name, _, rest = meta[k].partition(" <")
        email, _, when = rest.partition("> ")
        return {"name": name, "email": email, "date": iso(when)}

    tree = push_tree(meta["tree"], cache)
    new_parents = [push_commit(p, cache) for p in parents]
    res = POOL.call("POST", "/git/commits", {
        # message 必须原样传（含结尾换行），任何 trim 都会改变对象 bytes 从而导致 sha 不一致
        "message": message,
        "tree": tree,
        "author": ident("author"),
        "committer": ident("committer"),
        "parents": new_parents,
    })
    if res["sha"] != commit_sha:
        # 真正决定 sha 的是「原文生日」，这里把差异打印出来，便于判断是谁改了内容
        rt = res["tree"]["sha"] if isinstance(res.get("tree"), dict) else res.get("tree")
        detail = (f"tree 本地={tree} 远端={rt} | parents 本地={new_parents} "
                  f"远端={[p['sha'] for p in res.get('parents', [])]}")
        raise SystemExit(f"[FAIL] commit sha 不符 本地={commit_sha} 远端={res['sha']}\n       {detail}")
    with LOCK:
        cache["commits"][commit_sha] = commit_sha
    save_cache(cache)
    return commit_sha


def parallel_blobs(cache):
    todo, seen = [], set()
    for t in all_trees():
        for mode, _n, sha, typ in parse_tree(git("cat-file", "tree", t, binary=True)):
            if typ == "blob" and sha not in cache["blobs"] and sha not in seen:
                seen.add(sha)
                todo.append(sha)
    if not todo:
        print("blob 全部已在远端", flush=True)
        return
    print(f"并发上传 {len(todo)} 个 blob（{WORKERS} 线程）", flush=True)
    errs, done = [], [0]

    def work(chunk):
        for b in chunk:
            try:
                push_blob(b, cache)
                time.sleep(0.25)
                with LOCK:
                    done[0] += 1
                    if done[0] % 50 == 0:
                        print(f"  blob {done[0]}/{len(todo)}", flush=True)
            except BaseException as e:
                errs.append(e)

    chunks = [todo[i::WORKERS] for i in range(WORKERS)]
    threads = [threading.Thread(target=work, args=(c,)) for c in chunks]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    if errs:
        raise errs[0]
    print(f"  blob 完成 {done[0]}/{len(todo)}", flush=True)


def main():
    global TOKEN
    TOKEN = token()
    commits = git("rev-list", "--reverse", "--topo-order", "origin/main..HEAD").split()
    BASE.update(git("rev-list", "origin/main").split())
    head = git("rev-parse", "HEAD")
    if not commits:
        print("没有待推提交")
        return
    print(f"待推 {len(commits)} 个提交，HEAD={head}", flush=True)
    cache = load_cache()
    print("缓存已有 blob=%d trees=%d commits=%d" % (
        len(cache["blobs"]), len(cache["trees"]), len(cache["commits"]), ), flush=True)
    parallel_blobs(cache)
    for sha in all_trees():
        push_tree(sha, cache)
    print(f"tree 全部完成（{len(cache['trees'])}）", flush=True)
    for idx, c in enumerate(commits, 1):
        subj = git("log", "-1", "--format=%s", c)[:50]
        print(f"[{idx}/{len(commits)}] {c[:9]} {subj}", flush=True)
        push_commit(c, cache)
    print(f"[OK] 全部提交对象已生成，HEAD={head}", flush=True)
    json.dump({"head": head}, open("/tmp/push_head.json", "w"))


if __name__ == "__main__":
    main()
