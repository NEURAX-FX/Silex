const std = @import("std");
const w = @import("wire.zig");
const io = @import("io.zig");
const lifecycle = @import("lifecycle.zig");
const c = w.c;
fn run(a: io.Alloc) !void {
    var header: w.Header = undefined;
    if (!w.recv(3, &header) or header.count == 0 or header.count > 256) return error.InvalidRequest;
    const requests = try a.alloc(w.Request, header.count);
    for (requests) |*r| if (!w.recv(3, r)) return error.InvalidRequest;
    const paths = try lifecycle.Store.init(a);
    var batch = try @import("batch.zig").Batch.init(a, paths.registry);
    const execute = header.op == .execute;
    const lock = try paths.lock(a, execute);
    defer io.close(lock);
    if (execute or c.access(batch.pending.ptr, c.F_OK) == 0 or c.access(batch.committed.ptr, c.F_OK) == 0) {
        if (!execute and c.flock(lock, c.LOCK_EX | c.LOCK_NB) != 0) return error.Busy;
        batch.recover() catch return error.RecoveryPending;
    }
    if (header.op == .query) return lifecycle.query(a, paths, &requests[0]);
    // Check the whole group under the writer lock before changing the first app.
    const plans = try a.alloc(lifecycle.Plan, header.count);
    for (requests, plans) |*r, *p| {
        try io.check();
        p.* = try lifecycle.Plan.prepare(a, paths, r, execute);
    }
    if (!execute) return;
    defer batch.discardStaging();
    for (plans, 0..) |p, index| {
        try io.check();
        try p.stage(&batch);
        try io.report(c.SX_PROGRESS, c.SX_VERIFYING, p.app.id, "已准备", index + 1, plans.len);
    }
    try io.stage(c.SX_EXECUTING);
    try batch.commit();
    io.stage(c.SX_FINALIZING) catch {};
    for (plans) |p| if (p.input == .remove) {
        _ = c.rmdir(p.app.dir.ptr);
    };
}
fn failure(err: anyerror) i32 {
    const code: i32 = switch (err) {
        error.Cancelled => return c.SX_CANCELLED,
        error.Busy => c.SX_BUSY,
        error.Stale => c.SX_STALE,
        error.Network => c.SX_UNAVAILABLE,
        else => c.SX_ERROR,
    };
    const message = switch (err) {
        error.InvalidId => "应用标识只能包含字母、数字、点、加号、横线和下划线",
        error.InsecureUrl => "请使用 HTTPS 下载地址",
        error.InvalidImage, error.InvalidDesktopEntry, error.Read => "无法读取 AppImage 或其桌面入口",
        error.Checksum => "文件校验失败，未替换当前版本",
        error.NotFound => "找不到指定的文件",
        error.Network => "无法下载文件，请检查地址和网络连接",
        error.NoMatchingRelease => "未找到匹配的发布版本",
        error.NoHistory => "没有可切换的历史版本",
        error.AlreadyInstalled => "该应用已安装，请选择更新",
        error.InvalidDirectory => "请检查安装目录和历史版本数量",
        error.Busy => "另一个任务正在修改应用",
        error.RecoveryPending => "上次变更尚未恢复，请检查安装目录是否可写后重试",
        else => @errorName(err),
    };
    io.report(c.SX_PROBLEM, c.SX_FAILED, "AppImage", message, 0, 0) catch {};
    return code;
}
pub fn main() void {
    _ = c.fcntl(3, c.F_SETFD, c.FD_CLOEXEC);
    var arena = std.heap.ArenaAllocator.init(std.heap.c_allocator);
    defer arena.deinit();
    var status: i32 = c.SX_OK;
    run(arena.allocator()) catch |err| {
        status = failure(err);
    };
    _ = w.send(3, &w.Event{ .kind = c.SX_RESULT, .code = status });
}
