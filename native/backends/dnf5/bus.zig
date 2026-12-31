const std = @import("std");
pub const c = @cImport({
    @cInclude("silex.h");
    @cInclude("systemd/sd-bus.h");
    @cInclude("string.h");
});
const service = "org.rpm.dnf.v0";
const root = "/org/rpm/dnf/v0";
const manager = service ++ ".SessionManager";
const rpm = service ++ ".rpm.Rpm";
const repo = service ++ ".rpm.Repo";
const goal = service ++ ".Goal";
const Text = [*c]const u8;
const Ptr = ?*anyopaque;
const Host = [*c]const c.sx_host;
const Message = ?*c.sd_bus_message;
const alloc = std.heap.c_allocator;
const zero: c_int = 0;
const one: c_int = 1;
fn str(s: Text) []const u8 {
    return if (s == null) "" else std.mem.span(s);
}
fn eq(s: Text, value: []const u8) bool {
    return std.mem.eql(u8, str(s), value);
}
fn session(ctx: Ptr) *Session {
    return @ptrCast(@alignCast(ctx.?));
}

const Session = struct {
    bus: ?*c.sd_bus = null,
    path: Text = null,
    opened: Message = null,
    reply: Message = null,
    host: Host,
    stage: u32 = c.SX_RESOLVING,
    executing: bool = false,
    sent_cancel: bool = false,

    fn emit(s: *Session, value: c.sx_event) void {
        var e = value;
        e.size = @sizeOf(c.sx_event);
        e.stage = s.stage;
        s.host.*.emit.?(s.host.*.ctx, &e);
    }
    fn log(s: *Session, kind: u32, msg: Text) void {
        s.emit(.{ .kind = kind, .message = msg });
    }
    fn transition(s: *Session, next: u32) void {
        if (next == s.stage) return;
        s.stage = next;
        s.emit(.{ .kind = c.SX_STAGE, .flags = if (next == c.SX_DOWNLOADING) c.SX_CANCELLABLE else 0 });
    }
    fn start(host: Host, installed: bool) ?*Session {
        const s = alloc.create(Session) catch return null;
        s.* = .{ .host = host };
        var err = std.mem.zeroes(c.sd_bus_error);
        defer c.sd_bus_error_free(&err);
        var rc = c.sd_bus_open_system(&s.bus);
        if (rc >= 0) rc = c.sd_bus_call_method(s.bus, service, root, manager, "open_session", &err, &s.opened, "a{sv}", one, "load_available_repos", "b", @as(c_int, @intFromBool(!installed)));
        // The session path is borrowed from the open_session reply.
        if (rc >= 0) rc = c.sd_bus_message_read(s.opened, "o", &s.path);
        if (rc > 0) rc = c.sd_bus_match_signal(s.bus, null, service, s.path, null, null, signal, s);
        if (rc < 0 or s.path == null) {
            s.log(c.SX_PROBLEM, err.message orelse c.strerror(-rc));
            s.destroy();
            return null;
        }
        return s;
    }
    fn destroy(s: *Session) void {
        if (s.path != null) _ = c.sd_bus_call_method(s.bus, service, root, manager, "close_session", null, null, "o", s.path);
        _ = c.sd_bus_message_unref(s.opened);
        _ = c.sd_bus_message_unref(s.reply);
        _ = c.sd_bus_flush_close_unref(s.bus);
        alloc.destroy(s);
    }
    fn method(s: *Session, iface: Text, name: Text) Message {
        var m: Message = null;
        if (c.sd_bus_message_new_method_call(s.bus, &m, service, s.path, iface, name) < 0) return null;
        return m;
    }
    fn response(m: Message, data: Ptr, _: [*c]c.sd_bus_error) callconv(.c) c_int {
        session(data).reply = c.sd_bus_message_ref(m);
        return 1;
    }
    fn call(s: *Session, m: Message) i32 {
        s.reply = c.sd_bus_message_unref(s.reply);
        _ = c.sd_bus_message_set_allow_interactive_authorization(m, 1);
        var rc = c.sd_bus_call_async(s.bus, null, m, response, s, 3600 * std.time.us_per_s);
        while (rc >= 0 and s.reply == null) {
            if (!s.sent_cancel and s.host.*.cancelled.?(s.host.*.ctx) != 0) {
                if (!s.executing) return c.SX_CANCELLED;
                if (s.stage == c.SX_DOWNLOADING) {
                    s.sent_cancel = true;
                    _ = c.sd_bus_call_method_async(s.bus, null, service, s.path, goal, "cancel", null, null, "");
                }
            }
            rc = c.sd_bus_process(s.bus, null);
            if (rc == 0) rc = c.sd_bus_wait(s.bus, 200_000);
        }
        if (rc < 0) {
            s.log(c.SX_PROBLEM, c.strerror(-rc));
            return c.SX_UNAVAILABLE;
        }
        if (c.sd_bus_message_get_error(s.reply)) |err| {
            s.log(c.SX_PROBLEM, err.*.message);
            return if (s.sent_cancel) c.SX_CANCELLED else c.SX_ERROR;
        }
        return c.SX_OK;
    }
    fn keyResponse(m: Message, data: Ptr, _: [*c]c.sd_bus_error) callconv(.c) c_int {
        if (c.sd_bus_message_get_error(m)) |err| session(data).log(c.SX_PROBLEM, err.*.message);
        return 1;
    }
    fn signal(m: Message, data: Ptr, _: [*c]c.sd_bus_error) callconv(.c) c_int {
        const s = session(data);
        const member = str(c.sd_bus_message_get_member(m));
        var path: Text = null;
        if (c.sd_bus_message_read(m, "o", &path) <= 0 or !eq(path, str(s.path))) return 0;
        var id: Text = "";
        var msg: Text = "";
        var current: u64 = 0;
        var total: u64 = 0;
        var buf: [4096]u8 = undefined;
        if (std.mem.eql(u8, member, "repo_key_import_request")) {
            var fingerprint: Text = null;
            var url: Text = null;
            if (c.sd_bus_message_read(m, "s", &id) <= 0 or c.sd_bus_message_skip(m, "as") < 0 or c.sd_bus_message_read(m, "ss", &fingerprint, &url) <= 0) return 0;
            const prompt = std.fmt.bufPrintZ(&buf, "是否信任软件源签名密钥？\n{s}\n{s}\n{s}", .{ str(fingerprint), str(id), str(url) }) catch return -1;
            const q = c.sx_event{ .size = @sizeOf(c.sx_event), .kind = c.SX_QUESTION, .message = prompt.ptr };
            const yes: c_int = @intFromBool(s.host.*.ask.?(s.host.*.ctx, &q) == 1);
            const answer = s.method(repo, "confirm_key") orelse return -1;
            defer _ = c.sd_bus_message_unref(answer);
            if (c.sd_bus_message_append(answer, "sb", id, yes) < 0 or c.sd_bus_message_set_allow_interactive_authorization(answer, yes) < 0) return -1;
            return c.sd_bus_call_async(s.bus, null, answer, keyResponse, s, 300 * std.time.us_per_s);
        } else if (std.mem.startsWith(u8, member, "download_")) {
            if (s.executing) s.transition(c.SX_DOWNLOADING);
            var n: i64 = 0;
            var v: i64 = 0;
            var status: u32 = 0;
            if (std.mem.eql(u8, member, "download_progress")) {
                if (c.sd_bus_message_read(m, "sxx", &id, &n, &v) <= 0) return 0;
            } else if (std.mem.eql(u8, member, "download_add_new")) {
                if (c.sd_bus_message_read(m, "ssx", &id, &msg, &n) <= 0) return 0;
                s.log(c.SX_LOG, msg);
            } else if (std.mem.eql(u8, member, "download_mirror_failure")) {
                if (c.sd_bus_message_read(m, "ss", &id, &msg) > 0) s.log(c.SX_LOG, msg);
                return 0;
            } else if (std.mem.eql(u8, member, "download_end")) {
                if (c.sd_bus_message_read(m, "sus", &id, &status, &msg) <= 0) return 0;
                if (msg[0] != 0) s.log(c.SX_LOG, msg);
                n = 1;
                v = 1;
            } else return 0;
            current = @intCast(@max(0, v));
            total = @intCast(@max(0, n));
        } else if (std.mem.startsWith(u8, member, "transaction_")) {
            s.transition(if (std.mem.startsWith(u8, member, "transaction_verify_")) c.SX_VERIFYING else if (std.mem.eql(u8, member, "transaction_after_complete")) c.SX_FINALIZING else c.SX_EXECUTING);
            const sig = c.sd_bus_message_get_signature(m, 1);
            if (eq(sig, "ostt")) {
                _ = c.sd_bus_message_read(m, "stt", &id, &current, &total);
            } else if (eq(sig, "ott")) {
                _ = c.sd_bus_message_read(m, "tt", &current, &total);
            } else {
                if (sig[1] == 's') _ = c.sd_bus_message_read(m, "s", &id);
                const line = std.fmt.bufPrintZ(&buf, "{s} {s}", .{ member, str(id) }) catch return 0;
                s.log(if (std.mem.indexOf(u8, member, "error") != null) c.SX_PROBLEM else c.SX_LOG, line.ptr);
                return 0;
            }
        } else return 0;
        s.emit(.{ .kind = c.SX_PROGRESS, .name = id, .current = current, .total = total, .message = msg });
        return 0;
    }
};

