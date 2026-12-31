const std = @import("std");
pub const c = @cImport({
    @cDefine("_GNU_SOURCE", "1");
    @cInclude("silex.h");
    @cInclude("sys/socket.h");
    @cInclude("unistd.h");
    @cInclude("stdlib.h");
    @cInclude("string.h");
    @cInclude("errno.h");
    @cInclude("spawn.h");
    @cInclude("sys/wait.h");
    @cInclude("dlfcn.h");
    @cInclude("poll.h");
    @cInclude("sys/file.h");
    @cInclude("fcntl.h");
    @cInclude("sys/stat.h");
    @cInclude("stdio.h");
    @cInclude("dirent.h");
    @cInclude("elf.h");
    @cInclude("signal.h");
    @cInclude("sys/resource.h");
    @cInclude("fnmatch.h");
    @cInclude("time.h");
});

pub const Op = enum(u32) { query, prepare, execute };
pub const Header = extern struct { op: Op, count: u32 };
pub const Request = extern struct {
    action: u32,
    name: [256]u8 = @splat(0),
    version: [256]u8 = @splat(0),
    source: [4096]u8 = @splat(0),
    options: [16384]u8 = @splat(0),
    expected: [65]u8 = @splat(0),
};
pub const Event = extern struct {
    kind: u32,
    action: u32 = 0,
    stage: u32 = 0,
    flags: u32 = 0,
    code: i32 = 0,
    download: i64 = c.SX_SIZE_UNKNOWN,
    disk: i64 = c.SX_SIZE_UNKNOWN,
    current: u64 = 0,
    total: u64 = 0,
    name: [256]u8 = @splat(0),
    before: [256]u8 = @splat(0),
    after: [256]u8 = @splat(0),
    source: [4096]u8 = @splat(0),
    message: [4096]u8 = @splat(0),
    digest: [65]u8 = @splat(0),
};
pub fn put(buf: []u8, text: []const u8) !void {
    if (text.len >= buf.len or std.mem.indexOfScalar(u8, text, 0) != null or !std.unicode.utf8ValidateSlice(text)) return error.InvalidString;
    @memcpy(buf[0..text.len], text);
    buf[text.len] = 0;
}
pub fn str(ptr: [*c]const u8) []const u8 {
    return if (ptr == null) "" else std.mem.span(ptr);
}
pub fn send(fd: c_int, data: anytype) bool {
    const size = @sizeOf(@TypeOf(data.*));
    while (true) {
        const n = c.send(fd, data, size, c.MSG_NOSIGNAL);
        if (n >= 0 or std.c.errno(n) != .INTR) return n == size;
    }
}
pub fn recv(fd: c_int, data: anytype) bool {
    const size = @sizeOf(@TypeOf(data.*));
    while (true) {
        const n = c.recv(fd, data, size, c.MSG_TRUNC);
        if (n >= 0 or std.c.errno(n) != .INTR) return n == size;
    }
}
