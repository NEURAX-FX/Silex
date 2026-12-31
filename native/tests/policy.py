"""Only the private signed repository and RPM database from isolated-rpm.sh."""
import ctypes as ct
import json
import os
from pathlib import Path

if (__file__ != '/tests/policy.py' or os.environ.get('SILEX_ISOLATED_FIXTURE') != '1' or
        os.environ.get('DBUS_SYSTEM_BUS_ADDRESS') != 'unix:path=/run/dbus/system_bus_socket' or
        not all(os.path.ismount(p) for p in ('/run', '/opt', '/usr/lib/sysimage/rpm', '/usr/lib/sysimage/libdnf5'))):
    raise SystemExit('Refusing to change the host RPM database')

core = ct.CDLL('/silex/lib/libsilex.so')
ptr, text, u32 = ct.c_void_p, ct.c_char_p, ct.c_uint32
core.sx_create.restype = ptr
core.sx_revision.restype = ct.c_uint64
core.sx_execute.argtypes = [ptr, ct.c_uint64]


class Request(ct.Structure):
    _fields_ = [('size', u32), ('action', u32)] + [(f, text) for f in 'name version source options'.split()]


class Event(ct.Structure):
    _fields_ = [(f, u32) for f in 'size kind stage flags action reason code'.split()] + [
        (f, text) for f in 'name before after source message'.split()]


rows = []
plugin = ptr()
app, lib, weak = [b'silex-fixture-' + n for n in (b'policy', b'shared', b'optional')]


@ct.CFUNCTYPE(None, ptr, ct.POINTER(Event))
def receive(_, event):
    e = event.contents
    if e.kind in (1, 2):
        rows.append((e.name, e.action, e.reason, e.before, e.message))
    elif e.kind == 5:
        print('Problem:', e.message, flush=True)


def query(kind, name):
    rows.clear()
    assert core.sx_query(plugin, kind, name, receive, None) == 0
    return list(rows)


def plan(action, name=app, version=b'', execute=False, **policy):
    rows.clear()
    tx = ptr(core.sx_create(plugin, receive, None))
    try:
        req = Request(ct.sizeof(Request), action, name, version, b'', json.dumps(policy).encode() if policy else b'')
        assert core.sx_put(tx, ct.byref(req)) == 0
        assert core.sx_resolve(tx) == 0, rows
        changes = {key: reason for key, _, reason, _, _ in rows}
        if execute:
            assert core.sx_execute(tx, core.sx_revision(tx)) == 0, rows
        return changes
    finally:
        core.sx_destroy(tx)


assert core.sx_open(b'/silex/lib/libsx-dnf5.so', b'', receive, None, ct.byref(plugin)) == 0
try:
    relations = query(5, b'["silex-fixture-policy-1.0-1.noarch"]')
    edges = {(kind, dep) for name, _, _, kind, dep in relations if name == app}
    assert {(b'requires', lib), (b'recommends', weak), (b'suggests', b'silex-fixture-extra')} <= edges, edges
    assert lib in {row[0] for row in query(6, lib)}
    assert plan(1, weak=False) == {app: 0, lib: 1}
    assert plan(1, exclude=weak.decode()) == {app: 0, lib: 1}
    assert plan(1, execute=True, weak=True) == {app: 0, lib: 1, weak: 4}
    assert app in {row[0] for row in query(7, lib)}
    clean = plan(2, clean=True)
    assert clean == {app: 0, lib: 5, weak: 5}, clean
    # A fresh goal without automatic cleanup must protect the remaining packages.
    assert plan(2, clean=False) == {app: 0}
    assert plan(7, lib, b'1.0-1.noarch', execute=True) == {lib: 0}
    assert plan(2, execute=True, clean=True) == {app: 0, weak: 5}
    assert Path('/opt/silex-fixture-shared').is_file()
    assert not Path('/opt/silex-fixture-optional').exists()
    print('Policy: strong/weak, exclusion, providers, reverse consumers, per-session cleanup and manual retention passed.')
finally:
    core.sx_close(plugin)
