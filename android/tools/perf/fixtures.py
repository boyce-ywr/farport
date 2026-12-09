#!/usr/bin/env python3
"""滚动基准（tools/perf/bench.sh）用的素材：主机列表与大目录。

用法：
    python3 tools/perf/fixtures.py hosts <输出目录> [--rig HOST:PORT] [--user U] [--key-id ID] [--n 40]
        → <输出目录>/hosts.json + host_usage.xml（置顶 / 最近使用），由 bench.sh 写进应用私有目录
    python3 tools/perf/fixtures.py tree <输出 tar> [--n 5000]
        → 一个 tar：perf-files/ 下 n 项，文件夹 / 图片 / APK / 代码 / 文档 / 压缩包混排，名字长短不一

只用标准库。主机里只有第一台（rig）是真能连上的，其余地址都是不可达的保留地址，只为撑满列表；
其中一部分带跳板（路由徽标）、tmux / herdr 打开方式（行尾徽标）、置顶、最近使用，让每种行都出现。
"""
import argparse, io, json, os, random, tarfile, time, uuid


def hosts(out, rig, user, key_id, n):
    os.makedirs(out, exist_ok=True)
    rnd = random.Random(7)
    rig_host, rig_port = rig.rsplit(':', 1)
    rig_id = 'perf-rig'
    hs = [dict(id=rig_id, name='perf-rig', host=rig_host, port=int(rig_port), username=user,
               auth='PublicKey' if key_id else 'Password', protocol='Ssh', keyId=key_id or '')]
    words = ['build', 'db', 'edge', 'gpu', 'cache', 'relay', 'lab', 'nas', 'pi', 'ci', 'mq', 'search', 'vpn', 'proxy']
    for i in range(1, n):
        name = '%s-%02d.%s' % (rnd.choice(words), i, rnd.choice(['prod', 'stage', 'home', 'lab-shanghai-02']))
        h = dict(id='perf-%03d' % i, name=name, host='192.0.2.%d' % (i % 250 + 1), port=22 if i % 3 else 2200 + i,
                 username=rnd.choice(['root', 'ywr', 'deploy', 'ubuntu']), auth='Password', protocol='Ssh', keyId='')
        if i % 4 == 0:
            h['jump'] = rig_id
        if i % 5 == 0:
            h['openMode'] = 'tmux'
        elif i % 7 == 0:
            h['openMode'] = 'herdr'
        if i % 6 == 0:
            h['protocol'] = 'Vnc' if i % 12 else 'Rdp'
            h['port'] = 5900 if h['protocol'] == 'Vnc' else 3389
            h.pop('jump', None)
            h.pop('openMode', None)
            h['remote'] = dict(via='', quality='', domain='', width=0, height=0, scale=100, security='Auto', mac='')
        hs.append(h)
    with open(os.path.join(out, 'hosts.json'), 'w') as f:
        json.dump(hs, f, ensure_ascii=False, indent=1)
    now = int(time.time() * 1000)
    lines = ["<?xml version='1.0' encoding='utf-8' standalone='yes' ?>", '<map>']
    for h in hs[1::5]:
        lines.append('    <boolean name="pin:%s" value="true" />' % h['id'])
    for k, h in enumerate(hs[::3]):
        lines.append('    <long name="used:%s" value="%d" />' % (h['id'], now - k * 3_600_000))
    lines.append('</map>')
    with open(os.path.join(out, 'host_usage.xml'), 'w') as f:
        f.write('\n'.join(lines) + '\n')
    print('hosts', len(hs))


def tree(out, n):
    rnd = random.Random(11)
    kinds = [('jpg', 30), ('png', 15), ('apk', 10), ('kt', 8), ('md', 6), ('txt', 6), ('pdf', 5), ('zip', 5),
             ('mp4', 4), ('json', 4), ('', 3)]
    exts = [e for e, w in kinds for _ in range(w)]
    stems = ['IMG_2026', 'Screenshot_2026-12-0', 'farport-release-v1.', 'notes', 'build-log', 'Report Q4 final (copy)',
             '会议记录', 'backup', 'archive', 'MainActivity', 'README']
    buf = io.BytesIO()
    base = time.time() - 400 * 86400
    with tarfile.open(fileobj=buf, mode='w') as t:
        def add(name, data, mtime, isdir=False):
            ti = tarfile.TarInfo('perf-files/' + name)
            ti.mtime = mtime
            if isdir:
                ti.type = tarfile.DIRTYPE
                ti.mode = 0o755
                t.addfile(ti)
            else:
                ti.size = len(data)
                ti.mode = 0o644
                t.addfile(ti, io.BytesIO(data))
        add('', b'', int(base), isdir=True)
        for i in range(n):
            mtime = int(base + rnd.random() * 400 * 86400)
            if i % 25 == 0:
                add('dir-%04d' % i, b'', mtime, isdir=True)
                continue
            e = rnd.choice(exts)
            stem = rnd.choice(stems) + str(i)
            name = stem + ('.' + e if e else '')
            add(name, os.urandom(rnd.choice([0, 12, 300, 2048])), mtime)
    with open(out, 'wb') as f:
        f.write(buf.getvalue())
    print('tree', n, out)


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest='cmd', required=True)
    a = sub.add_parser('hosts')
    a.add_argument('out')
    a.add_argument('--rig', default='172.17.0.1:2272')
    a.add_argument('--user', default='ywr')
    a.add_argument('--key-id', default='')
    a.add_argument('--n', type=int, default=40)
    b = sub.add_parser('tree')
    b.add_argument('out')
    b.add_argument('--n', type=int, default=5000)
    o = ap.parse_args()
    if o.cmd == 'hosts':
        hosts(o.out, o.rig, o.user, o.key_id, o.n)
    else:
        tree(o.out, o.n)
