const std = @import("std");
const c = @cImport({
    @cInclude("silex.h");
    @cInclude("dirent.h");
    @cInclude("dlfcn.h");
    @cInclude("pthread.h");
});
const alloc = std.heap.c_allocator;
const Text = [*c]const u8;
const Event = c.sx_event;
const Request = c.sx_request;
const Status = i32;
const Entry = *const fn (u32, u32) callconv(.c) ?*const c.sx_backend;

fn text(s: Text) []const u8 {
    return if (s == null) "" else std.mem.span(s);
}

const Output = struct {
    sink: c.sx_sink,
    ctx: ?*anyopaque,

    fn send(self: Output, value: Event) void {
        var e = value;
        e.size = @sizeOf(Event);
        if (self.sink) |emit| emit(self.ctx, &e);
    }

    fn problem(self: Output, code: Status, message: Text) void {
        self.send(.{ .kind = c.SX_PROBLEM, .code = code, .message = message });
    }

    fn host(self: *Output) c.sx_host {
        return .{ .size = @sizeOf(c.sx_host), .abi = c.SX_ABI, .ctx = self, .emit = forward, .cancelled = never, .ask = deny };
    }

    fn forward(ctx: ?*anyopaque, event: [*c]const Event) callconv(.c) void {
        const out: *Output = @ptrCast(@alignCast(ctx.?));
        if (event == null or event.*.size < @sizeOf(Event)) return out.problem(c.SX_INVALID, "Invalid backend event");
        out.send(event.*);
    }

    fn never(_: ?*anyopaque) callconv(.c) Status {
        return 0;
    }

    fn deny(ctx: ?*anyopaque, _: [*c]const Event) callconv(.c) Status {
        const out: *Output = @ptrCast(@alignCast(ctx.?));
        out.problem(c.SX_UNSUPPORTED, "Confirmation requires a transaction");
        return 0;
    }
};

const Plugin = struct {
    library: *anyopaque,
    api: *const c.sx_backend,
    instance: ?*anyopaque = null,

    fn load(path: Text, out: Output) ?Plugin {
        if (path == null or path[0] != '/') return null;
        const library = c.dlopen(path, c.RTLD_NOW | c.RTLD_LOCAL) orelse {
            out.problem(c.SX_UNAVAILABLE, c.dlerror());
            return null;
        };
        var keep = false;
        defer if (!keep) {
            _ = c.dlclose(library);
        };
        const entry: Entry = @ptrCast(@alignCast(c.dlsym(library, "silex_backend") orelse return null));
        const api = entry(c.SX_ABI, @sizeOf(c.sx_host)) orelse return null;
        if (api.size < @sizeOf(c.sx_backend) or api.abi >> 16 != c.SX_ABI >> 16 or api.abi > c.SX_ABI or
            text(api.id).len == 0 or api.open == null or api.close == null or api.query == null or
            api.prepare == null or api.execute == null or api.destroy_plan == null) return null;
        keep = true;
        return .{ .library = library, .api = api };
    }
};

export fn sx_version() u32 {
    return c.SX_ABI;
}

export fn sx_discover(directory: Text, sink: c.sx_sink, ctx: ?*anyopaque) Status {
    if (directory == null or directory[0] != '/' or sink == null) return c.SX_INVALID;
    const dir = c.opendir(directory) orelse return c.SX_UNAVAILABLE;
    defer _ = c.closedir(dir);
    const out: Output = .{ .sink = sink, .ctx = ctx };
    while (c.readdir(dir)) |item| {
        const file = std.mem.sliceTo(item.*.d_name[0..], 0);
        if (!std.mem.startsWith(u8, file, "libsx-") or !std.mem.endsWith(u8, file, ".so")) continue;
        const path = std.fmt.allocPrintSentinel(alloc, "{s}/{s}", .{ text(directory), file }, 0) catch return c.SX_ERROR;
        defer alloc.free(path);
        const plugin = Plugin.load(path.ptr, out) orelse {
            out.problem(c.SX_UNSUPPORTED, path.ptr);
            continue;
        };
        defer _ = c.dlclose(plugin.library);
        out.send(.{ .kind = c.SX_BACKEND, .name = plugin.api.id, .source = path.ptr, .total = plugin.api.capabilities });
    }
    return c.SX_OK;
}

export fn sx_open(path: Text, config: Text, sink: c.sx_sink, ctx: ?*anyopaque, result: ?*?*Plugin) Status {
    const target = result orelse return c.SX_INVALID;
    target.* = null;
    var out: Output = .{ .sink = sink, .ctx = ctx };
    const p = alloc.create(Plugin) catch return c.SX_ERROR;
    p.* = Plugin.load(path, out) orelse {
        alloc.destroy(p);
        return c.SX_UNSUPPORTED;
    };
    const status = p.api.open.?(&p.instance, config orelse "", &out.host());
    if (status != c.SX_OK) {
        if (p.instance != null) p.api.close.?(p.instance);
        _ = c.dlclose(p.library);
        alloc.destroy(p);
        return status;
    }
    target.* = p;
    return c.SX_OK;
}