const Package = struct {
    id: Text = null,
    name: Text = null,
    repo_id: Text = null,
    evr: Text = null,
    arch: Text = null,
    version: Text = null,
    release: Text = null,
    epoch: Text = null,
    installed: c_int = 0,
    download: i64 = c.SX_SIZE_UNKNOWN,
    size: i64 = c.SX_SIZE_UNKNOWN,
    fn read(m: Message) ?Package {
        var p = Package{};
        if (c.sd_bus_message_enter_container(m, 'a', "{sv}") <= 0) return null;
        while (c.sd_bus_message_enter_container(m, 'e', "sv") > 0) {
            var key: Text = null;
            var sig: Text = null;
            var t: u8 = 0;
            if (c.sd_bus_message_read(m, "s", &key) <= 0 or c.sd_bus_message_peek_type(m, &t, &sig) <= 0 or c.sd_bus_message_enter_container(m, 'v', sig) <= 0) return null;
            if (eq(sig, "s")) {
                var v: Text = null;
                if (c.sd_bus_message_read(m, "s", &v) <= 0) return null;
                inline for (.{ "id", "name", "repo_id", "evr", "arch", "version", "release", "epoch" }) |field| {
                    if (eq(key, field)) @field(p, field) = v;
                }
            } else if (eq(sig, "t") or eq(sig, "x")) {
                var n: i64 = 0;
                if (c.sd_bus_message_read(m, sig, &n) <= 0) return null;
                if (eq(key, "install_size")) p.size = n;
                if (eq(key, "download_size") or eq(key, "package_size")) p.download = n;
            } else if (eq(key, "is_installed") and eq(sig, "b")) {
                if (c.sd_bus_message_read(m, "b", &p.installed) <= 0) return null;
            } else if (c.sd_bus_message_skip(m, sig) < 0) return null;
            if (c.sd_bus_message_exit_container(m) < 0 or c.sd_bus_message_exit_container(m) < 0) return null;
        }
        if (c.sd_bus_message_exit_container(m) < 0 or p.name == null) return null;
        return p;
    }
    fn evra(p: Package, buf: []u8) Text {
        if (p.arch == null) return p.evr;
        const value = if (p.evr != null) std.fmt.bufPrintZ(buf, "{s}.{s}", .{ str(p.evr), str(p.arch) }) else std.fmt.bufPrintZ(buf, "{s}:{s}-{s}.{s}", .{ str(p.epoch orelse "0"), str(p.version), str(p.release), str(p.arch) });
        return (value catch return null).ptr;
    }
};

