"""SDUI 非 v2 主代码的引用图分析，用于旧路径清理审计。

目的：把 §7「待清除模块清单」从粗估变成经引用图验证的可执行清单。

判定规则（从"假设全删"向下收敛到最大可删集）：
  f 可删 <=> f 的所有引用者也都可删         （引用者留在主代码就编译不过）
        且 f 没有实现"删除集外的工程内契约" （否则该契约会失去实现）
        且 f 不是接线 / 配置根             （否则被它注册的东西会静默消失）
保留方 -> 候选池的类型依赖 = 清理前必须逐条处理的改造点。

当前目标架构的 orchestration、device 与 v2 包都是保留核心；controller/debug 仍作为
迁移边界单独投影，确认其前端/验收脚本消费者后再裁剪。不要把 orchestration 加回待删池，
否则新的业务域模型会被误报成旧路径候选。

接线根的必要性（2026-09-18 修正）：
  `WebSocketConfig` 被 `@Configuration` 装配后自身零显式引用者，但它**注册了 `/ws/sdui/v2`**。
  只按前两条判定会把它归入 A 类，照着删就会把 v2 接入端点点掉——而且编译、测试都不会报错。
  框架回调（`WebSocketConfigurer` 等）与 `@Configuration` 类必须当作根：它们的作用是"把别人接上"，
  删除它们的后果不体现在引用图上。
  同理，`@Scheduled` / `@EventListener` 等框架方法回调也使其宿主类成为根。
"""
import os
import re
import json
from collections import defaultdict, deque

MAIN = 'src/main/java'
TEST = 'src/test/java'
BASE = 'com.zwbd.agentnexus'
# 关键：这里必须允许通配导入末尾的 '*'，否则 `import ...service.*;` 会被整条漏掉
IMPORT_RE = re.compile(r'^\s*import\s+(?:static\s+)?([\w\.]+(?:\.\*)?)\s*;', re.M)
PKG_RE = re.compile(r'^\s*package\s+([\w\.]+)\s*;', re.M)
DECL_RE = re.compile(r'\b(?:implements|extends)\s+([^\{;]+)')

# 接线/配置根：由框架在启动期回调，用于"把别人接上"。删除后果不体现在引用图上。
CONFIG_ANNOTATION = '@Configuration'
FRAMEWORK_CALLBACKS = {
    'WebSocketConfigurer', 'WebMvcConfigurer', 'WebMvcRegistrations',
    'SchedulingConfigurer', 'WebServerFactoryCustomizer', 'ServletContextInitializer',
    'ApplicationContextInitializer', 'ApplicationListener', 'CommandLineRunner',
    'ApplicationRunner', 'BeanPostProcessor', 'BeanFactoryPostProcessor', 'Filter',
}
FRAMEWORK_METHOD_CALLBACKS = {
    '@Scheduled', '@EventListener', '@JmsListener', '@KafkaListener',
    '@RabbitListener', '@PostConstruct', '@PreDestroy',
}


def scan(root):
    fqcn_to_path, pkg_members = {}, defaultdict(dict)
    for dirpath, _, names in os.walk(root):
        for n in sorted(names):
            if not n.endswith('.java'):
                continue
            p = os.path.join(dirpath, n)
            rel = os.path.relpath(p, root).replace('\\', '/')
            fqcn = rel[:-5].replace('/', '.')
            fqcn_to_path[fqcn] = p
            pkg_members[fqcn.rsplit('.', 1)[0]][n[:-5]] = fqcn
    return fqcn_to_path, pkg_members


main_path, main_pkgs = scan(MAIN)
test_path, test_pkgs = scan(TEST)
all_path = dict(main_path, **{k: v for k, v in test_path.items() if k not in main_path})

# 工程内简单名 -> fqcn（跨包同名取先出现者，够用于契约识别）
simple_to_fqcn = {}
for fq in all_path:
    simple_to_fqcn.setdefault(fq.rsplit('.', 1)[1], fq)


