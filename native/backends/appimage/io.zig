const std = @import("std");
const w = @import("wire.zig");
const c = w.c;
pub const Z = [:0]const u8;
pub const String = []const u8;
pub const Alloc = std.mem.Allocator;
pub const Sha = std.crypto.hash.sha2.Sha256;
pub fn eq(a: String, b: String) bool {
    return std.mem.eql(u8, a, b);
}
pub fn fmt(a: Alloc, comptime format: String, args: anytype) !Z {
    return std.fmt.allocPrintSentinel(a, format, args, 0);
}
pub fn z(a: Alloc, s: String) !Z {
    if (std.mem.indexOfScalar(u8, s, 0) != null) return error.InvalidString;
    return a.dupeSentinel(u8, s, 0);
}
pub fn hex(a: Alloc, data: String) !Z {
    var hash: [32]u8 = undefined;
    Sha.hash(data, &hash, .{});
    return z(a, &std.fmt.bytesToHex(hash, .lower));
}
pub fn check() !void {
    var b: u8 = 0;
    if (c.recv(3, &b, 1, c.MSG_PEEK | c.MSG_DONTWAIT) == 0) return error.Cancelled;
}
pub fn send(e: *const w.Event) !void {
    if (!w.send(3, e)) return error.Cancelled;
}
pub fn report(kind: u32, phase: u32, name: String, message: String, current: u64, total: u64) !void {
    var e = w.Event{ .kind = kind, .stage = phase, .flags = if (phase == c.SX_DOWNLOADING or phase == c.SX_VERIFYING) c.SX_CANCELLABLE else 0, .current = current, .total = total };
    try w.put(&e.name, name);
    try w.put(&e.message, message);
    try send(&e);
}
pub fn stage(next: u32) !void {
    try report(c.SX_STAGE, next, "", "", 0, 0);
    try check();
}
pub fn mkdir(path: Z) !void {
    if (path.len == 0 or path[0] != '/' or path.len >= 4096) return error.InvalidDirectory;
    var buf: [4096]u8 = undefined;
    @memcpy(buf[0..path.len], path);
    buf[path.len] = 0;
    for (1..path.len + 1) |i| {
        if (buf[i] != '/' and buf[i] != 0) continue;
        buf[i] = 0;
        if (c.mkdir(&buf, 0o700) != 0) {
            var st: c.struct_stat = undefined;
            if (c.lstat(&buf, &st) != 0 or (st.st_mode & c.S_IFMT) != c.S_IFDIR) return error.InvalidDirectory;
        }
        buf[i] = '/';
    }
}
pub fn close(fd: c_int) void {
    _ = c.close(fd);
}
pub fn open(path: Z) !c_int {
    const fd = c.open(path.ptr, c.O_RDONLY | c.O_NOFOLLOW | c.O_CLOEXEC | c.O_NONBLOCK);
    if (fd < 0) return if (std.c.errno(fd) == .NOENT) error.NotFound else error.Open;
    errdefer close(fd);
    _ = try size(fd);
    return fd;
}
pub fn size(fd: c_int) !usize {
    var st: c.struct_stat = undefined;
    if (c.fstat(fd, &st) != 0 or (st.st_mode & c.S_IFMT) != c.S_IFREG or st.st_size < 0) return error.InvalidFile;
    return @intCast(st.st_size);
}
pub fn readAt(fd: c_int, dest: []u8, offset: usize) !void {
    var n: usize = 0;
    while (n < dest.len) {
        const rc = c.pread(fd, dest.ptr + n, dest.len - n, @intCast(offset + n));
        if (rc <= 0) return error.Read;
        n += @intCast(rc);
    }
}
pub fn readFile(a: Alloc, path: Z, limit: usize) !String {
    const fd = try open(path);
    defer close(fd);
    const n = try size(fd);
    if (n > limit) return error.TooLarge;
    const data = try a.alloc(u8, n);
    try readAt(fd, data, 0);
    return data;
}
pub fn writeAt(fd: c_int, data: String, offset: usize) !void {
    var n: usize = 0;
    while (n < data.len) {
        const rc = c.pwrite(fd, data.ptr + n, data.len - n, @intCast(offset + n));
        if (rc <= 0) return error.Write;
        n += @intCast(rc);
    }
}
pub fn rename(from: Z, to: Z) !void {
    if (c.rename(from.ptr, to.ptr) != 0) return error.Rename;
}
pub fn unlink(path: Z) !void {
    const rc = c.unlink(path.ptr);
    if (rc != 0 and std.c.errno(rc) != .NOENT) return error.Unlink;
}
pub fn atomic(a: Alloc, path: Z, data: String) !void {
    const tmp = try fmt(a, "{s}.XXXXXX", .{path});
    const fd = c.mkstemp(@constCast(tmp.ptr));
    if (fd < 0) return error.Create;
    defer close(fd);
    errdefer unlink(tmp) catch {};
    try writeAt(fd, data, 0);
    if (c.fsync(fd) != 0) return error.Write;
    try rename(tmp, path);
}
pub const File = struct { sha: String, bytes: usize };
// Hash each chunk as it is read. Optionally stage a private copy of a local import.
pub fn digest(a: Alloc, path: Z, dest: ?Z, sha1: String) !File {
    const fd = try open(path);
    defer close(fd);
    const out = if (dest) |p| c.open(p.ptr, c.O_WRONLY | c.O_CREAT | c.O_EXCL | c.O_CLOEXEC, @as(c_uint, 0o600)) else -1;
    if (dest != null and out < 0) return error.Create;
    defer if (out >= 0) close(out);
    var sha = Sha.init(.{});
    var control = std.crypto.hash.Sha1.init(.{});
    var buf: [65536]u8 = undefined;
    var pos: usize = 0;
    while (true) {
        try check();
        const n = c.read(fd, &buf, buf.len);
        if (n < 0) return error.Read;
        if (n == 0) break;
        const chunk = buf[0..@intCast(n)];
        sha.update(chunk);
        if (sha1.len != 0) control.update(chunk);
        if (out >= 0) try writeAt(out, chunk, pos);
        pos += chunk.len;
    }
    if (out >= 0 and c.fsync(out) != 0) return error.Write;
    if (sha1.len != 0 and !std.ascii.eqlIgnoreCase(sha1, &std.fmt.bytesToHex(control.finalResult(), .lower))) return error.Checksum;
    return .{ .sha = try z(a, &std.fmt.bytesToHex(sha.finalResult(), .lower)), .bytes = pos };
}