pub fn query(_: Ptr, kind: u32, name: Text, h: Host) callconv(.c) i32 {
    if (kind == c.SX_VERSIONS and str(name).len == 0) return c.SX_INVALID;
    const s = Session.start(h, kind == c.SX_INSTALLED) orelse return c.SX_UNAVAILABLE;
    defer s.destroy();
    const repos = kind == c.SX_REPOS;
    const m = s.method(if (repos) repo else rpm, "list") orelse return c.SX_ERROR;
    defer _ = c.sd_bus_message_unref(m);
    if (c.sd_bus_message_open_container(m, 'a', "{sv}") < 0) return c.SX_ERROR;
    if (repos) {
        if (c.sd_bus_message_append(m, "{sv}", "repo_attrs", "as", @as(c_int, 2), "id", "name") < 0) return c.SX_ERROR;
    } else {
        const scope: Text = switch (kind) {
            c.SX_INSTALLED => "installed",
            c.SX_UPDATES => "upgrades",
            else => "all",
        };
        if (c.sd_bus_message_append(m, "{sv}{sv}{sv}{sv}{sv}{sv}", "scope", "s", scope, "package_attrs", "as", @as(c_int, 7), "name", "evr", "arch", "repo_id", "is_installed", "download_size", "install_size", "with_provides", "b", zero, "with_filenames", "b", zero, "with_binaries", "b", zero, "with_src", "b", zero) < 0) return c.SX_ERROR;
    }
    if (str(name).len != 0 and c.sd_bus_message_append(m, "{sv}", "patterns", "as", one, name) < 0) return c.SX_ERROR;
    if (c.sd_bus_message_close_container(m) < 0) return c.SX_ERROR;
    const rc = s.call(m);
    if (rc != 0) return rc;
    if (c.sd_bus_message_enter_container(s.reply, 'a', "a{sv}") <= 0) return c.SX_ERROR;
    while (c.sd_bus_message_at_end(s.reply, 0) == 0) {
        const p = Package.read(s.reply) orelse return c.SX_ERROR;
        if (!repos and str(name).len != 0 and !eq(p.name, str(name))) continue;
        var buf: [1024]u8 = undefined;
        var flags: u32 = if (p.installed != 0) c.SX_IS_INSTALLED else 0;
        if (kind == c.SX_UPDATES) flags |= c.SX_IS_UPDATE;
        s.emit(.{ .kind = c.SX_PACKAGE, .name = if (repos and p.id != null) p.id else p.name, .after = p.evra(&buf), .source = if (repos) p.name else p.repo_id, .flags = flags, .download = p.download, .disk = p.size });
    }
    return c.SX_OK;
}
fn reasonFor(requests: []const c.sx_request, name: Text, reason: Text, replaced: bool) u32 {
    if (replaced) return c.SX_REPLACEMENT;
    for (requests) |r| if (eq(r.name, str(name))) return c.SX_USER;
    if (std.ascii.indexOfIgnoreCase(str(reason), "dependency") != null) return c.SX_DEPENDENCY;
    return c.SX_INDIRECT;
}
fn changes(s: *Session, requests: []const c.sx_request) i32 {
    const m = s.reply;
    if (c.sd_bus_message_enter_container(m, 'a', "(sssa{sv}a{sv})") <= 0) return c.SX_ERROR;
    var any = false;
    while (c.sd_bus_message_enter_container(m, 'r', "sssa{sv}a{sv}") > 0) {
        var kind: Text = null;
        var label: Text = null;
        var reason: Text = null;
        if (c.sd_bus_message_read(m, "sss", &kind, &label, &reason) <= 0 or c.sd_bus_message_skip(m, "a{sv}") < 0) return c.SX_ERROR;
        if (!std.ascii.eqlIgnoreCase(str(kind), "Package")) {
            s.log(c.SX_PROBLEM, kind);
            return c.SX_UNSUPPORTED;
        }
        const p = Package.read(m) orelse return c.SX_ERROR;
        if (c.sd_bus_message_exit_container(m) < 0) return c.SX_ERROR;
        const replaced = eq(label, "Replaced");
        const action: u32 = if (replaced or eq(label, "Remove")) c.SX_REMOVE else if (eq(label, "Upgrade")) c.SX_UPGRADE else if (eq(label, "Downgrade")) c.SX_DOWNGRADE else if (eq(label, "Reinstall")) c.SX_REINSTALL else if (eq(label, "Install")) c.SX_INSTALL else {
            s.log(c.SX_PROBLEM, label);
            return c.SX_UNSUPPORTED;
        };
        var buf: [1024]u8 = undefined;
        const v = p.evra(&buf) orelse return c.SX_ERROR;
        const remove = action == c.SX_REMOVE;
        s.emit(.{ .kind = c.SX_CHANGE, .name = p.name, .action = action, .reason = reasonFor(requests, p.name, reason, replaced), .before = if (remove) v else null, .after = if (remove) null else v, .source = p.repo_id, .message = reason, .download = if (remove) 0 else p.download, .disk = if (remove and p.size != c.SX_SIZE_UNKNOWN) -p.size else p.size });
        any = true;
    }
    var result: u32 = 0;
    if (c.sd_bus_message_exit_container(m) < 0 or c.sd_bus_message_read(m, "u", &result) <= 0) return c.SX_ERROR;
    if (result != 0) {
        const problems = s.method(goal, "get_transaction_problems_string") orelse return c.SX_ERROR;
        defer _ = c.sd_bus_message_unref(problems);
        const rc = s.call(problems);
        if (rc != 0) return rc;
        if (c.sd_bus_message_enter_container(s.reply, 'a', "s") <= 0) return c.SX_ERROR;
        var text: Text = null;
        while (c.sd_bus_message_read(s.reply, "s", &text) > 0) s.log(if (result == 2) c.SX_PROBLEM else c.SX_LOG, text);
        if (result == 2) return c.SX_ERROR;
    }
    if (!any) {
        s.log(c.SX_PROBLEM, "没有可执行的变更");
        return c.SX_INVALID;
    }
    return c.SX_OK;
}
pub fn resolve(requests: []const c.sx_request, h: Host, plan: [*c]Ptr) i32 {
    const actions = [_]Text{ null, "install", "remove", "upgrade", "downgrade", "reinstall" };
    const s = Session.start(h, false) orelse return c.SX_UNAVAILABLE;
    plan.* = s;
    for (requests) |r| {
        const m = s.method(rpm, actions[r.action]) orelse return c.SX_ERROR;
        defer _ = c.sd_bus_message_unref(m);
        var buf: [2048]u8 = undefined;
        const spec = std.fmt.bufPrintZ(&buf, "{s}{s}{s}", .{ str(r.name), if (str(r.version).len > 0) "-" else "", str(r.version) }) catch return c.SX_INVALID;
        if (c.sd_bus_message_append(m, "as", one, spec.ptr) < 0) return c.SX_ERROR;
        if (str(r.source).len != 0 and r.action != c.SX_REMOVE) {
            if (c.sd_bus_message_append(m, "a{sv}", one, "repo_ids", "as", one, r.source) < 0) return c.SX_ERROR;
        } else if (c.sd_bus_message_append(m, "a{sv}", zero) < 0) return c.SX_ERROR;
        const rc = s.call(m);
        if (rc != 0) return rc;
    }
    const m = s.method(goal, "resolve") orelse return c.SX_ERROR;
    defer _ = c.sd_bus_message_unref(m);
    if (c.sd_bus_message_append(m, "a{sv}", one, "interactive", "b", one) < 0) return c.SX_ERROR;
    const rc = s.call(m);
    return if (rc == 0) changes(s, requests) else rc;
}
pub fn run(_: Ptr, plan: Ptr, h: Host) callconv(.c) i32 {
    const s = session(plan);
    s.host = h;
    s.executing = true;
    s.transition(c.SX_AUTHORIZING);
    const m = s.method(goal, "do_transaction") orelse return c.SX_ERROR;
    defer _ = c.sd_bus_message_unref(m);
    if (c.sd_bus_message_append(m, "a{sv}", @as(c_int, 2), "interactive", "b", one, "comment", "s", "Silex") < 0) return c.SX_ERROR;
    return s.call(m);
}
pub fn release(_: Ptr, plan: Ptr) callconv(.c) void {
    if (plan != null) session(plan).destroy();
}