def parse(root, pkgs, path_map):
    info = {}
    for fqcn, path in path_map.items():
        with open(path, 'r', encoding='utf-8', errors='ignore') as fh:
            text = fh.read()
        m = PKG_RE.search(text)
        pkg = m.group(1) if m else ''
        imports, wildcards = set(), set()
        for im in IMPORT_RE.finditer(text):
            imp = im.group(1)
            if imp.endswith('.*'):
                wildcards.add(imp[:-2])
            else:
                imports.add(imp)
        body = IMPORT_RE.sub('', PKG_RE.sub('', text))
        body = re.sub(r'/\*.*?\*/', ' ', body, flags=re.S)
        body = re.sub(r'//[^\n]*', ' ', body)
        idents = set(re.findall(r'\b[A-Z][A-Za-z0-9_]*\b', body))
        info[fqcn] = {'path': path, 'pkg': pkg, 'imports': imports,
                      'wildcards': wildcards, 'idents': idents, 'body': body}
    return info


info = parse(MAIN, main_pkgs, main_path)
pkg_index = defaultdict(dict)
for fq in main_path:
    pkg_index[fq.rsplit('.', 1)[0]][fq.rsplit('.', 1)[1]] = fq


def refs_of(fqcn):
    i = info[fqcn]
    out = {imp for imp in i['imports'] if imp.startswith(BASE)}
    for wp in i['wildcards']:
        if wp.startswith(BASE):
            out |= {t for s, t in pkg_index.get(wp, {}).items() if s in i['idents']}
    out |= {t for s, t in pkg_index.get(i['pkg'], {}).items()
            if t != fqcn and s in i['idents']}
    out.discard(fqcn)
    return {t for t in out if t in all_path}


def supertypes(fqcn):
    """类声明里 implements/extends 的工程内类型（外层类名）。"""
    out = set()
    for m in DECL_RE.finditer(info[fqcn]['body']):
        for part in re.split(r'[,\s]+', m.group(1).strip()):
            part = re.sub(r'<.*', '', part).strip()
            outer = part.split('.')[0]
            if outer in simple_to_fqcn:
                out.add(simple_to_fqcn[outer])
    return out


def extern_supertypes(fqcn):
    """类声明里 implements/extends 的**工程外**类型名（如 Spring 的 WebSocketConfigurer）。"""
    out = set()
    for m in DECL_RE.finditer(info[fqcn]['body']):
        for part in re.split(r'[,\s]+', m.group(1).strip()):
            part = re.sub(r'<.*', '', part).strip()
            outer = part.split('.')[0]
            if outer and outer not in simple_to_fqcn:
                out.add(outer)
    return out


def is_wiring_root(fqcn):
    """接线 / 配置根：删除后果不体现在引用图上，不可作为可删候选。"""
    if CONFIG_ANNOTATION in info[fqcn]['body']:
        return True
    if any(annotation in info[fqcn]['body'] for annotation in FRAMEWORK_METHOD_CALLBACKS):
        return True
    return bool(extern_supertypes(fqcn) & FRAMEWORK_CALLBACKS)


refs = {f: refs_of(f) for f in info}
rev = defaultdict(set)
for f, ts in refs.items():
    for t in ts:
        rev[t].add(f)

SDUI = BASE + '.sdui'
V2 = SDUI + '.v2'
non_v2 = {f for f in main_path if f.startswith(SDUI + '.')
          and not (f == V2 or f.startswith(V2 + '.'))}
v2 = {f for f in main_path if f == V2 or f.startswith(V2 + '.')}
outside = {f for f in main_path if not f.startswith(SDUI + '.')}

KEEP_PKG = (V2, SDUI + '.ui', SDUI + '.artifact',
            SDUI + '.repo', SDUI + '.model', SDUI + '.dto',
            SDUI + '.controller', SDUI + '.debug', SDUI + '.resources',
            SDUI + '.orchestration', SDUI + '.capability',
            SDUI + '.device')


def in_keep(f):
    return any(f == p or f.startswith(p + '.') for p in KEEP_PKG)


# 接线 / 配置根：不参与可删判定，但要作为改造点报告（删前需先裁剪其注册行）
WIRING = {f for f in non_v2 if not in_keep(f) and is_wiring_root(f)}


def kind(f):
    if f in WIRING:
        return 'wire'
    if any(f == p or f.startswith(p + '.') for p in
           (V2, SDUI + '.ui', SDUI + '.artifact',
            SDUI + '.repo', SDUI + '.model', SDUI + '.dto', SDUI + '.resources')):
        return 'ui'
    if f.startswith(SDUI + '.controller'):
        return 'ctrl'
    if f.startswith(SDUI + '.debug'):
        return 'dbg'
    return 'pool'


