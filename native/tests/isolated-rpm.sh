#!/usr/bin/env bash
# A real DNF5 daemon and RPM database, with no access to the host's bus, rpmdb,
# network or writable system paths. Never fall back to running unconfined.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ ${1-} != --inside ]]; then
    [[ $EUID == 0 ]] || { echo 'The isolated daemon test requires root.' >&2; exit 1; }
    test -s zig-out/lib/libsx-dnf5.so
    test -x zig-out/bin/transaction-test
    command -v createrepo_c >/dev/null
    command -v rpmsign >/dev/null
    # File descriptors carry only sandbox data. Never read or modify host passwords.
    secret=$(/usr/bin/openssl rand -hex 24)
    hash=$(/usr/bin/openssl passwd -6 -stdin <<<"$secret")
    exec 8<<<"$secret" 9<<<"root:$hash:19000:0:99999:7:::"
    # The host pseudoterminal is not mounted in the private /dev.
    exec </dev/null
    # DNF5 mark checks the /usr mount even when only changing the installation reason.
    # Give it a private tmpfs root, never a writable bind of the host /usr.
    exec bwrap --unshare-pid --unshare-net --unshare-ipc --unshare-uts --die-with-parent \
        --tmpfs /usr --ro-bind /usr/bin /usr/bin --symlink bin /usr/sbin \
        --ro-bind /usr/lib /usr/lib --ro-bind /usr/lib64 /usr/lib64 \
        --ro-bind /usr/libexec /usr/libexec --ro-bind /usr/share /usr/share \
        --ro-bind /etc /etc --ro-bind "$PWD/zig-out" /silex \
        --ro-bind "$PWD/tests" /tests --symlink usr/bin /bin --symlink usr/sbin /sbin \
        --symlink usr/lib /lib --symlink usr/lib64 /lib64 --proc /proc --dev /dev \
        --tmpfs /tmp --tmpfs /run --tmpfs /var --tmpfs /root --tmpfs /opt \
        --ro-bind-data 9 /etc/shadow --tmpfs /etc/pam.d --tmpfs /etc/polkit-1/rules.d \
        --tmpfs /etc/yum.repos.d --tmpfs /etc/dnf/repos.override.d --tmpfs /usr/share/dnf5/repos.d \
        --tmpfs /usr/lib/sysimage/rpm --tmpfs /usr/lib/sysimage/libdnf5 \
        --clearenv --setenv HOME /root --setenv PATH /usr/bin:/usr/sbin \
        --setenv LANG C.UTF-8 --chdir / -- /bin/bash /tests/isolated-rpm.sh --inside
fi
# Even an accidental direct --inside invocation must fail closed.
[[ $0 == /tests/isolated-rpm.sh && -x /silex/bin/transaction-test && ! -e /run/dbus/system_bus_socket ]]
for tree in /run /var /opt /usr /usr/lib/sysimage/rpm /usr/lib/sysimage/libdnf5 /etc/yum.repos.d; do
    [[ $(findmnt -n -o FSTYPE -M "$tree") == tmpfs ]]
done
mkdir -p /run/dbus /var/{lib,log,cache,tmp} /tmp/repo
[[ $(findmnt -n -o FSTYPE -M /etc/pam.d) == tmpfs ]]
[[ $(findmnt -n -o FSTYPE -M /etc/polkit-1/rules.d) == tmpfs ]]
# Select the disposable admin account rather than a host wheel member. Do
# not grant authorization: the normal DNF5 auth_admin policy must challenge.
printf '%s\n' 'polkit.addAdminRule(function() { return ["unix-user:root"]; });' >/etc/polkit-1/rules.d/00-silex.rules
printf 'auth required pam_unix.so\naccount required pam_unix.so\n' >/etc/pam.d/polkit-1
chmod 1777 /tmp
export GNUPGHOME=/tmp/gnupg
mkdir -m 700 "$GNUPGHOME"
gpg --batch --pinentry-mode loopback --passphrase '' --quick-generate-key 'Silex disposable fixture' rsa2048 sign 0
export SILEX_FIXTURE_FINGERPRINT=$(gpg --batch --with-colons --list-keys | awk -F: '$1 == "fpr" {print $10; exit}')
test -n "$SILEX_FIXTURE_FINGERPRINT"
gpg --batch --armor --export "$SILEX_FIXTURE_FINGERPRINT" > /tmp/repo/key.asc
ln -s /usr/lib/sysimage/rpm /var/lib/rpm
rpm --initdb
for spec in lib:1.0 main:1.0 main:2.0 extra:1.0 old:1.0 policy:1.0 optional:1.0 shared:1.0; do
    name=silex-fixture-${spec%:*}
    if [[ $name == silex-fixture-main ]]; then name=silex-fixture; fi
    cat > /tmp/test.spec <<SPEC
