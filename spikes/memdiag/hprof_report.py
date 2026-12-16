#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Diagnostic only: summarise what an Android (or JVM) HPROF heap dump retains.

Prints per-heap totals, a class histogram of the app heap, live instance counts for classes that
matter to the fixture suite (activities, windows, Gecko sessions, databases, test cases, threads),
the objects and classes that retain the most memory (dominator tree), and the shortest strong path
from a GC root to every destroyed Activity. Standard library only.

Usage: hprof_report.py dump.hprof [--top N]
"""
import mmap
import struct
import sys
from collections import defaultdict, deque

TYPE_SIZE = {2: None, 4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
TYPE_NAME = {4: 'boolean', 5: 'char', 6: 'float', 7: 'double', 8: 'byte', 9: 'short', 10: 'int', 11: 'long'}
OBJ_HEADER = 8

INTERESTING = [
    'android.app.Activity', 'android.view.ViewRootImpl', 'android.view.View', 'android.app.Dialog',
    'android.widget.PopupWindow', 'org.mozilla.geckoview.GeckoSession', 'org.mozilla.geckoview.GeckoView',
    'org.mozilla.geckoview.GeckoRuntime', 'org.mozilla.geckoview.GeckoDisplay', 'android.webkit.WebView',
    'android.database.sqlite.SQLiteDatabase', 'android.database.sqlite.SQLiteConnectionPool',
    'android.database.CursorWindow', 'androidx.room.RoomDatabase', 'android.graphics.Bitmap',
    'android.graphics.Picture', 'android.graphics.RenderNode', 'android.view.Surface', 'android.media.ImageReader',
    'junit.framework.TestCase', 'junit.framework.TestSuite', 'java.lang.Thread', 'android.os.HandlerThread',
    'android.os.MessageQueue', 'android.os.Looper', 'android.os.Handler', 'android.os.Message',
    'android.content.BroadcastReceiver', 'android.app.LoadedApk$ReceiverDispatcher',
    'android.app.LoadedApk$ServiceDispatcher', 'android.content.ServiceConnection', 'android.app.Service',
    'java.util.concurrent.ThreadPoolExecutor', 'java.util.concurrent.FutureTask', 'kotlinx.coroutines.Job',
    'kotlinx.coroutines.JobSupport', 'android.animation.ValueAnimator', 'android.view.Choreographer$FrameCallback',
    'android.content.ContextWrapper', 'android.app.ContextImpl', 'android.content.res.Resources',
    'java.lang.Throwable', 'android.util.Log', 'java.io.FileDescriptor', 'java.io.FileInputStream',
    'java.io.FileOutputStream', 'java.io.RandomAccessFile', 'java.nio.channels.FileChannel',
]


class Heap:
    def __init__(self, path):
        f = open(path, 'rb')
        self.buf = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
        end = self.buf.find(b'\0')
        self.version = self.buf[:end].decode()
        self.idsize = struct.unpack_from('>I', self.buf, end + 1)[0]
        self.pos0 = end + 1 + 4 + 8
        self.idfmt = '>I' if self.idsize == 4 else '>Q'
        self.strings = {}
        self.class_name_id = {}  # class obj id -> name string id
        self.classes = {}  # class id -> dict(super, isize, fields=[(name, type)], statics=[(name, type, value)])
        self.objects = {}  # id -> (kind, offset, a, b, heap)  kind: 0 instance, 1 objarray, 2 primarray, 3 class
        self.roots = []  # (id, kind)
        self.heap_names = {}
        self.parse()

    def rid(self, off):
        return struct.unpack_from(self.idfmt, self.buf, off)[0]

    def parse(self):
        b, n, i = self.buf, len(self.buf), self.pos0
        while i + 9 <= n:
            tag = b[i]
            length = struct.unpack_from('>I', b, i + 5)[0]
            body = i + 9
            if tag == 0x01:
                sid = self.rid(body)
                self.strings[sid] = (body + self.idsize, length - self.idsize)
            elif tag == 0x02:
                cid = self.rid(body + 4)
                nid = self.rid(body + 8 + self.idsize)
                self.class_name_id[cid] = nid
            elif tag in (0x0C, 0x1C):
                self.parse_dump(body, body + length)
            i = body + length

    def string(self, sid):
        loc = self.strings.get(sid)
        if loc is None:
            return '?%x' % sid
        off, ln = loc
        return bytes(self.buf[off:off + ln]).decode('utf-8', 'replace')

    def class_name(self, cid):
        nid = self.class_name_id.get(cid)
        return self.string(nid).replace('/', '.') if nid is not None else '?class%x' % cid

    def parse_dump(self, i, end):
        b, ids = self.buf, self.idsize
        heap = 'default'
        rid = self.rid
        root_sizes = {0xFF: 0, 0x01: ids, 0x02: 8, 0x03: 8, 0x04: 4, 0x05: 0, 0x06: 4, 0x07: 0, 0x08: 8,
                      0x89: 0, 0x8A: 0, 0x8B: 0, 0x8C: 0, 0x8D: 0, 0x8E: 8, 0x90: 0}
        root_names = {0xFF: 'unknown', 0x01: 'jni-global', 0x02: 'jni-local', 0x03: 'java-frame', 0x04: 'native-stack',
                      0x05: 'sticky-class', 0x06: 'thread-block', 0x07: 'monitor', 0x08: 'thread',
                      0x89: 'interned-string', 0x8A: 'finalizing', 0x8B: 'debugger', 0x8C: 'reference-cleanup',
                      0x8D: 'vm-internal', 0x8E: 'jni-monitor'}
        objects = self.objects
        while i < end:
            t = b[i]
            i += 1
            if t in root_sizes:
                oid = rid(i)
                if t != 0x90:
                    self.roots.append((oid, root_names.get(t, hex(t))))
                i += ids + root_sizes[t]
            elif t == 0xFE:
                hid = struct.unpack_from('>I', b, i)[0]
                heap = self.string(rid(i + 4))
                self.heap_names[hid] = heap
                i += 4 + ids
            elif t == 0x20:
                cid = rid(i)
                sup = rid(i + 4 + ids)
                p = i + 4 + 7 * ids
                isize = struct.unpack_from('>I', b, p)[0]
                p += 4
                cp = struct.unpack_from('>H', b, p)[0]
                p += 2
                for _ in range(cp):
                    ty = b[p + 2]
                    p += 3 + (TYPE_SIZE[ty] or ids)
                ns = struct.unpack_from('>H', b, p)[0]
                p += 2
                statics = []
                for _ in range(ns):
                    name = rid(p)
                    ty = b[p + ids]
                    p += ids + 1
                    if ty == 2:
                        statics.append((name, rid(p)))
                    p += TYPE_SIZE[ty] or ids
                nf = struct.unpack_from('>H', b, p)[0]
                p += 2
                fields = []
                for _ in range(nf):
                    fields.append((rid(p), b[p + ids]))
                    p += ids + 1
                self.classes[cid] = {'super': sup, 'isize': isize, 'fields': fields, 'statics': statics}
                objects[cid] = (3, i, 0, 0, heap)
                i = p
            elif t == 0x21:
                oid = rid(i)
                cid = rid(i + 4 + ids)
                ln = struct.unpack_from('>I', b, i + 4 + 2 * ids)[0]
                data = i + 8 + 2 * ids
                objects[oid] = (0, data, cid, ln, heap)
                i = data + ln
            elif t == 0x22:
                oid = rid(i)
                cnt = struct.unpack_from('>I', b, i + 4 + ids)[0]
                acid = rid(i + 8 + ids)
                data = i + 8 + 2 * ids
                objects[oid] = (1, data, acid, cnt, heap)
                i = data + cnt * ids
            elif t == 0x23:
                oid = rid(i)
                cnt = struct.unpack_from('>I', b, i + 4 + ids)[0]
                ty = b[i + 8 + ids]
                objects[oid] = (2, i + 9 + ids, ty, cnt, heap)
                i += 9 + ids + cnt * TYPE_SIZE[ty]
            elif t == 0xC3:
                oid = rid(i)
                cnt = struct.unpack_from('>I', b, i + 4 + ids)[0]
                ty = b[i + 8 + ids]
                objects[oid] = (2, -1, ty, cnt, heap)
                i += 9 + ids
            else:
                raise ValueError('unknown heap dump sub-tag 0x%x at %d' % (t, i - 1))

    # Field layout, most-derived class first, as written in an INSTANCE DUMP.
    def layout(self, cid, _cache={}):
        if cid in _cache:
            return _cache[cid]
        out = []
        c = cid
        while c and c in self.classes:
            for name, ty in self.classes[c]['fields']:
                out.append((self.string(name), ty))
            c = self.classes[c]['super']
        _cache[cid] = out
        return out

    def supers(self, cid, _cache={}):
        if cid in _cache:
            return _cache[cid]
        names = []
        c = cid
        while c and c in self.classes:
            names.append(self.class_name(c))
            c = self.classes[c]['super']
        _cache[cid] = names
        return names

    def fields(self, oid):
        kind, off, cid, ln, _ = self.objects[oid]
        out = {}
        p = off
        for name, ty in self.layout(cid):
            if ty == 2:
                out.setdefault(name, ('ref', self.rid(p)))
                p += self.idsize
            else:
                sz = TYPE_SIZE[ty]
                raw = self.buf[p:p + sz]
                if ty == 4:
                    v = raw[0] != 0
                elif ty == 10:
                    v = struct.unpack('>i', raw)[0]
                elif ty == 11:
                    v = struct.unpack('>q', raw)[0]
                else:
                    v = bytes(raw)
                out.setdefault(name, (TYPE_NAME[ty], v))
                p += sz
        return out

    def refs(self, oid, weak_referent):
        """Strong outgoing references as (target, label)."""
        kind, off, a, ln, _ = self.objects[oid]
        if kind == 0:
            p = off
            skip = weak_referent.get(a)
            for name, ty in self.layout(a):
                if ty == 2:
                    t = self.rid(p)
                    if t and not (skip and name == 'referent'):
                        yield t, name
                    p += self.idsize
                else:
                    p += TYPE_SIZE[ty]
        elif kind == 1:
            for k in range(ln):
                t = self.rid(off + k * self.idsize)
                if t:
                    yield t, '[%d]' % k
        elif kind == 3:
            for name, v in self.classes[oid]['statics']:
                if v:
                    yield v, 'static ' + self.string(name)

    def shallow(self, oid):
        kind, off, a, ln, _ = self.objects[oid]
        if kind == 0:
            return OBJ_HEADER + ln
        if kind == 1:
            return 12 + ln * 4
        if kind == 2:
            return 12 + ln * TYPE_SIZE[a]
        return 64

    def type_name(self, oid):
        kind, off, a, ln, _ = self.objects[oid]
        if kind == 0:
            return self.class_name(a)
        if kind == 1:
            return self.class_name(a) or 'Object[]'
        if kind == 2:
            return TYPE_NAME[a] + '[]'
        return 'class ' + self.class_name(oid)

    def string_value(self, oid):
        try:
            f = self.fields(oid)
            val = f.get('value')
            if not val or val[1] not in self.objects:
                return None
            kind, off, ty, cnt, _ = self.objects[val[1]]
            if kind != 2 or off < 0:
                return None
            raw = bytes(self.buf[off:off + cnt * TYPE_SIZE[ty]])
            return raw.decode('utf-16-be' if ty == 5 else 'latin-1', 'replace')[:120]
        except Exception:
            return None


def fmt(n):
    return '%.1f MB' % (n / 1e6) if n >= 1e6 else '%.1f kB' % (n / 1e3)


def main():
    sys.stdout.reconfigure(line_buffering=True)
    path = sys.argv[1]
    top = int(sys.argv[sys.argv.index('--top') + 1]) if '--top' in sys.argv else 40
    h = Heap(path)
    print('== %s (%s, id size %d): %d objects, %d roots' % (path, h.version, h.idsize, len(h.objects), len(h.roots)))

    weak_classes = {}
    for cid in h.classes:
        sup = h.supers(cid)
        if 'java.lang.ref.Reference' in sup:
            weak_classes[cid] = True

    # Per heap totals.
    per_heap = defaultdict(lambda: [0, 0])
    for oid, (kind, off, a, ln, heap) in h.objects.items():
        per_heap[heap][0] += 1
        per_heap[heap][1] += h.shallow(oid)
    for heap, (cnt, size) in sorted(per_heap.items(), key=lambda kv: -kv[1][1]):
        print('heap %-8s %9d objects %s' % (heap, cnt, fmt(size)))
    app_heaps = {'app', 'default'}

    # Histogram of the app heap.
    hist = defaultdict(lambda: [0, 0])
    for oid, (kind, off, a, ln, heap) in h.objects.items():
        if heap in app_heaps:
            e = hist[h.type_name(oid)]
            e[0] += 1
            e[1] += h.shallow(oid)
    print('\n-- app heap histogram (shallow), top %d' % top)
    for name, (cnt, size) in sorted(hist.items(), key=lambda kv: -kv[1][1])[:top]:
        print('%10s %8d  %s' % (fmt(size), cnt, name))

    # Reachability (strong) and BFS parents from roots.
    index = {}
    order = []
    parent = {}
    q = deque()
    root_kind = {}
    for oid, kind in h.roots:
        if oid in h.objects and oid not in index:
            index[oid] = len(order)
            order.append(oid)
            parent[oid] = None
            root_kind[oid] = kind
            q.append(oid)
    # Classes are roots for their statics on Android (via class loaders); include all classes as roots.
    for cid in h.classes:
        if cid not in index:
            index[cid] = len(order)
            order.append(cid)
            parent[cid] = None
            root_kind[cid] = 'class'
            q.append(cid)
    succ = []
    while q:
        o = q.popleft()
        while len(succ) <= index[o]:
            succ.append(None)
        out = []
        for t, label in h.refs(o, weak_classes):
            if t not in h.objects:
                continue
            if t not in index:
                index[t] = len(order)
                order.append(t)
                parent[t] = (o, label)
                q.append(t)
            out.append(index[t])
        succ[index[o]] = out
    while len(succ) < len(order):
        succ.append([])
    unreachable = len(h.objects) - len(order)
    print('\nstrongly reachable objects: %d (unreachable or weakly reachable: %d)' % (len(order), unreachable))

    def path(oid, limit=40):
        steps = []
        cur = oid
        while cur is not None and len(steps) < limit:
            p = parent.get(cur)
            if p is None:
                steps.append('ROOT(%s) %s' % (root_kind.get(cur, '?'), h.type_name(cur)))
                break
            steps.append('%s <-%s- ' % (h.type_name(cur), p[1]))
            cur = p[0]
        return '\n      '.join(reversed(steps))

    # Instance counts for the classes that matter, live (strongly reachable) only.
    counts = defaultdict(lambda: [0, 0])
    activities = []
    by_class_live = defaultdict(int)
    interesting = set(INTERESTING)
    hits = {}
    for oid in order:
        kind, off, a, ln, heap = h.objects[oid]
        if kind != 0:
            continue
        hit = hits.get(a)
        if hit is None:
            sups = h.supers(a)
            hit = hits[a] = (sups[0], [n for n in sups if n in interesting])
        by_class_live[hit[0]] += 1
        for name in hit[1]:
            counts[name][0] += 1
        if 'android.app.Activity' in hit[1]:
            activities.append(oid)
    print('\n-- live instances of key classes (incl. subclasses)')
    for name in INTERESTING:
        if counts[name][0]:
            print('%8d  %s' % (counts[name][0], name))

    print('\n-- live app classes (org.lemma.*, junit.*, android.test.*) by instance count, top %d' % top)
    mine = [(c, n) for c, n in by_class_live.items() if c.startswith(('org.lemma.', 'junit.', 'android.test.'))]
    for c, n in sorted(mine, key=lambda kv: -kv[1])[:top]:
        print('%8d  %s' % (n, c))

    print('\n-- activities (%d live)' % len(activities))
    for oid in activities:
        f = h.fields(oid)
        destroyed = f.get('mDestroyed', (None, None))[1]
        finished = f.get('mFinished', (None, None))[1]
        print('  %s @%x destroyed=%s finished=%s' % (h.type_name(oid), oid, destroyed, finished))
    destroyed = [o for o in activities if h.fields(o).get('mDestroyed', (0, False))[1]]

    # Closed sessions that stay reachable mean Gecko pins them natively; open ones mean an owner never closed them.
    sessions = defaultdict(int)
    for oid in order:
        kind, off, a, ln, heap = h.objects[oid]
        if kind == 0 and h.class_name(a) == 'org.mozilla.geckoview.GeckoSession':
            f = h.fields(oid)
            window = f.get('mWindow', ('ref', 0))[1]
            prompt = f.get('mPromptDelegate', ('ref', 0))[1]
            sessions[('open' if window else 'closed', h.type_name(prompt) if prompt in h.objects else '-')] += 1
    print('\n-- GeckoSession state (window, prompt delegate)')
    for (state, prompt), c in sorted(sessions.items(), key=lambda kv: -kv[1]):
        print('%6d  %-6s %s' % (c, state, prompt))

    # Dominator tree (Cooper, Harvey, Kennedy) over the reachable graph with a virtual root.
    n = len(order) + 1
    VROOT = n - 1
    preds = [[] for _ in range(n)]
    for v, outs in enumerate(succ):
        for w in outs:
            preds[w].append(v)
    for oid in order:
        if parent[oid] is None:
            preds[index[oid]].append(VROOT)
    # Reverse postorder by iterative DFS from VROOT.
    root_children = [index[o] for o in order if parent[o] is None]
    post = [0] * n
    visited = bytearray(n)
    counter = 0
    stack = [(VROOT, iter(root_children))]
    visited[VROOT] = 1
    while stack:
        v, it = stack[-1]
        advanced = False
        for w in it:
            if not visited[w]:  # noqa
                visited[w] = 1
                stack.append((w, iter(succ[w])))
                advanced = True
                break
        if not advanced:
            stack.pop()
            post[v] = counter
            counter += 1
    rpo = sorted(range(n), key=lambda v: -post[v])
    idom = [-1] * n
    idom[VROOT] = VROOT

    def intersect(b1, b2):
        while b1 != b2:
            while post[b1] < post[b2]:
                b1 = idom[b1]
            while post[b2] < post[b1]:
                b2 = idom[b2]
        return b1

    print('dominators: %d nodes' % n, flush=True)
    changed = True
    rounds = 0
    while changed and rounds < 12:
        changed = False
        rounds += 1
        for v in rpo:
            if v == VROOT:
                continue
            new = -1
            for p in preds[v]:
                if idom[p] != -1:
                    new = p if new == -1 else intersect(p, new)
            if new != -1 and idom[v] != new:
                idom[v] = new
                changed = True
    retained = [0] * n
    for v in range(n - 1):
        retained[v] = h.shallow(order[v])
    for v in sorted(range(n - 1), key=lambda v: post[v]):
        d = idom[v]
        if d >= 0 and d != v:
            retained[d] += retained[v]
    print('\n-- dominator tree: %d rounds, total retained %s' % (rounds, fmt(retained[VROOT])))

    print('\n-- top %d objects by retained size (app heap)' % top)
    cand = sorted((v for v in range(n - 1) if h.objects[order[v]][4] in app_heaps),
                  key=lambda v: -retained[v])
    shown = 0
    for v in cand:
        if retained[v] < 200_000 or shown >= top:
            break
        oid = order[v]
        extra = ''
        tn = h.type_name(oid)
        if tn == 'java.lang.String':
            extra = ' %r' % h.string_value(oid)
        print('%10s  %s @%x%s' % (fmt(retained[v]), tn, oid, extra))
        print('      ' + path(oid, 25))
        shown += 1

    # Aggregate retained size by class of the top-level dominators (children of the virtual root
    # or of a class object), which shows which kinds of holder keep the most.
    agg = defaultdict(lambda: [0, 0])
    for v in range(n - 1):
        d = idom[v]
        if d == VROOT or (d >= 0 and h.objects[order[d]][0] == 3):
            e = agg[h.type_name(order[v])]
            e[0] += 1
            e[1] += retained[v]
    print('\n-- retained size by holder class (objects held directly by a root or a static), top %d' % top)
    for name, (cnt, size) in sorted(agg.items(), key=lambda kv: -kv[1][1])[:top]:
        print('%10s %7d  %s' % (fmt(size), cnt, name))

    # Retained size by class: sum over instances not dominated by another instance of a class
    # with the same name prefix is complex; report the sum of retained over instances of selected classes.
    print('\n-- retained size of key instances (each counted alone)')
    for name in ('android.app.Activity', 'org.mozilla.geckoview.GeckoSession', 'android.view.ViewRootImpl',
                 'junit.framework.TestCase', 'java.lang.Thread', 'android.database.sqlite.SQLiteDatabase'):
        vs = [index[o] for o in order if h.objects[o][0] == 0 and name in hits.get(h.objects[o][2], ('', ()))[1]]
        if vs:
            vs.sort(key=lambda v: -retained[v])
            print('  %s: %d live, largest %s' % (name, len(vs), ', '.join(fmt(retained[v]) for v in vs[:8])))

    print('\n-- shortest strong path from a GC root to each destroyed activity (%d)' % len(destroyed))
    for oid in destroyed[:12]:
        print('  %s @%x retains %s' % (h.type_name(oid), oid, fmt(retained[index[oid]])))
        print('      ' + path(oid))

    # Threads still alive and their names.
    print('\n-- live threads')
    names = defaultdict(int)
    for oid in order:
        kind, off, a, ln, heap = h.objects[oid]
        if kind == 0 and 'java.lang.Thread' in h.supers(a):
            nm = h.fields(oid).get('name')
            s = h.string_value(nm[1]) if nm and nm[1] in h.objects else None
            names[(h.type_name(oid), (s or '?').split(' teardown')[0][:60])] += 1
    for (cls, nm), c in sorted(names.items(), key=lambda kv: -kv[1])[:top]:
        print('%5d  %s %r' % (c, cls, nm))


if __name__ == '__main__':
    main()
