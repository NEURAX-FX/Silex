const std = @import("std");
const w = @import("wire.zig");
const c = w.c;
const io = @import("io.zig");
const String = io.String;
const Z = io.Z;
const archive = @cImport({
    @cDefine("_GNU_SOURCE", "1");
    @cInclude("archive.h");
    @cInclude("archive_entry.h");
    @cInclude("sys/mman.h");
});
const Icon = struct { batch: *@import("batch.zig").Batch, path: Z };
pub const Metadata = struct { name: String = "", comment: String = "", version: String = "", icon: String = "", update: String = "" };
fn sections(comptime Header: type, comptime Section: type, fd: c_int, length: usize, update: []u8) !usize {
    var h: Header = undefined;
    try io.readAt(fd, std.mem.asBytes(&h), 0);
    const stride = @sizeOf(Section);
    const base: usize = h.e_shoff;
    if (h.e_shentsize != stride or h.e_shstrndx >= h.e_shnum or base > length or @as(usize, h.e_shnum) * stride > length - base) return error.InvalidImage;
    var names: Section = undefined;
    try io.readAt(fd, std.mem.asBytes(&names), base + @as(usize, h.e_shstrndx) * stride);
    if (names.sh_offset > length or names.sh_size > length - names.sh_offset) return error.InvalidImage;
    for (0..h.e_shnum) |i| {
        var s: Section = undefined;
        try io.readAt(fd, std.mem.asBytes(&s), base + i * stride);
        var name: [10]u8 = undefined;
        if (s.sh_name > names.sh_size or names.sh_size - s.sh_name < name.len) continue;
        try io.readAt(fd, &name, @as(usize, names.sh_offset) + s.sh_name);
        if (!io.eq(&name, ".upd_info\x00")) continue;
        if (s.sh_offset > length or s.sh_size > length - s.sh_offset) return error.InvalidImage;
        try io.readAt(fd, update[0..@min(s.sh_size, update.len)], s.sh_offset);
        break;
    }
    return base + @as(usize, h.e_shnum) * stride;
}
// Only stream individual entries to stdout. No paths or symlinks from the
// archive are ever materialized on the host, nor is the ELF runtime invoked.
fn isoEntry(path: Z, file: Z, buf: []u8) String {
    const reader = archive.archive_read_new() orelse return "";
    defer _ = archive.archive_read_free(reader);
    if (archive.archive_read_support_format_iso9660(reader) != archive.ARCHIVE_OK or
        archive.archive_read_open_filename(reader, path.ptr, 65536) != archive.ARCHIVE_OK) return "";
    var item: ?*archive.struct_archive_entry = null;
    while (archive.archive_read_next_header(reader, &item) == archive.ARCHIVE_OK) {
        const name = archive.archive_entry_pathname(item) orelse continue;
        if (archive.archive_entry_filetype(item) != c.S_IFREG or c.fnmatch(file.ptr, name, c.FNM_PATHNAME) != 0) continue;
        const length = archive.archive_entry_size(item);
        if (length <= 0 or length >= buf.len) return "";
        const n = archive.archive_read_data(reader, buf.ptr, @intCast(length));
        return if (n == length) buf[0..@intCast(n)] else "";
    }
    return "";
}