export fn sx_close(plugin: ?*Plugin) void {
    const p = plugin orelse return;
    p.api.close.?(p.instance);
    _ = c.dlclose(p.library);
    alloc.destroy(p);
}

export fn sx_extension(plugin: ?*Plugin, name: Text, abi: u32, size: u32) ?*const anyopaque {
    const p = plugin orelse return null;
    const extension = p.api.extension orelse return null;
    if (name == null) return null;
    return extension(p.instance, name, abi, size);
}

export fn sx_query(plugin: ?*Plugin, kind: u32, name: Text, sink: c.sx_sink, ctx: ?*anyopaque) Status {
    const p = plugin orelse return c.SX_INVALID;
    if (kind < c.SX_VERSIONS or kind > c.SX_REQUIRED_BY or sink == null) return c.SX_INVALID;
    if (kind >= c.SX_RELATIONS and p.api.capabilities & c.SX_CAP_RELATIONS == 0) return c.SX_UNSUPPORTED;
    if (kind == c.SX_REPOS and p.api.capabilities & c.SX_CAP_REPOS == 0) return c.SX_UNSUPPORTED;
    var out: Output = .{ .sink = sink, .ctx = ctx };
    return p.api.query.?(p.instance, kind, name orelse "", &out.host());
}

// Exact multiset of material plan rows. Backend enumeration order is not part
// of a confirmation; duplicates are. No second copy of the preview strings.
const Fingerprint = [32]u8;
fn fingerprint(e: *const Event) Fingerprint {
    var hash = std.crypto.hash.sha2.Sha256.init(.{});
    inline for (.{ e.action, e.reason, e.flags, e.code, e.download, e.disk }) |value| hash.update(std.mem.asBytes(&value));
    for ([_]Text{ e.name, e.before, e.after, e.source, e.message }) |value| {
        hash.update(text(value));
        hash.update(&.{0});
    }
    return hash.finalResult();
}
fn less(_: void, a: Fingerprint, b: Fingerprint) bool {
    return std.mem.lessThan(u8, &a, &b);
}

