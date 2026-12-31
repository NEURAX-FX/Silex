"""Real SDK, worker, Type 2 images and local HTTP server. No host installation."""
import base64
import ctypes as ct
import hashlib
import json
import os
import random
import re
import shutil
import struct
import subprocess
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

lib = Path(os.environ.get('SILEX_TEST_LIB', Path(__file__).resolve().parents[1] / 'zig-out/lib')).resolve()
core = ct.CDLL(str(lib / 'libsilex.so'))
u32, i64, ptr, text = ct.c_uint32, ct.c_int64, ct.c_void_p, ct.c_char_p

class Event(ct.Structure):
    _fields_ = [(f, u32) for f in 'size kind stage flags action reason code'.split()] + [
        (f, text) for f in 'name before after source message'.split()] + [
        (f, i64) for f in 'download disk current total'.split()]

class Request(ct.Structure):
    _fields_ = [('size', u32), ('action', u32)] + [(f, text) for f in 'name version source options'.split()]

core.sx_create.restype = ptr
core.sx_revision.restype = ct.c_uint64
core.sx_execute.argtypes = [ptr, ct.c_uint64]
plugin = ptr()
rows, logs, ranges, downloads, changes = [], [], [], [], []
interrupt = False
resume_prefix = 8192

@ct.CFUNCTYPE(None, ptr, ct.POINTER(Event))
def receive(_, arg):
    e = arg.contents
    if e.kind == 1:
        changes.append((e.name, e.after))
    if e.kind == 2:
        rows.append((e.name, e.after, e.flags))
    if e.kind == 3 and e.stage == 4:
        downloads.append((e.name, e.current, e.total))
    if e.kind in (4, 5):
        logs.append(e.message.decode())

class Server(BaseHTTPRequestHandler):
    def log_message(self, *args): pass
    def do_HEAD(self): self.serve(False)
    def do_GET(self): self.serve(True)
    def serve(self, send):
        data = (root / self.path[1:]).read_bytes()
        requested = self.headers.get('Range')
        if send: ranges.append((self.path, requested))
        if requested and self.path != '/no-range':
            first, last = map(int, re.fullmatch(r'bytes=(\d+)-(\d+)', requested).groups())
            self.send_response(206)
            self.send_header('Content-Range', f'bytes {first}-{last}/{len(data)}')
            data = data[first:last+1]
            # A failure in any other part could cancel the batch before byte zero arrives.
            cut_prefix = self.path == '/resume' and interrupt and first == 0
        else:
            self.send_response(200)
            cut_prefix = False
        self.send_header('Content-Length', str(len(data)))
        self.send_header('ETag', '"fixture"')
        self.end_headers()
        if send:
            if cut_prefix: data = data[:resume_prefix]
            try: self.wfile.write(data)
            except (BrokenPipeError, ConnectionResetError): pass

