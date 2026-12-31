const std = @import("std");
const w = @import("wire.zig");
const c = w.c;
const io = @import("io.zig");
const net = @import("remote.zig");
const curl = net.curl;
const String = io.String;
const Z = io.Z;
const Job = struct { fd: c_int, r: *const net.Remote, name: String };
// libcurl multi delivers callbacks serially. A part is a transport detail,
// not an application; account for the retained prefix and all completed ranges.
const FileProgress = struct { received: usize, last: i64 = 0 };
const Part = struct {
    job: Job,
    h: net.Easy,
    start: usize,
    end: usize,
    pos: usize,
    ranged: bool,
    progress: *FileProgress,
    accepted: bool = false,
    failed: ?anyerror = null,
    fn write(data: [*]const u8, size: usize, n: usize, ctx: ?*anyopaque) callconv(.c) usize {
        const p: *Part = @ptrCast(@alignCast(ctx.?));
        p.consume(data[0 .. size * n]) catch |err| {
            p.failed = err;
            return 0;
        };
        return size * n;
    }
    fn consume(p: *Part, data: String) !void {
        const r = p.job.r;
        if (!p.accepted) {
            if (net.status(p.h) != @as(c_long, if (p.ranged) 206 else 200)) return error.Range;
            if (p.ranged) {
                var buf: [128]u8 = undefined;
                const expected = try std.fmt.bufPrint(&buf, "bytes {d}-{d}/{d}", .{ p.start, p.end - 1, r.length });
                if (!io.eq(net.header(p.h, "Content-Range"), expected)) return error.Range;
            }
            if (r.validator.len > 0 and !io.eq(r.validator, net.header(p.h, if (r.validator[0] == '"') "ETag" else "Last-Modified"))) return error.Stale;
            p.accepted = true;
        }
        if (p.end != 0 and data.len > p.end - p.pos) return error.Stale;
        try io.writeAt(p.job.fd, data, p.pos);
        p.pos += data.len;
        p.progress.received += data.len;
        var now: c.struct_timespec = undefined;
        _ = c.clock_gettime(c.CLOCK_MONOTONIC, &now);
        const ms = now.tv_sec * 1000 + @divTrunc(now.tv_nsec, 1_000_000);
        const total: usize = @intCast(@max(0, r.length));
        if (ms - p.progress.last >= 120 or p.progress.received == total) {
            try io.report(c.SX_PROGRESS, c.SX_DOWNLOADING, p.job.name, "下载中", p.progress.received, total);
            p.progress.last = ms;
        }
    }
};
// On interruption keep only the contiguous prefix. Later parts can finish first.
fn batch(job: Job, start: usize, end: usize, ranged: bool, progress: *FileProgress) !void {
    const count: usize = if (ranged and end - start >= 256 * 1024) 4 else 1;
    const multi = curl.curl_multi_init() orelse return error.Curl;
    defer _ = curl.curl_multi_cleanup(multi);
    var parts: [4]Part = undefined;
    var used: usize = 0;
    defer for (parts[0..used]) |p| {
        _ = curl.curl_multi_remove_handle(multi, p.h);
        curl.curl_easy_cleanup(p.h);
    };
    errdefer {
        var prefix = start;
        for (parts[0..used]) |p| if (p.start == prefix) {
            prefix = p.pos;
        };
        _ = c.ftruncate(job.fd, @intCast(prefix));
    }
    for (parts[0..count], 0..) |*p, i| {
        const first = start + (end - start) / count * i;
        const last = if (i + 1 == count) end else start + (end - start) / count * (i + 1);
        const h = try net.http(job.r.url);
        p.* = .{ .job = job, .h = h, .start = first, .pos = first, .end = last, .ranged = ranged, .progress = progress };
        used += 1;
        if (ranged) {
            var buf: [64]u8 = undefined;
            const range = try std.fmt.bufPrintZ(&buf, "{d}-{d}", .{ first, last - 1 });
            try net.set(h, curl.CURLOPT_RANGE, range.ptr);
        }
        try net.set(h, curl.CURLOPT_WRITEFUNCTION, &Part.write);
        try net.set(h, curl.CURLOPT_WRITEDATA, p);
        if (curl.curl_multi_add_handle(multi, h) != curl.CURLM_OK) return error.Curl;
    }
    var active: c_int = 1;
    while (active > 0) {
        try io.check();
        if (curl.curl_multi_perform(multi, &active) != curl.CURLM_OK) return error.Curl;
        for (parts[0..used]) |p| if (p.failed) |err| return err;
        var left: c_int = 0;
        while (curl.curl_multi_info_read(multi, &left)) |msg| {
            if (msg.*.msg == curl.CURLMSG_DONE and msg.*.data.result != curl.CURLE_OK) {
                try io.check();
                const code = net.status(msg.*.easy_handle.?);
                if (ranged and (code == 200 or code == 416)) return error.Range;
                return error.Network;
            }
        }
        if (active > 0 and curl.curl_multi_poll(multi, null, 0, 150, null) != curl.CURLM_OK) return error.Curl;
    }
    for (parts[0..used]) |p| if (!p.accepted or (p.end != 0 and p.pos != p.end)) return error.Network;
}
fn number(s: String) !usize {
    return std.fmt.parseInt(usize, s, 10) catch return error.Range;
}
const Rolling = struct {
    sum: u16 = 0,
    weighted: u16 = 0,

    fn init(bytes: String) Rolling {
        var r = Rolling{};
        for (bytes) |v| {
            r.sum +%= v;
            r.weighted +%= r.sum;
        }
        return r;
    }
    fn shift(r: *Rolling, out: u8, in: u8, block: usize) void {
        r.sum +%= @as(u16, in) -% out;
        r.weighted +%= r.sum -% @as(u16, @truncate(block * out));
    }
    fn key(r: Rolling, mask: u32) u32 {
        return ((@as(u32, r.sum) << 16) | r.weighted) & mask;
    }
};