KEEP = {f for f in main_path if in_keep(f) or f in outside} | WIRING
POOL = {f for f in non_v2 if not in_keep(f) and f not in WIRING}
sup_cache = {f: supertypes(f) for f in non_v2}


def converge(pool, keep, removed=frozenset()):
    """从"假设全删"向下收敛到最大可删集。

    两条必备约束：
      1. 引用者必须也在删除集内（否则留下编译不过的调用方）；
      2. 不能实现删除集之外的工程内契约（否则契约失去实现）——
         Spring 按类型注入的实现类天然零显式引用者，只靠"零引用"会误杀。

    ``removed`` 表达"这些类已经先被裁掉"，用于逐个推演：判断裁掉某个控制层类
    究竟能释放多少个待删类。少了它会把"引用者已删"的类仍判为受阻，
    并高估控制层的阻塞量。
    """
    del_set = set(pool)
    while True:
        drop = {f for f in del_set
                if ({b for b in rev[f] if b not in removed} - del_set)
                or any(s not in del_set and s not in removed for s in sup_cache[f])}
        if not drop:
            return del_set
        del_set -= drop


DEL = converge(POOL, KEEP)

print('=== 规模 ===')
print(f'  非 v2 主代码: {len(non_v2)}   v2: {len(v2)}   '
      f'保留包: {len({f for f in KEEP & non_v2 if f not in WIRING})}   sdui 外: {len(outside)}')
print(f'  接线根: {len(WIRING)}   候选池: {len(POOL)}')
print(f'  ★ A 类 可整文件删: {len(DEL)}')
print(f'  ★ C 类 留池不可删: {len(POOL - DEL)}')

by_pkg = defaultdict(list)
for t in DEL:
    by_pkg[t.rsplit('.', 1)[0].replace(SDUI + '.', '')].append(t.rsplit('.', 1)[1])
print(f'\n=== 硬边界：v2 直接引用的非 v2 类 ===')
hb = defaultdict(set)
for f in v2:
    for t in refs[f]:
        if t in non_v2:
            hb[t].add(f)
for t, users in sorted(hb.items()):
    print(f'  {t.replace(SDUI + ".", ""):44s} <- '
          + ', '.join(u.rsplit('.', 1)[1] for u in sorted(users)))
print(f'  共 {len(hb)} 个，清理前必须保留')
out_ref = {t for f in outside for t in refs[f] if t in non_v2}
print(f'\n=== sdui 之外的主代码引用的 sdui 非 v2 类: {len(out_ref)} ===')
for t in sorted(out_ref):
    print(f'  {t.replace(SDUI + ".", "")}')

print(f'\n=== A 类：可整文件删除（{len(DEL)}）===')
for pkg in sorted(by_pkg):
    print(f'\n[{pkg or "(root)"}] {len(by_pkg[pkg])}')
    for n in sorted(by_pkg[pkg]):
        print(f'     {n}')

print(f'\n=== B 类：保留方 -> A 类的类型依赖（清理前改造点）===')
edges = defaultdict(set)
for f in sorted(KEEP | (POOL - DEL)):
    src = f if f in KEEP else f
    for t in refs[f]:
        if t in DEL:
            edges[src].add(t)
for f in sorted(edges):
    tag = 'v2 ' if f in v2 else ('out' if f in outside else 'pkg')
    print(f'  [{tag}] {f.replace(SDUI + ".", ""):52s} -> '
          + ', '.join(sorted(t.rsplit(".", 1)[1] for t in edges[f])))
used = {t for ts in edges.values() for t in ts}
print(f'  小计 {len(edges)} 个保留方指向 {len(used)} 个待删类')

print(f'\n=== C 类：需先改造引用方才能删（{len(POOL - DEL)}）===')
for f in sorted(POOL - DEL):
    by_kind = defaultdict(list)
    for b in sorted(rev[f]):
        by_kind[kind(b)].append(b.replace(SDUI + '.', ''))
    if not by_kind:
        desc = '(零引用者：Spring 装配点)'
    else:
        desc = '  '.join(f'{k}:{len(v)}' for k, v in sorted(by_kind.items()))
    flags = ' '.join(k for k in by_kind)
    print(f'  {f.replace(SDUI + ".", ""):48s} [{flags:9s}] {desc[:60]}')