// Supply SVG on stdin so the renderer has no base directory to resolve
// external references against. Only a bounded PNG can leave the subprocess.
fn raster(svg: String, buf: []u8) String {
    const fd = archive.memfd_create("silex-icon", archive.MFD_CLOEXEC);
    if (fd < 0) return "";
    defer io.close(fd);
    io.writeAt(fd, svg, 0) catch return "";
    return subprocess("", "", "", buf, fd);
}
fn entry(path: Z, offset: ?Z, file: Z, buf: []u8) String {
    if (offset) |pos| return subprocess(path, pos, file, buf, -1);
    return isoEntry(path, file, buf);
}
fn subprocess(path: Z, offset: Z, file: Z, buf: []u8, svg: c_int) String {
    var pipe: [2]c_int = undefined;
    if (c.pipe2(&pipe, c.O_CLOEXEC) != 0) return "";
    const child = c.fork();
    if (child == 0) {
        const limit = c.struct_rlimit{ .rlim_cur = 192 << 20, .rlim_max = 192 << 20 };
        if (c.setrlimit(c.RLIMIT_AS, &limit) != 0 or c.dup2(pipe[1], 1) < 0) c._exit(1);
        _ = c.alarm(10);
        _ = c.dup2(c.open("/dev/null", c.O_WRONLY), 2);
        if (svg >= 0 and c.dup2(svg, 0) < 0) c._exit(1);
        _ = c.close_range(3, std.math.maxInt(c_uint), 0);
        if (svg >= 0) {
            _ = c.execl("/usr/bin/rsvg-convert", "rsvg-convert", "-a", "-w", "256", "-h", "256", @as(?*anyopaque, null));
        } else {
            // The combined -mem option is unavailable on squashfs-tools 4.6.
            _ = c.execl("/usr/bin/unsquashfs", "unsquashfs", "-processors", "1", "-data-queue", "4", "-frag-queue", "4", "-offset", offset.ptr, "-cat", path.ptr, file.ptr, @as(?*anyopaque, null));
        }
        c._exit(127);
    }
    io.close(pipe[1]);
    var n: usize = 0;
    while (child > 0 and n < buf.len) {
        const r = c.read(pipe[0], buf.ptr + n, buf.len - n);
        if (r <= 0) break;
        n += @intCast(r);
    }
    io.close(pipe[0]);
    var status: c_int = 0;
    if (child < 0 or c.waitpid(child, &status, 0) != child or status != 0 or n == buf.len) return "";
    return buf[0..n];
}
pub fn extract(a: io.Alloc, path: Z, icon_path: ?Icon) !Metadata {
    const fd = try io.open(path);
    defer io.close(fd);
    var id: [16]u8 = undefined;
    try io.readAt(fd, &id, 0);
    if (!io.eq(id[0..4], "\x7fELF") or !io.eq(id[8..10], "AI") or id[c.EI_DATA] != c.ELFDATA2LSB) return error.InvalidImage;
    var update: [4096]u8 = @splat(0);
    const length = try io.size(fd);
    var pos: ?Z = null;
    switch (id[10]) {
        1 => {
            try io.readAt(fd, id[0..5], 32769);
            if (!io.eq(id[0..5], "CD001")) return error.InvalidImage;
        },
        2 => {
            const offset = switch (id[c.EI_CLASS]) {
                c.ELFCLASS32 => try sections(c.Elf32_Ehdr, c.Elf32_Shdr, fd, length, &update),
                c.ELFCLASS64 => try sections(c.Elf64_Ehdr, c.Elf64_Shdr, fd, length, &update),
                else => return error.InvalidImage,
            };
            try io.readAt(fd, id[0..4], offset);
            if (!io.eq(id[0..4], "hsqs")) return error.InvalidImage;
            pos = try io.fmt(a, "{d}", .{offset});
        },
        else => return error.InvalidImage,
    }
    var buf: [65536]u8 = undefined;
    const data = entry(path, pos, "*.desktop", &buf);
    var meta = Metadata{};
    const info = std.mem.sliceTo(&update, 0);
    if (info.len < update.len and std.unicode.utf8ValidateSlice(info)) meta.update = try a.dupe(u8, std.mem.trim(u8, info, " \r\n"));
    var lines = std.mem.tokenizeAny(u8, data, "\r\n");
    var group = false;
    while (lines.next()) |line| {
        if (line[0] == '[') {
            if (group) break;
            group = io.eq(line, "[Desktop Entry]");
            continue;
        }
        if (!group or line.len > 1024 or !std.unicode.utf8ValidateSlice(line) or std.mem.indexOfAny(u8, line, "\x00\t\\") != null) continue;
        inline for (.{ "Name=", "Comment=", "Icon=", "X-AppImage-Version=" }, .{ "name", "comment", "icon", "version" }) |prefix, key| {
            if (std.mem.startsWith(u8, line, prefix)) @field(meta, key) = try a.dupe(u8, line[prefix.len..]);
        }
    }
    if (meta.name.len == 0) return error.InvalidDesktopEntry;
    if (icon_path) |target| {
        const bytes = try std.heap.c_allocator.alloc(u8, 2 << 20);
        defer std.heap.c_allocator.free(bytes);
        const icon = meta.icon;
        meta.icon = "";
        const valid = icon.len != 0 and std.mem.indexOfAny(u8, icon, "/\\*?[]") == null and icon[0] != '.';
        const base = if (std.mem.endsWith(u8, icon, ".png") or std.mem.endsWith(u8, icon, ".svg")) icon[0 .. icon.len - 4] else icon;
        for ([_]String{ ".DirIcon", "{s}.png", "{s}.svg", "usr/share/icons/hicolor/scalable/apps/{s}.svg", "usr/share/icons/hicolor/*/apps/{s}.png", "usr/share/pixmaps/{s}.png" }, 0..) |pattern, i| {
            if (i != 0 and !valid) break;
            const name = try std.mem.replaceOwned(u8, a, pattern, "{s}", base);
            var png = entry(path, pos, try io.z(a, name), bytes);
            if (std.mem.indexOf(u8, png[0..@min(png.len, 4096)], "<svg") != null) png = raster(png, bytes);
            if (png.len < 24 or !std.mem.startsWith(u8, png, "\x89PNG\r\n\x1a\n") or !io.eq(png[12..16], "IHDR")) continue;
            const width = std.mem.readInt(u32, png[16..20], .big);
            const height = std.mem.readInt(u32, png[20..24], .big);
            if (width == 0 or height == 0 or width > 2048 or height > 2048) continue;
            try io.atomic(a, try target.batch.replace(target.path), png);
            meta.icon = target.path;
            break;
        }
    }
    return meta;
}