def fixture(version):
    tree = root / 'image'
    tree.mkdir(exist_ok=True)
    (tree / 'demo.desktop').write_text(f'[Desktop Entry]\nName=Demo\nX-AppImage-Version={version}\nExec=malicious\nIcon=demo\n')
    (tree / 'demo.png').write_bytes(base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='))
    (tree / 'payload').write_bytes(random.Random(1234).randbytes(650000))
    sq = root / f'{version}.sqfs'
    subprocess.run(['mksquashfs',tree,sq,'-noappend','-processors','1','-no-progress','-quiet'],check=True)
    elf = bytearray(4096)
    elf[:11] = b'\x7fELF\x02\x01\x01\x00AI\x02'
    struct.pack_into('<Q',elf,40,3904)
    struct.pack_into('<HHH',elf,58,64,3,1)
    struct.pack_into('<QQ',elf,3968+24,128,11)
    elf[128:139] = b'\x00.upd_info\x00'
    update = f'zsync|{url}/next.zsync'.encode()
    struct.pack_into('<I',elf,4032,1)
    struct.pack_into('<QQ',elf,4032+24,256,len(update))
    elf[256:256+len(update)] = update
    path = root / f'{version}.AppImage'
    path.write_bytes(elf + sq.read_bytes())
    return path

def change(action, source='', version='', options=None, fail=False, mutate=None, extra=()):
    tx = ptr(core.sx_create(plugin,receive,None))
    try:
        req = Request(ct.sizeof(Request),action,b'demo',version.encode(),str(source).encode(),json.dumps(options).encode() if options else b'')
        assert not core.sx_put(tx,ct.byref(req))
        for name, op, url, opts in extra:
            req = Request(ct.sizeof(Request),op,name.encode(),b'',str(url).encode(),json.dumps(opts).encode() if opts else b'')
            assert not core.sx_put(tx,ct.byref(req))
        rc = core.sx_resolve(tx)
        if extra: assert not rc, logs
        if not rc:
            if mutate: mutate()
            rc = core.sx_execute(tx,core.sx_revision(tx))
        assert bool(rc) == fail, (action,source,rc,logs)
        return rc
    finally: core.sx_destroy(tx)

def query(kind):
    rows.clear()
    assert not core.sx_query(plugin,kind,b'',receive,None), logs
    return list(rows)

with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    os.environ.update(HOME=tmp, XDG_DATA_HOME=tmp)
    assert not core.sx_open(str(lib / 'libsx-appimage.so').encode(),b'',receive,None,ct.byref(plugin))
    server = ThreadingHTTPServer(('127.0.0.1',0),Server)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    url = f'http://127.0.0.1:{server.server_port}'
    one,two = fixture('1'),fixture('2')
    subprocess.run(['zsyncmake','-u',url+'/2.AppImage','-o',root/'next.zsync',two],check=True,stdout=subprocess.DEVNULL)
    desktop = root / 'applications/silex-demo.desktop'
    current = root / 'custom/demo/current.AppImage'
    opt = {'directory': str(root/'custom'),'retain':1}
    assert query(2)==[]
    change(1,'/bin/true',fail=True)
    change(1,one,options=opt)
    assert current.read_bytes()==one.read_bytes() and current.is_symlink()
    entry=desktop.read_text()
    assert 'Name=Demo' in entry and 'malicious' not in entry and str(current) in entry
    assert Path(re.search('Icon=(.*)',entry)[1]).is_file()
    assert query(2)==[(b'demo',b'1',2)] and query(3)[0][2]==4
    change(3)
    assert current.read_bytes()==two.read_bytes() and any('复用' in x for x in logs), logs
    v2=query(1)[0][1].decode()
    change(6)
    assert current.read_bytes()==one.read_bytes()
    change(4,version=v2)
    assert current.read_bytes()==two.read_bytes()
    change(3,one,'3')
    assert [v[1] for v in query(1)]==[b'3',v2.encode()]
    change(2)
    assert not desktop.exists() and not current.is_symlink() and query(2)==[]
    print('Local import, desktop sanitization, embedded zsync, history, retention and removal passed')
    ranges.clear()
    downloads.clear()
    changes.clear()
    change(1,url+'/1.AppImage',options={**opt,'sha256':hashlib.sha256(one.read_bytes()).hexdigest()})
    assert changes == [(b'demo', b'')], changes
    size = one.stat().st_size
    assert downloads[-1] == (b'demo',size,size) and all(name==b'demo' and total==size for name,_,total in downloads),downloads
    assert [pos for _,pos,_ in downloads] == sorted(pos for _,pos,_ in downloads)
    assert len({r for _,r in ranges if r})==4 and current.read_bytes()==one.read_bytes(),ranges
    shutil.copyfile(two,root/'no-range')
    change(3,url+'/no-range','2')
    assert ('/no-range',None) in ranges and current.read_bytes()==two.read_bytes()
    change(3,url+'/1.AppImage','3',{**opt,'sha256':'a'*64},fail=True)
    assert current.read_bytes()==two.read_bytes()
    shutil.copyfile(one,root/'resume')
    interrupt=True
    change(3,url+'/resume','4',fail=True)
    interrupt=False
    ranges.clear()
    downloads.clear()
    change(3,url+'/resume','4')
    assert current.read_bytes() == one.read_bytes()
    resumed = [r for path, r in ranges if path == '/resume']
    assert resumed and all(resumed), ranges
    assert min(int(r[6:].split('-')[0]) for r in resumed) == resume_prefix, ranges
    assert downloads[0][1] >= resume_prefix and downloads[-1] == (b'demo',size,size),downloads
    assert change(3,two,'5',fail=True,mutate=lambda:two.write_bytes(one.read_bytes()))==5
    assert current.read_bytes()==one.read_bytes()
    change(2)
    print('Four ranges, complete fallback, SHA-256 refusal, resume and stale input passed')

    # A shifted ELF section table moves the entire SquashFS by 73 bytes.
    shifted = root/'shifted.AppImage'
    data = bytearray(one.read_bytes())
    data[3904:3904] = bytes(73)
    struct.pack_into('<Q', data, 40, 3904 + 73)
    shifted.write_bytes(data)
    subprocess.run(['zsyncmake','-u',url+'/shifted.AppImage','-o',root/'next.zsync',shifted],check=True,stdout=subprocess.DEVNULL)
    change(1,one,options=opt)
    ranges.clear()
    change(3)
    chunks = [r for name,r in ranges if name == '/shifted.AppImage']
    assert chunks and all(chunks), chunks
    transferred = sum(b-a+1 for a,b in (map(int,r[6:].split('-')) for r in chunks))
    assert current.read_bytes() == data and transferred < len(data)//10, (transferred, len(data))
    print(f'Unaligned zsync fetched {transferred} of {len(data)} bytes')

    before = (current.readlink(),desktop.read_bytes(),query(1))
    extra = [('second',1,one,opt), ('third',1,url+'/1.AppImage',{**opt,'sha256':'0'*64})]
    change(2,extra=extra,fail=True)
    assert (current.readlink(),desktop.read_bytes(),query(1)) == before
    assert not (root/'custom/second/current.AppImage').is_symlink()
    assert not list(root.rglob('*.silex-next'))
    registry = root/'silex/appimages'
    # Crash after replacing a link but before the commit marker.
    backup = Path(str(current)+'.silex-old')
    current.rename(backup)
    current.symlink_to(one)
    journal = [{'path':str(current),'existed':True,'remove':False}]
    (registry/'.pending').write_text(json.dumps(journal))
    assert query(1) == before[2] and current.readlink() == before[0] and not backup.is_symlink()
    # A crash after commit must never restore an obsolete link.
    backup.symlink_to(one)
    (registry/'.committed').write_text(json.dumps(journal))
    assert query(1) == before[2] and current.readlink() == before[0] and not backup.is_symlink()
    change(3,one,'4',extra=extra[:1])
    assert {name for name,_,_ in query(2)} == {b'demo', b'second'}
    change(2,extra=[('second',2,'',None)])
    assert not query(2)
    print('Batch failure, both recovery paths, mixed publication and removal passed')

    tree = root/'legacy'
    tree.mkdir()
    (tree/'demo.desktop').write_text('[Desktop Entry]\nName=Legacy\nIcon=demo.svg\nExec=ignored\n')
    (tree/'demo.svg').write_text('<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><circle cx="16" cy="16" r="16" fill="red"/></svg>')
    legacy = root/'legacy.AppImage'
    subprocess.run(['genisoimage','-quiet','-R','-o',legacy,tree],check=True)
    with legacy.open('r+b') as out: out.write(b'\x7fELF\x02\x01\x01\x00AI\x01')
    change(1,legacy,options=opt)
    png = Path(re.search('Icon=(.*)', desktop.read_text())[1]).read_bytes()
    assert png.startswith(b'\x89PNG') and struct.unpack('>II', png[16:24]) == (256,256)
    assert 'Name=Legacy' in desktop.read_text() and current.read_bytes()==legacy.read_bytes()
    change(2)
    print('Type 1 ISO and SVG rasterization passed')
    server.shutdown()
    if os.environ.get('SILEX_TEST_GITHUB') == '1':
        arch = os.uname().machine
        gh = {**opt,'github':'AppImage/appimagetool','asset':f'appimagetool-{arch}.AppImage','tag':'1.9.1'}
        change(1,f'https://github.com/AppImage/appimagetool/releases/download/1.9.0/{gh["asset"]}','1.9.0',gh)
        first = current.readlink()
        assert query(3) == [(b'demo',b'1.9.1',4)]
        change(3)
        assert current.readlink()!=first and current.stat().st_size > 0 and not query(3)
        assert [r[1] for r in query(1)] == [b'1.9.1', b'1.9.0']
        change(6)
        assert current.readlink()==first
        change(2)
        print('GitHub appimagetool 1.9.0 → 1.9.1 download, update and rollback passed')
    core.sx_close(plugin)