# 受影响测试
test_refs = {}
for t in test_path:
    with open(test_path[t], 'r', encoding='utf-8', errors='ignore') as fh:
        text = fh.read()
    hits = {m for m in re.findall(r'import\s+(?:static\s+)?([\w\.]+)', text)
            if m in DEL}
    if hits:
        test_refs[t] = hits
print(f'\n=== 释放容量：裁掉某个控制层类能释放多少待删类（改造顺序依据）===')
print('  口径：把该类视为已删除后重跑收敛，看 A 类增量。')
print('  "引用 N 个"只是它碰到多少滞留类，不等于能释放——那些类可能另有保留方引用。')
stuck = POOL - DEL
rows = []
# 候选是"引用了滞留类的控制层 / 调试层 / 接线类"。它们自身多在保留包内（不参与候选池），
# 所以要从反向图收集，而不是从 POOL 取。
candidates = {b for t in stuck for b in rev[t] if kind(b) in ('ctrl', 'dbg', 'wire')}
for b in sorted(candidates):
    after = converge(POOL, KEEP, removed={b})
    gained = len(after) - len(DEL)
    touched = len([t for t in refs[b] if t in stuck])
    rows.append((gained, touched, b))
rows.sort(key=lambda r: (-r[0], -r[1]))
for gained, touched, b in rows:
    note = f'释放 {gained:2d} 个' if gained else '释放  0 个（它引用的滞留类另有保留方引用）'
    print(f'  [{kind(b)}] {b.replace(SDUI + ".", ""):42s} {note}   引用滞留类 {touched} 个')

if WIRING:
    print(f'\n=== 接线 / 配置根（不可整文件删，只能裁剪其注册行）（{len(WIRING)}）===')
    for f in sorted(WIRING):
        why = CONFIG_ANNOTATION if CONFIG_ANNOTATION in info[f]['body'] else \
            '/'.join(sorted(extern_supertypes(f) & FRAMEWORK_CALLBACKS))
        blocked = sorted(t.rsplit('.', 1)[1] for t in refs[f] if t in POOL)
        print(f'  {f.replace(SDUI + ".", ""):42s} 依据 {why:24s} '
              f'引用 {len(blocked)} 个池内类: {", ".join(blocked)[:44]}')

print(f'\n=== 保留闭包：KEEP 沿类型引用可达的候选池类（不可删清单）===')
print('  为什么不用"直接引用者是不是 UI / 业务编排"来筛：那会漏掉被保留方**间接**依赖的类。')
print('  例：保留方经界面目录引用模板目录，再由模板目录引用事件元数据。')
print('  逐层闭包可以避免只看直接引用而误删间接依赖。')
print('  保留闭包 = 从 KEEP 出发沿 refs / supers 可达的池内类；它们出现在可删集里即为误判。')
print('  种子要排除"已知待裁剪层"：① 接线根（WebSocketConfig 只留 v2 端点注册，把它当种子会')
print('  把待删控制层的引用当成保留根，会将整条待清理链误判为保留）；')
print('  ② controller / debug 层（§7.2 已列为待裁，它们当前的引用是改造点而非保护）。')

CUT_LAYERS = {f for f in KEEP
              if f.startswith(SDUI + '.controller') or f.startswith(SDUI + '.debug')}


def keep_closure(seeds):
    seen, q = set(), deque(seeds)
    while q:
        f = q.popleft()
        for t in set(refs.get(f, ())) | sup_cache.get(f, set()):
            if t not in seen:
                seen.add(t)
                q.append(t)
    return seen


MUST_KEEP = keep_closure(KEEP - WIRING - CUT_LAYERS) & POOL
misjudged = MUST_KEEP & DEL
for t in sorted(MUST_KEEP):
    via = sorted({b for b in rev[t] if b in KEEP or (b in MUST_KEEP and b != t)})
    tag = '   ← 被判进可删集：误判' if t in DEL else ''
    print(f'  {t.replace(SDUI + ".", ""):48s} <- '
          + ', '.join(b.replace(SDUI + '.', '') for b in via)[:50] + tag)
