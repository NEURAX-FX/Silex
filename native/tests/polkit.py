"""Disposable DNF5 Polkit agent. Bubblewrap disallows setuid, and socket
activation requires SO_PEERPIDFD. Authenticate via the private PAM stack.
The privileged parent never receives passwords or identities from clients.
"""
import os
import pwd
import subprocess
import sys

import dbus
import dbus.service
from dbus.mainloop.glib import DBusGMainLoop
from gi.repository import GLib
import pam

if (os.geteuid() != 0 or __file__ != '/tests/polkit.py' or
        os.environ.get('SILEX_ISOLATED_FIXTURE') != '1' or
        os.environ.get('DBUS_SYSTEM_BUS_ADDRESS') != 'unix:path=/run/dbus/system_bus_socket' or
        not all(os.path.ismount(path) for path in ('/run', '/etc/shadow', '/etc/pam.d', '/usr/lib/sysimage/rpm'))):
    sys.exit('Refusing to run outside the disposable RPM namespace')

credential = os.read(8, 128).strip().decode()
os.close(8)
account = pwd.getpwnam('nobody')
uid = account.pw_uid
client = subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          user=uid, group=account.pw_gid, extra_groups=[])
if client.stdout.readline() != b'reviewed\n':
    sys.exit('Expected explicit key review before authorization')

service = 'org.freedesktop.PolicyKit1'
path = '/org/freedesktop/PolicyKit1/Authority'
interface = service + '.AuthenticationAgent'
agent_path = '/org/silex/tests/Agent'
prefix = 'org.rpm.dnf.v0.rpm.'
allowed = {prefix + action for action in ('Repo.confirm_key', 'execute_transaction', 'execute_trusted_transaction')}


def authority(bus):
    return dbus.Interface(bus.get_object(service, path), service + '.Authority')


class Agent(dbus.service.Object):
    @dbus.service.method(interface, in_signature='sssa{ss}sa(sa{sv})', out_signature='', sender_keyword='sender')
    def BeginAuthentication(self, action, message, icon, details, cookie, identities, sender=None):
        if sender != bus.get_name_owner(service) or action not in allowed or ('unix-user', {'uid': 0}) not in identities:
            raise dbus.DBusException('Unexpected authentication request')
        requests.write(f'{action} {cookie}\n'.encode())
        if responses.read(1) != b'1':
            raise dbus.DBusException('Authentication failed')

    @dbus.service.method(interface, in_signature='s', out_signature='')
    def CancelAuthentication(self, cookie):
        raise dbus.DBusException('Unexpected cancellation')


# An agent is registered only for this unprivileged process. Its parent owns
# the isolated administrator credential and performs actual PAM verification.
reader, writer = os.pipe()
start, ready = os.pipe()
agent = os.fork()
if not agent:
    os.close(reader)
    os.close(ready)
    os.setgroups([])
    os.setgid(account.pw_gid)
    os.setuid(uid)
    requests = os.fdopen(writer, 'wb', buffering=0)
    responses = os.fdopen(start, 'rb', buffering=0)
    DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()
    obj = Agent(bus, agent_path)
    with open(f'/proc/{client.pid}/stat') as stat:
        ticks = int(stat.read().rsplit(')', 1)[1].split()[19])
    subject = ('unix-process', {'pid': dbus.UInt32(client.pid), 'start-time': dbus.UInt64(ticks), 'uid': dbus.Int32(uid)})
    authority(bus).RegisterAuthenticationAgent(subject, 'C', agent_path)
    client.stdin.write(b'1')
    client.stdin.flush()
    loop = GLib.MainLoop()
    GLib.unix_fd_add_full(GLib.PRIORITY_DEFAULT, os.pidfd_open(client.pid), GLib.IO_IN, lambda *_: loop.quit())
    loop.run()
    os._exit(0)

os.close(start)
os.close(writer)
client.stdin.close()
polkit = authority(dbus.SystemBus())
verified = set()
with os.fdopen(reader, 'rb') as events:
    for line in events:
        action, cookie = line.decode().strip().split(' ', 1)
        if action not in allowed or not pam.pam().authenticate('root', credential, service='polkit-1'):
            sys.exit('Private PAM authentication failed')
        polkit.AuthenticationAgentResponse2(uid, cookie, ('unix-user', {'uid': dbus.UInt32(0)}))
        verified.add(action)
        os.write(ready, b'1')
os.close(ready)
assert os.waitpid(agent, 0)[1] == 0
print(client.stdout.read().decode())
assert client.wait() == 0
assert prefix + 'Repo.confirm_key' in verified and any('execute' in action for action in verified)
print('Real DNF5 Polkit and PAM challenges passed:', sorted(verified))
