#!/usr/bin/env python3
"""Full-tree audit with CORRECT scoping (previous inline version reported inflated numbers).

Fixes applied here (each was a real defect of the earlier scanner):
  - pattern J (client API in mod code) is scoped to 源码/mod_src/com/terminalbane/core only,
    otherwise agent files that legitimately mention client class names inflate the count.
  - pattern F (boxed / String ==) excludes the null comparisons, which are correct code.
  - pattern C verifies an actual close() (try-with-resources or finally) instead of just
    counting ZipFile constructions.
Exit code is non-zero only for the categories that are always defects.
"""
import collections
import glob
import os
import re
import sys

AGENT = sorted(glob.glob('源码/agent/**/*.java', recursive=True))
MOD = sorted(glob.glob('源码/mod_src/**/*.java', recursive=True))
CORE = sorted(glob.glob('源码/mod_src/com/terminalbane/core/**/*.java', recursive=True))
ALL = AGENT + MOD

def lines(path):
    try:
        return open(path, encoding='utf-8').read().split('\n')
    except OSError:
        return []

def scan(files, pattern, skip_comments=True):
    hits = []
    for f in files:
        for i, ln in enumerate(lines(f), 1):
            t = ln.strip()
            if skip_comments and (t.startswith('//') or t.startswith('*')):
                continue
            if re.search(pattern, ln):
                hits.append((f, i, t[:100]))
    return hits

report = collections.OrderedDict()

# C: ZipFile without a close
leaks = []
for f in ALL:
    s = '\n'.join(lines(f))
    if 'new ZipFile(' in s or 'new java.util.zip.ZipFile(' in s:
        if not (re.search(r'try\s*\(\s*(?:java\.util\.zip\.)?ZipFile', s)
                or re.search(r'finally\s*\{[^}]*\.close\(\)', s, re.S)):
            leaks.append(f)
report['C. ZipFile without close (real defect)'] = leaks

# D: reflection usage (informational)
report['D. setAccessible(true) (informational)'] = [f'{os.path.basename(a)}:{b}' for a, b, _ in scan(ALL, r'setAccessible\(true\)')]

# F: boxed / String == excluding null checks
f_hits = []
for f in ALL:
    for i, ln in enumerate(lines(f), 1):
        t = ln.strip()
        if t.startswith('//') or t.startswith('*'):
            continue
        if '== null' in ln or '!= null' in ln:
            continue
        if re.search(r'\b(String|Integer|Long|Boolean|Double|Float)\b[^;]*[^=!<>]==(?!=)', ln):
            f_hits.append(f'{os.path.basename(f)}:{i}')
report['F. boxed/String == (null checks excluded)'] = f_hits

# G: empty catch (informational)
report['G. empty catch blocks'] = [f'{os.path.basename(a)}:{b}' for a, b, _ in scan(ALL, r'catch\s*\([^)]*\)\s*\{\s*\}')]

# H: cancellable without cancel in the same file
h_hits = []
for f in MOD:
    s = '\n'.join(lines(f))
    if re.search(r'cancellable\s*=\s*true', s) and not re.search(r'\.cancel\(\)|setReturnValue\(', s):
        h_hits.append(os.path.basename(f))
report['H. cancellable but never cancels (dead injection)'] = h_hits

# J: client-only API inside mod core (would be wrong on a dedicated server)
j_hits = [f'{os.path.basename(a)}:{b}: {c}' for a, b, c in scan(CORE, r'net\.minecraft\.client\.')]
report['J. client API inside mod core (informational)'] = j_hits

hard = 0
for name, hits in report.items():
    print(f'### {name} => {len(hits)}')
    for h in hits[:6]:
        print('   ', h)
    if 'real defect' in name or 'dead injection' in name:
        hard += len(hits)
print()
print(f'== audit-tree: hard findings = {hard} ==')
sys.exit(1 if hard else 0)