Name: $name
Version: ${spec#*:}
Release: 1
Summary: Silex disposable RPM
License: MIT
BuildArch: noarch
%if "%{name}" == "silex-fixture"
Requires: silex-fixture-lib = 1.0-1
%endif
%if "%{name}" == "silex-fixture-policy"
Requires: silex-fixture-shared
Recommends: silex-fixture-optional
Suggests: silex-fixture-extra
%endif
%description
File-only package for testing.
%install
mkdir -p %{buildroot}/opt
printf '%s' '%{name}-%{version}' > %{buildroot}/opt/%{name}
%files
/opt/%{name}
SPEC
    rpmbuild -bb --quiet --define '_smp_ncpus_max 1' --define '_topdir /tmp/rpmbuild' /tmp/test.spec
done
cp /tmp/rpmbuild/RPMS/noarch/*.rpm /tmp/repo/
rpmsign --define "_openpgp_sign_id $SILEX_FIXTURE_FINGERPRINT" --addsign /tmp/repo/*.rpm
createrepo_c --quiet --workers 1 /tmp/repo
gpg --batch --armor --detach-sign /tmp/repo/repodata/repomd.xml
cat > /etc/yum.repos.d/silex.repo <<'REPO'
[silex-fixture]
name=Silex disposable offline repository
baseurl=file:///tmp/repo
gpgcheck=1
repo_gpgcheck=1
gpgkey=file:///tmp/repo/key.asc
enabled=1
REPO
export DBUS_SYSTEM_BUS_ADDRESS=unix:path=/run/dbus/system_bus_socket
# Private bus policy, not the host's system service activation directories.
cat >/tmp/private.conf <<'BUS'
<busconfig><type>system</type><listen>unix:path=/run/dbus/system_bus_socket</listen>
<policy context="default"><allow user="*"/><allow own="*"/><allow send_destination="*"/><allow receive_sender="*"/></policy></busconfig>
BUS
dbus-daemon --config-file=/tmp/private.conf --fork
/usr/lib/polkit-1/polkitd --no-debug &
dnf5daemon-server >/tmp/daemon.log 2>&1 &
trap 'tail -20 /tmp/daemon.log' ERR
timeout 12 gdbus wait --system org.freedesktop.PolicyKit1
timeout 12 gdbus wait --system org.rpm.dnf.v0
export LD_LIBRARY_PATH=/silex/lib SILEX_ISOLATED_FIXTURE=1
client=(/silex/bin/transaction-test /silex/lib/libsx-dnf5.so)
absent() {
    if rpm -q --quiet "$1" || test -e "/opt/$1"; then echo "Unexpected installation: $1" >&2; exit 1; fi
}
timeout 60 setpriv --reuid=nobody --regid=nobody --clear-groups "${client[@]}" reject-key
absent silex-fixture
timeout 60 /usr/bin/python3 /tests/polkit.py "${client[@]}" rpm-install
test "$(cat /opt/silex-fixture)" = silex-fixture-1.0
test "$(cat /opt/silex-fixture-lib)" = silex-fixture-lib-1.0
# Only a native reinstall can restore this file; the RPM database still owns it.
rm /opt/silex-fixture-lib
timeout 60 "${client[@]}" mixed
absent silex-fixture-old
test "$(cat /opt/silex-fixture-lib)" = silex-fixture-lib-1.0
test "$(cat /opt/silex-fixture-extra)" = silex-fixture-extra-1.0
test "$(rpm -q --qf '%{VERSION}' silex-fixture)" = 2.0
test "$(cat /opt/silex-fixture)" = silex-fixture-2.0
timeout 60 "${client[@]}" downgrade
test "$(rpm -q --qf '%{VERSION}' silex-fixture)" = 1.0
test "$(cat /opt/silex-fixture)" = silex-fixture-1.0
timeout 60 "${client[@]}" rpm-remove
absent silex-fixture
absent silex-fixture-extra
/usr/bin/python3 /tests/policy.py
echo 'Signed RPM rejection, approval, mixed goal, reinstall, downgrade and removal passed.'
