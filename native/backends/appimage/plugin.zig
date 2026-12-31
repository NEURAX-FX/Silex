const std = @import("std");
const w = @import("wire.zig");
const c = w.c;
const Ptr = ?*anyopaque;
const Host = [*c]const c.sx_host;
const alloc = std.heap.c_allocator;
const Plan = struct { requests: []w.Request };
fn workerPath(buf: []u8) ![:0]const u8 {
    if (c.getenv("SILEX_APPIMAGE_WORKER")) |path| return std.mem.span(path);
    var info: c.Dl_info = undefined;
    if (c.dladdr(@ptrCast(&api), &info) == 0) return error.NotFound;
    const dir = std.fs.path.dirname(w.str(info.dli_fname)) orelse return error.NotFound;
    return std.fmt.bufPrintZ(buf, "{s}/../bin/silex-appimage-worker", .{dir});
}
fn invoke(op: w.Op, requests: []w.Request, host: Host) i32 {
    var path: [4096]u8 = undefined;
    const exe = workerPath(&path) catch return c.SX_UNAVAILABLE;
    if (exe.len == 0 or exe[0] != '/') return c.SX_INVALID;
    var sockets: [2]c_int = undefined;
    if (c.socketpair(c.AF_UNIX, c.SOCK_SEQPACKET | c.SOCK_CLOEXEC, 0, &sockets) != 0) return c.SX_ERROR;
    const fd = sockets[0];
    var child: c.pid_t = 0;
    defer {
        _ = c.close(fd);
        if (child > 0) {
            while (true) {
                const status = c.waitpid(child, null, 0);
                if (status >= 0 or std.c.errno(status) != .INTR) break;
            }
        }
    }
    {
        defer _ = c.close(sockets[1]);
        var actions: c.posix_spawn_file_actions_t = undefined;
        if (c.posix_spawn_file_actions_init(&actions) != 0) return c.SX_ERROR;
        defer _ = c.posix_spawn_file_actions_destroy(&actions);
        if (c.posix_spawn_file_actions_adddup2(&actions, sockets[1], 3) != 0 or c.posix_spawn_file_actions_addclosefrom_np(&actions, 4) != 0) return c.SX_ERROR;
        var argv = [_][*c]u8{ @constCast(exe.ptr), null };
        if (c.posix_spawn(&child, exe.ptr, &actions, null, &argv, c.environ) != 0) return c.SX_UNAVAILABLE;
    }
    if (!w.send(fd, &w.Header{ .op = op, .count = @intCast(requests.len) })) return c.SX_ERROR;
    for (requests) |*r| if (!w.send(fd, r)) return c.SX_ERROR;
    var index: usize = 0;
    var stopped = false;
    while (true) {
        var poll = c.pollfd{ .fd = fd, .events = c.POLLIN, .revents = 0 };
        const n = c.poll(&poll, 1, 150);
        if (n < 0 and std.c.errno(n) != .INTR) return c.SX_ERROR;
        if (!stopped and host.*.cancelled.?(host.*.ctx) != 0) {
            _ = c.shutdown(fd, c.SHUT_WR);
            stopped = true;
        }
        if (n <= 0) continue;
        var event: w.Event = undefined;
        if (!w.recv(fd, &event)) return if (stopped) c.SX_CANCELLED else c.SX_ERROR;
        if (event.kind == c.SX_RESULT) return event.code;
        if (event.kind == c.SX_CHANGE) {
            if (index >= requests.len) return c.SX_INVALID;
            requests[index].expected = event.digest;
            index += 1;
        }
        host.*.emit.?(host.*.ctx, &c.sx_event{ .size = @sizeOf(c.sx_event), .kind = event.kind, .action = event.action, .stage = event.stage, .flags = event.flags, .code = event.code, .name = &event.name, .before = &event.before, .after = &event.after, .source = &event.source, .message = &event.message, .download = event.download, .disk = event.disk, .current = event.current, .total = event.total });
    }
}
fn open(out: [*c]Ptr, _: [*c]const u8, _: Host) callconv(.c) i32 {
    out.* = null;
    return c.SX_OK;
}
fn close(_: Ptr) callconv(.c) void {}
fn query(_: Ptr, kind: u32, name: [*c]const u8, h: Host) callconv(.c) i32 {
    if (kind == c.SX_REPOS) return c.SX_UNSUPPORTED;
    var r = [_]w.Request{.{ .action = kind }};
    w.put(&r[0].name, w.str(name)) catch return c.SX_INVALID;
    return invoke(.query, &r, h);
}
fn prepare(_: Ptr, req: [*c]const c.sx_request, count: usize, h: Host, out: [*c]Ptr) callconv(.c) i32 {
    if (count > 256) return c.SX_INVALID;
    const p = alloc.create(Plan) catch return c.SX_ERROR;
    p.requests = alloc.alloc(w.Request, count) catch {
        alloc.destroy(p);
        return c.SX_ERROR;
    };
    out.* = p;
    for (req[0..count], p.requests) |r, *dest| {
        dest.* = .{ .action = r.action };
        inline for (.{ "name", "version", "source", "options" }) |key| w.put(&@field(dest, key), w.str(@field(r, key))) catch return c.SX_INVALID;
    }
    return invoke(.prepare, p.requests, h);
}
fn execute(_: Ptr, plan: Ptr, h: Host) callconv(.c) i32 {
    const p: *Plan = @ptrCast(@alignCast(plan.?));
    return invoke(.execute, p.requests, h);
}
fn destroy(_: Ptr, plan: Ptr) callconv(.c) void {
    const p: *Plan = @ptrCast(@alignCast(plan.?));
    alloc.free(p.requests);
    alloc.destroy(p);
}
const api = c.sx_backend{ .size = @sizeOf(c.sx_backend), .abi = c.SX_ABI, .id = "appimage", .capabilities = 0x7e | c.SX_CAP_LOCAL | c.SX_CAP_URL | c.SX_CAP_DELTA | c.SX_CAP_UPDATES, .open = open, .close = close, .query = query, .prepare = prepare, .execute = execute, .destroy_plan = destroy };
export fn silex_backend(abi: u32, size: u32) [*c]const c.sx_backend {
    return if (abi >> 16 == c.SX_ABI >> 16 and size >= @sizeOf(c.sx_host)) &api else null;
}