const Tx = struct {
    plugin: *Plugin,
    out: Output,
    requests: std.ArrayList(Request) = .empty,
    revision: u64 = 0,
    preview: std.ArrayList(Fingerprint) = .empty,
    rows: std.ArrayList(Fingerprint) = .empty,
    checking: bool = false,
    solving: bool = false,
    invalid: bool = false,
    final_flags: u32 = 0,
    stage: u32 = c.SX_QUEUED,
    // Only this small block is shared with the cancel/answer thread.
    mutex: c.pthread_mutex_t = undefined,
    condition: c.pthread_cond_t = undefined,
    cancellable: bool = false,
    stop: bool = false,
    waiting: bool = false,
    answer: ?Status = null,

    fn lock(t: *Tx) void {
        _ = c.pthread_mutex_lock(&t.mutex);
    }
    fn unlock(t: *Tx) void {
        _ = c.pthread_mutex_unlock(&t.mutex);
    }
    fn from(ctx: ?*anyopaque) *Tx {
        return @ptrCast(@alignCast(ctx.?));
    }
    fn host(t: *Tx) c.sx_host {
        return .{ .size = @sizeOf(c.sx_host), .abi = c.SX_ABI, .ctx = t, .emit = receive, .cancelled = cancelled, .ask = ask };
    }
    fn cancelled(ctx: ?*anyopaque) callconv(.c) Status {
        const t = from(ctx);
        t.lock();
        defer t.unlock();
        return @intFromBool(t.stop);
    }
    fn ask(ctx: ?*anyopaque, event: [*c]const Event) callconv(.c) Status {
        const t = from(ctx);
        if (event == null or event.*.size < @sizeOf(Event)) return -1;
        t.lock();
        if (t.stop) {
            t.unlock();
            return -1;
        }
        const previous = t.cancellable;
        t.waiting = true;
        t.answer = null;
        t.cancellable = true;
        t.unlock();
        var question = event.*;
        question.kind = c.SX_QUESTION;
        question.stage = c.SX_WAITING_FOR_INPUT;
        question.flags |= c.SX_CANCELLABLE;
        t.out.send(question);
        t.lock();
        while (!t.stop and t.answer == null) _ = c.pthread_cond_wait(&t.condition, &t.mutex);
        const answer = if (t.stop) -1 else t.answer.?;
        t.waiting = false;
        t.unlock();
        t.transition(t.stage, previous);
        return answer;
    }
    fn transition(t: *Tx, stage: u32, can_cancel: bool) void {
        t.lock();
        t.cancellable = can_cancel and !t.stop;
        const flags: u32 = if (t.cancellable) c.SX_CANCELLABLE else 0;
        t.unlock();
        t.stage = stage;
        t.out.send(.{ .kind = c.SX_STAGE, .stage = stage, .flags = flags });
    }
    fn receive(ctx: ?*anyopaque, event: [*c]const Event) callconv(.c) void {
        const t = from(ctx);
        if (event == null or event.*.size < @sizeOf(Event)) {
            t.invalid = true;
            return;
        }
        const e = event.*;
        t.final_flags |= e.flags & c.SX_REBOOT;
        switch (e.kind) {
            c.SX_CHANGE => {
                if (!t.solving or text(e.name).len == 0 or e.action < c.SX_INSTALL or e.action > c.SX_MARK_USER or e.reason > c.SX_UNUSED) {
                    t.invalid = true;
                    return;
                }
                t.rows.append(alloc, fingerprint(&e)) catch {
                    t.invalid = true;
                    return;
                };
                if (t.checking) return;
            },
            c.SX_STAGE => {
                if (e.stage != c.SX_RESOLVING and (e.stage < c.SX_AUTHORIZING or e.stage > c.SX_FINALIZING)) {
                    t.invalid = true;
                    return;
                }
                t.stage = e.stage;
                t.lock();
                t.cancellable = e.flags & c.SX_CANCELLABLE != 0 and !t.stop;
                t.unlock();
            },
            c.SX_LOG, c.SX_PROBLEM, c.SX_PROGRESS => {},
            else => {
                t.invalid = true;
                return;
            },
        }
        t.out.send(e);
    }
    fn invalidate(t: *Tx) void {
        t.revision = 0;
        t.preview.clearAndFree(alloc);
    }
    fn edited(t: *Tx) void {
        t.invalidate();
        t.transition(c.SX_QUEUED, false);
    }
    fn finish(t: *Tx, status: Status) Status {
        t.invalidate();
        t.lock();
        t.cancellable = false;
        t.unlock();
        t.stage = switch (status) {
            c.SX_OK => c.SX_COMPLETED,
            c.SX_CANCELLED => c.SX_ABORTED,
            else => c.SX_FAILED,
        };
        t.out.send(.{ .kind = c.SX_RESULT, .stage = t.stage, .code = status, .flags = t.final_flags });
        return status;
    }
    fn run(t: *Tx, execute: bool) Status {
        if (t.requests.items.len == 0) return c.SX_INVALID;
        t.lock();
        t.stop = false;
        t.unlock();
        t.checking = execute;
        t.invalid = false;
        t.final_flags = 0;
        t.solving = true;
        defer t.rows.clearAndFree(alloc);
        const p = t.plugin;
        var plan: ?*anyopaque = null;
        defer if (plan != null) p.api.destroy_plan.?(p.instance, plan);
        t.transition(c.SX_RESOLVING, true);
        const status = p.api.prepare.?(p.instance, t.requests.items.ptr, t.requests.items.len, &t.host(), &plan);
        t.solving = false;
        if (cancelled(t) != 0) return t.finish(c.SX_CANCELLED);
        if (status != c.SX_OK) return t.finish(status);
        if (t.invalid or plan == null or t.rows.items.len == 0) {
            t.out.problem(c.SX_INVALID, "Backend returned an empty or invalid plan");
            return t.finish(c.SX_INVALID);
        }
        std.mem.sortUnstable(Fingerprint, t.rows.items, {}, less);
        t.lock();
        t.cancellable = false;
        const stopped = t.stop;
        t.unlock();
        if (stopped) return t.finish(c.SX_CANCELLED);
        if (!execute) {
            t.preview = t.rows;
            t.rows = .empty;
            t.revision = next_revision.fetchAdd(1, .monotonic);
            t.transition(c.SX_PREPARED, false);
            return c.SX_OK;
        }
        if (!std.mem.eql(u8, std.mem.sliceAsBytes(t.preview.items), std.mem.sliceAsBytes(t.rows.items))) {
            t.out.problem(c.SX_STALE, "Transaction plan changed");
            return t.finish(c.SX_STALE);
        }
        t.invalidate();
        t.transition(c.SX_AUTHORIZING, false);
        const result = p.api.execute.?(p.instance, plan, &t.host());
        if (result != c.SX_OK) return t.finish(result);
        if (t.stage != c.SX_FINALIZING) t.transition(c.SX_FINALIZING, false);
        return t.finish(c.SX_OK);
    }
};
var next_revision = std.atomic.Value(u64).init(1);