print(f'  共 {len(MUST_KEEP)} 个；落在可删集里的误判 {len(misjudged)}'
      + (f' -> {", ".join(sorted(misjudged))}' if misjudged else ''))

print(f'\n=== 受影响测试文件：{len(test_refs)} ===')
for t in sorted(test_refs):
    print(f'  {t.replace(BASE + ".", ""):56s} -> '
          + ', '.join(sorted(h.rsplit(".", 1)[1] for h in test_refs[t]))[:56])

# ---- 推演：控制层裁剪完成后的可删集 ----
KEEP2 = {f for f in KEEP if kind(f) not in ('ctrl', 'dbg')}
POOL2 = non_v2 - KEEP2
DEL2 = converge(POOL2, KEEP2)
print(f'\n=== 推演：控制层（controller / debug）裁剪完成后 ===')
print(f'  可整文件删: {len(DEL2)}（当前 {len(DEL)}，增加 {len(DEL2) - len(DEL)}）')
print('  注意：推演把 controller / debug 整体视为已移除，实际应逐个改写到当前 v2 服务，而非整体删除；')
print('        端点是否仍被前端调用由 scripts/sdui-front-paths.py 判定（引用图判断不了）。')
extra = sorted(DEL2 - DEL)
by_pkg2 = defaultdict(list)
for t in extra:
    by_pkg2[t.rsplit('.', 1)[0].replace(SDUI + '.', '')].append(t.rsplit('.', 1)[1])
for pkg in sorted(by_pkg2):
    print(f'\n[{pkg or "(root)"}] {len(by_pkg2[pkg])}')
    for n in sorted(by_pkg2[pkg]):
        print(f'     {n}')
still = sorted(POOL2 - DEL2)


def protectors_of(t):
    """把 t 拖住的**保留层入口**：从 t 沿反引用上溯（限定在候选池内），收口到 KEEP2 成员。

    t 常常不是被保留方**直接**引用，而是陷在非 v2 代码内部循环里——循环本身不是保护，
    真正需要逐条处理的是那个把循环挂到保留层上的入口。返回空集表示它已无保留层引用者
    （纯内部循环或已彻底孤立），这类随循环一起消失，不需要单独改造。
    """
    seen, q, roots = {t}, deque([t]), set()
    while q:
        f = q.popleft()
        for b in rev[f]:
            if b in KEEP2:
                roots.add(b)
            elif b in POOL2 and b not in seen:
                seen.add(b)
                q.append(b)
    return sorted(roots)


by_root, orphans = defaultdict(set), []
for f in still:
    roots = protectors_of(f)
    if roots:
        for r in roots:
            by_root[r].add(f)
    else:
        orphans.append(f)

print(f'\n  推演后仍留在池中: {len(still)}')
print('  它们不是"被 UI / v2 引用"——多数陷在非 v2 代码内部循环里。下方给出把每一类')
print('  拖住的**保留层入口**，这是逐项改造时需处理的阻塞源（按拖住的类数排序）：')
for r in sorted(by_root, key=lambda x: (-len(by_root[x]), x)):
    names = sorted(t.replace(SDUI + '.', '') for t in by_root[r])
    more = '' if len(names) <= 5 else f' … 另 {len(names) - 5} 个'
    print(f'    ← {r.replace(SDUI + ".", ""):38s} 拖住 {len(names):2d} 个：'
          + ', '.join(names[:5]) + more)
if orphans:
    print(f'    （无保留层入口，随循环一起消失）{len(orphans)} 个：'
          + ', '.join(f.replace(SDUI + '.', '') for f in orphans[:5])
          + ('' if len(orphans) <= 5 else f' … 另 {len(orphans) - 5} 个'))

with open('target/refgraph.json', 'w', encoding='utf-8') as fh:
    json.dump({'deletable': sorted(DEL),
               'keep_to_del': {k: sorted(v) for k, v in edges.items()},
               'undecided': sorted(POOL - DEL),
               'tests_to_fix': {k: sorted(v) for k, v in test_refs.items()}},
              fh, ensure_ascii=False, indent=1)
print('\n写出 target/refgraph.json')