fn bucket(key: u32, count: usize) usize {
    return ((key ^ (key >> 16)) *% 0x9e3779b1) & (count - 1);
}

// zsync's block hashes are reuse hints, not proof of integrity. Always verify
// the complete target against the manifest before publishing the file.
fn delta(job: Job, seed: Z) !void {
    const data = job.r.manifest;
    const end = std.mem.indexOf(u8, data, "\n\n") orelse return error.Range;
    const block = try number(net.field(data[0..end], "Blocksize:"));
    var lengths = std.mem.splitScalar(u8, net.field(data[0..end], "Hash-Lengths:"), ',');
    _ = lengths.next();
    const weak = try number(lengths.next() orelse return error.Range);
    const strong = try number(lengths.next() orelse return error.Range);
    if (block < 512 or block > 65536 or weak < 1 or weak > 4 or strong < 3 or strong > 16) return error.Range;
    const length: usize = @intCast(job.r.length);
    const blocks = (length - 1) / block + 1;
    const hashes = data[end + 2 ..];
    if (blocks > 1 << 20 or hashes.len != (weak + strong) * blocks) return error.Range;
    const fd = try io.open(seed);
    defer io.close(fd);
    const old = try io.size(fd);
    // A partially filled sparse delta is never a resumable contiguous prefix.
    errdefer _ = c.ftruncate(job.fd, 0);
    const allocator = std.heap.c_allocator;
    const heads = try allocator.alloc(u32, try std.math.ceilPowerOfTwo(usize, blocks));
    defer allocator.free(heads);
    const next = try allocator.alloc(u32, blocks);
    defer allocator.free(next);
    const matched = try allocator.alloc(bool, blocks);
    defer allocator.free(matched);
    @memset(heads, 0);
    @memset(matched, false);
    const mask = @as(u32, std.math.maxInt(u32)) >> @as(u5, @intCast(8 * (4 - weak)));
    for (0..blocks) |i| {
        const key = std.mem.readVarInt(u32, hashes[i * (weak + strong) ..][0..weak], .big);
        const slot = bucket(key, heads.len);
        next[i] = heads[slot];
        heads[slot] = @intCast(i + 1);
    }
    // Advance one byte on misses. Keep one block of lookahead so matches
    // crossing a read boundary survive, and pad the final window with zeroes.
    const stride = 65536;
    var buf: [2 * stride]u8 = undefined;
    var reused: usize = 0;
    var offset: usize = 0;
    var probes: usize = 0;
    while (offset < old and reused < length) {
        try io.check();
        const count = @min(stride, old - offset);
        const bytes = @min(count + block, old - offset);
        try io.readAt(fd, buf[0..bytes], offset);
        @memset(buf[bytes .. count + block], 0);
        var pos: usize = 0;
        var rolling = Rolling.init(buf[0..block]);
        while (pos < count) {
            const key = rolling.key(mask);
            var link = &heads[bucket(key, heads.len)];
            var hashed = false;
            var hash: [16]u8 = undefined;
            var hit = false;
            while (link.* != 0) {
                const i = link.* - 1;
                probes += 1;
                if (probes > old *| 8 +| blocks) return error.Range;
                const row = hashes[i * (weak + strong) ..];
                if (std.mem.readVarInt(u32, row[0..weak], .big) == key) {
                    if (!hashed and curl.MD4(buf[pos..].ptr, block, &hash) == null) return error.Range;
                    hashed = true;
                    if (io.eq(hash[0..strong], row[weak..][0..strong])) {
                        const off = @as(usize, i) * block;
                        const n = @min(block, length - off);
                        try io.writeAt(job.fd, buf[pos..][0..n], off);
                        reused += n;
                        matched[i] = true;
                        hit = true;
                        link.* = next[i];
                        continue;
                    }
                }
                link = &next[i];
            }
            if (hit) {
                pos += block;
                if (pos < count) rolling = Rolling.init(buf[pos..][0..block]);
            } else {
                rolling.shift(buf[pos], buf[pos + block], block);
                pos += 1;
            }
        }
        offset += pos;
    }
    var i: usize = 0;
    var progress = FileProgress{ .received = reused };
    var runs: usize = 0;
    while (i < blocks) {
        if (matched[i]) {
            i += 1;
            continue;
        }
        const first = i;
        while (i < blocks and !matched[i]) i += 1;
        runs += 1;
        if (runs > 128) return error.Range;
        try batch(job, first * block, @min(length, i * block), true, &progress);
    }
    if (reused > 0) try io.report(c.SX_LOG, c.SX_DOWNLOADING, job.name, "已复用旧版本中的相同数据块", reused, length);
}
fn transfer(job: Job, prefix: usize, seed: ?Z) !void {
    const length: usize = @intCast(@max(0, job.r.length));
    if (prefix == 0 and job.r.manifest.len != 0 and seed != null) return delta(job, seed.?);
    const stable = job.r.validator.len > 0 or job.r.sha1.len > 0 or job.r.sha256.len > 0;
    var progress = FileProgress{ .received = prefix };
    return batch(job, prefix, length, stable and (prefix != 0 or length >= 262144), &progress);
}
pub fn fetch(a: io.Alloc, name: String, r: *const net.Remote, path: Z, seed: ?Z) !io.File {
    try io.stage(c.SX_DOWNLOADING);
    const fd = c.open(path.ptr, c.O_RDWR | c.O_CREAT | c.O_NOFOLLOW | c.O_CLOEXEC, @as(c_uint, 0o600));
    if (fd < 0) return error.Create;
    defer io.close(fd);
    const job = Job{ .fd = fd, .name = name, .r = r };
    var prefix = try io.size(fd);
    if ((r.validator.len == 0 and r.sha1.len == 0 and r.sha256.len == 0) or r.length <= 0 or prefix >= r.length) prefix = 0;
    if (c.ftruncate(fd, @intCast(prefix)) != 0) return error.Write;
    var full = false;
    while (true) {
        if (full) {
            try io.stage(c.SX_DOWNLOADING);
            try io.report(c.SX_LOG, c.SX_DOWNLOADING, name, "改为下载完整文件", 0, 0);
            if (c.ftruncate(fd, 0) != 0) return error.Write;
            var progress = FileProgress{ .received = 0 };
            try batch(job, 0, @intCast(@max(0, r.length)), false, &progress);
        } else transfer(job, prefix, seed) catch |err| {
            if (err != error.Range) return err;
            full = true;
            continue;
        };
        if (c.fsync(fd) != 0) return error.Write;
        try io.stage(c.SX_VERIFYING);
        const file = io.digest(a, path, null, r.sha1) catch |err| {
            if (err != error.Checksum) return err;
            if (!full and (r.manifest.len != 0 or prefix != 0)) {
                full = true;
                continue;
            }
            try io.unlink(path);
            return err;
        };
        if (r.sha256.len != 0 and !std.ascii.eqlIgnoreCase(r.sha256, file.sha)) {
            if (!full and prefix != 0) {
                full = true;
                continue;
            }
            try io.unlink(path);
            return error.Checksum;
        }
        return file;
    }
}