export fn sx_create(plugin: ?*Plugin, sink: c.sx_sink, ctx: ?*anyopaque) ?*Tx {
    const p = plugin orelse return null;
    if (sink == null) return null;
    const t = alloc.create(Tx) catch return null;
    t.* = .{ .plugin = p, .out = .{ .sink = sink, .ctx = ctx } };
    if (c.pthread_mutex_init(&t.mutex, null) != 0) {
        alloc.destroy(t);
        return null;
    }
    if (c.pthread_cond_init(&t.condition, null) != 0) {
        _ = c.pthread_mutex_destroy(&t.mutex);
        alloc.destroy(t);
        return null;
    }
    return t;
}

fn copyRequest(r: Request) !Request {
    var result: Request = .{ .size = @sizeOf(Request), .action = r.action };
    errdefer freeRequest(result);
    inline for (.{ "name", "version", "source", "options" }) |field| {
        @field(result, field) = (try alloc.dupeSentinel(u8, text(@field(r, field)), 0)).ptr;
    }
    return result;
}
fn freeRequest(r: Request) void {
    for ([_]Text{ r.name, r.version, r.source, r.options }) |s| if (s != null) alloc.free(std.mem.span(@as([*:0]const u8, @ptrCast(s))));
}

export fn sx_put(tx: ?*Tx, request: ?*const Request) Status {
    const t = tx orelse return c.SX_INVALID;
    const r = request orelse return c.SX_INVALID;
    if (r.size < @sizeOf(Request) or text(r.name).len == 0 or r.action < c.SX_INSTALL or r.action > c.SX_MARK_USER) return c.SX_INVALID;
    if (t.plugin.api.capabilities & (@as(u64, 1) << @intCast(r.action)) == 0) return c.SX_UNSUPPORTED;
    const copy = copyRequest(r.*) catch return c.SX_ERROR;
    for (t.requests.items) |*old| {
        if (!std.mem.eql(u8, text(old.name), text(r.name))) continue;
        freeRequest(old.*);
        old.* = copy;
        t.edited();
        return c.SX_OK;
    }
    t.requests.append(alloc, copy) catch {
        freeRequest(copy);
        return c.SX_ERROR;
    };
    t.edited();
    return c.SX_OK;
}

export fn sx_remove(tx: ?*Tx, name: Text) Status {
    const t = tx orelse return c.SX_INVALID;
    for (t.requests.items, 0..) |r, i| {
        if (!std.mem.eql(u8, text(r.name), text(name))) continue;
        freeRequest(t.requests.orderedRemove(i));
        t.edited();
        return c.SX_OK;
    }
    return c.SX_INVALID;
}

export fn sx_resolve(tx: ?*Tx) Status {
    const t = tx orelse return c.SX_INVALID;
    t.invalidate();
    return t.run(false);
}
export fn sx_revision(tx: ?*const Tx) u64 {
    return if (tx) |t| t.revision else 0;
}
export fn sx_execute(tx: ?*Tx, revision: u64) Status {
    const t = tx orelse return c.SX_INVALID;
    if (revision == 0 or revision != t.revision) return c.SX_STALE;
    return t.run(true);
}
export fn sx_cancel(tx: ?*Tx) Status {
    const t = tx orelse return c.SX_INVALID;
    t.lock();
    defer t.unlock();
    if (!t.cancellable) return c.SX_BUSY;
    t.stop = true;
    t.cancellable = false;
    _ = c.pthread_cond_signal(&t.condition);
    return c.SX_OK;
}
export fn sx_answer(tx: ?*Tx, yes: Status) Status {
    const t = tx orelse return c.SX_INVALID;
    t.lock();
    defer t.unlock();
    if (!t.waiting or t.stop or t.answer != null or (yes != 0 and yes != 1)) return c.SX_INVALID;
    t.answer = yes;
    _ = c.pthread_cond_signal(&t.condition);
    return c.SX_OK;
}
export fn sx_destroy(tx: ?*Tx) void {
    const t = tx orelse return;
    for (t.requests.items) |r| freeRequest(r);
    t.requests.deinit(alloc);
    t.invalidate();
    _ = c.pthread_cond_destroy(&t.condition);
    _ = c.pthread_mutex_destroy(&t.mutex);
    alloc.destroy(t);
}

test "plan identity includes sizes, origin and stable string boundaries" {
    var e: Event = .{ .name = "ab", .before = "c", .source = "fedora" };
    const first = fingerprint(&e);
    e.name = "a";
    e.before = "bc";
    try std.testing.expect(!std.mem.eql(u8, &first, &fingerprint(&e)));
    const second = fingerprint(&e);
    e.disk = -1024;
    try std.testing.expect(!std.mem.eql(u8, &second, &fingerprint(&e)));
    const third = fingerprint(&e);
    e.source = "updates";
    try std.testing.expect(!std.mem.eql(u8, &third, &fingerprint(&e)));
}
