const std = @import("std");
const io = @import("io.zig");
const c = @import("wire.zig").c;
const Z = io.Z;

// All renames and backups are siblings, including on custom image volumes.
// Only the marker lives in the registry. Never copy image payloads to it.
const Entry = struct { path: io.String, existed: bool, remove: bool };

fn exists(path: Z) !bool {
    var st: c.struct_stat = undefined;
    const rc = c.lstat(path.ptr, &st);
    if (rc != 0) return if (std.c.errno(rc) == .NOENT) false else error.Open;
    const kind = st.st_mode & c.S_IFMT;
    if (kind != c.S_IFREG and kind != c.S_IFLNK) return error.InvalidFile;
    return true;
}

fn syncParent(a: io.Alloc, path: Z) !void {
    const dir = try io.z(a, std.fs.path.dirname(path) orelse return error.InvalidDirectory);
    const fd = c.open(dir.ptr, c.O_DIRECTORY | c.O_CLOEXEC | c.O_RDONLY | c.O_NOFOLLOW);
    if (fd < 0) return error.Open;
    defer io.close(fd);
    if (c.fsync(fd) != 0) return error.Write;
}

pub const Batch = struct {
    a: io.Alloc,
    pending: Z,
    committed: Z,
    entries: std.ArrayList(Entry) = .empty,

    pub fn init(a: io.Alloc, registry: Z) !Batch {
        return .{ .a = a, .pending = try io.fmt(a, "{s}/.pending", .{registry}), .committed = try io.fmt(a, "{s}/.committed", .{registry}) };
    }

    fn sibling(b: Batch, path: io.String, comptime suffix: io.String) !Z {
        return io.fmt(b.a, "{s}.silex-" ++ suffix, .{path});
    }

    pub fn replace(b: *Batch, path: Z) !Z {
        const temp = try b.sibling(path, "next");
        try io.unlink(temp);
        try b.entries.append(b.a, .{ .path = path, .existed = try exists(path), .remove = false });
        return temp;
    }

    pub fn remove(b: *Batch, path: Z) !void {
        if (try exists(path)) try b.entries.append(b.a, .{ .path = path, .existed = true, .remove = true });
    }

    pub fn discardStaging(b: Batch) void {
        for (b.entries.items) |e| if (!e.remove) {
            io.unlink(b.sibling(e.path, "next") catch continue) catch {};
        };
    }

    // Both a crash during publication and a crash during rollback are replayable.
    // A missing backup of a pre-existing file means it was never replaced or
    // was already restored. Cleanup of committed files must never undo them.
    fn finish(b: Batch, entries: []const Entry, committed: bool) !void {
        var it = std.mem.reverseIterator(entries);
        while (it.next()) |e| {
            const path = try io.z(b.a, e.path);
            const backup = try b.sibling(path, "old");
            if (!committed) {
                if (!e.existed) {
                    try io.unlink(path);
                } else if (try exists(backup)) {
                    try io.rename(backup, path);
                }
            }
            if (e.existed) try io.unlink(backup);
            if (!e.remove) try io.unlink(try b.sibling(path, "next"));
            try syncParent(b.a, path);
        }
        try io.unlink(if (committed) b.committed else b.pending);
        try syncParent(b.a, b.pending);
    }

    pub fn recover(b: Batch) !void {
        for ([_]bool{ true, false }) |committed| {
            const path = if (committed) b.committed else b.pending;
            const data = io.readFile(b.a, path, 128 << 20) catch |err| if (err == error.NotFound) continue else return err;
            const entries = try std.json.parseFromSliceLeaky([]Entry, b.a, data, .{});
            try b.finish(entries, committed);
        }
    }

    fn publish(b: Batch) !void {
        try syncParent(b.a, b.pending);
        for (b.entries.items) |e| {
            const path = try io.z(b.a, e.path);
            if (e.existed) {
                const backup = try b.sibling(path, "old");
                if (c.link(path.ptr, backup.ptr) != 0) return error.Link;
                try syncParent(b.a, path);
            }
            if (e.remove) try io.unlink(path) else try io.rename(try b.sibling(path, "next"), path);
            try syncParent(b.a, path);
        }
        try io.rename(b.pending, b.committed);
    }

    pub fn commit(b: Batch) !void {
        for (b.entries.items) |e| {
            if (e.existed and try exists(try b.sibling(e.path, "old"))) return error.Busy;
        }
        try io.atomic(b.a, b.pending, try std.json.Stringify.valueAlloc(b.a, b.entries.items, .{}));
        b.publish() catch |err| {
            b.finish(b.entries.items, false) catch return error.RecoveryPending;
            return err;
        };
        // The visible batch is committed. A cleanup failure is not a failed
        // installation; keep the marker and retry on the next locked open.
        tryCleanup: {
            syncParent(b.a, b.committed) catch break :tryCleanup;
            b.finish(b.entries.items, true) catch break :tryCleanup;
            return;
        }
        io.report(c.SX_LOG, c.SX_FINALIZING, "AppImage", "变更已生效，下次打开时将继续清理备份", 0, 0) catch {};
    }
};

test "publication failure after a removal and replacement restores both" {
    var arena = std.heap.ArenaAllocator.init(std.testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var name = "/tmp/silex-batch-XXXXXX".*;
    const dir = std.mem.span(c.mkdtemp(&name) orelse return error.Create);
    defer _ = c.rmdir(dir.ptr);
    var batch = try Batch.init(a, dir);
    const first = try io.fmt(a, "{s}/first", .{dir});
    const second = try io.fmt(a, "{s}/second", .{dir});
    defer io.unlink(first) catch {};
    defer io.unlink(second) catch {};
    try io.atomic(a, first, "old");
    try io.atomic(a, second, "kept");
    try batch.remove(first);
    try io.atomic(a, try batch.replace(second), "new");
    _ = try batch.replace(try io.fmt(a, "{s}/missing", .{dir}));
    try std.testing.expectError(error.Rename, batch.commit());
    try std.testing.expectEqualStrings("old", try io.readFile(a, first, 10));
    try std.testing.expectEqualStrings("kept", try io.readFile(a, second, 10));
    try std.testing.expect(!try exists(batch.pending));
}
