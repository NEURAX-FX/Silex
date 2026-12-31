const std = @import("std");
const io = @import("io.zig");
const w = @import("wire.zig");
const String = io.String;
const Z = io.Z;
const Alloc = io.Alloc;
pub const curl = @cImport({
    @cDefine("CURL_DISABLE_TYPECHECK", "1");
    @cInclude("curl/curl.h");
    @cInclude("openssl/md4.h");
});
pub const Easy = *curl.CURL;
pub const Options = struct {
    directory: String = "",
    desktop: bool = true,
    retain: u8 = 2,
    update: String = "",
    github: String = "",
    tag: String = "latest",
    asset: String = "",
    arch: String = "",
    version: String = "",
    sha256: String = "",
};
pub const Remote = struct {
    url: Z,
    version: String = "",
    validator: String = "",
    generated_version: bool = false,
    length: i64 = -1,
    sha1: String = "",
    manifest: String = "",
    sha256: String = "",
};
fn progress(_: ?*anyopaque, _: i64, _: i64, _: i64, _: i64) callconv(.c) c_int {
    io.check() catch return 1;
    return 0;
}
pub fn set(h: Easy, opt: curl.CURLoption, value: anytype) !void {
    if (curl.curl_easy_setopt(h, opt, value) != curl.CURLE_OK) return error.CurlOption;
}
pub fn http(url: Z) !Easy {
    const local = std.mem.startsWith(u8, url, "http://127.0.0.1:") or std.mem.startsWith(u8, url, "http://localhost:") or std.mem.startsWith(u8, url, "http://[::1]:");
    if (!local and !std.mem.startsWith(u8, url, "https://")) return error.InsecureUrl;
    if (std.mem.indexOfAny(u8, url, "\r\n\x00@") != null) return error.InvalidUrl;
    const h = curl.curl_easy_init() orelse return error.Curl;
    errdefer curl.curl_easy_cleanup(h);
    const protocols: [*:0]const u8 = if (local) "http,https" else "https";
    try set(h, curl.CURLOPT_URL, url.ptr);
    try set(h, curl.CURLOPT_PROTOCOLS_STR, protocols);
    try set(h, curl.CURLOPT_REDIR_PROTOCOLS_STR, protocols);
    try set(h, curl.CURLOPT_FOLLOWLOCATION, @as(c_long, 1));
    try set(h, curl.CURLOPT_MAXREDIRS, @as(c_long, 5));
    try set(h, curl.CURLOPT_FAILONERROR, @as(c_long, 1));
    try set(h, curl.CURLOPT_USERAGENT, "Silex/1");
    try set(h, curl.CURLOPT_CONNECTTIMEOUT, @as(c_long, 15));
    try set(h, curl.CURLOPT_LOW_SPEED_LIMIT, @as(c_long, 1));
    try set(h, curl.CURLOPT_LOW_SPEED_TIME, @as(c_long, 30));
    try set(h, curl.CURLOPT_XFERINFOFUNCTION, &progress);
    try set(h, curl.CURLOPT_NOPROGRESS, @as(c_long, 0));
    return h;
}
pub fn status(h: Easy) c_long {
    var code: c_long = 0;
    _ = curl.curl_easy_getinfo(h, curl.CURLINFO_RESPONSE_CODE, &code);
    return code;
}
pub fn header(h: Easy, name: Z) String {
    var item: [*c]curl.struct_curl_header = null;
    if (curl.curl_easy_header(h, name.ptr, 0, curl.CURLH_HEADER, -1, &item) != curl.CURLHE_OK) return "";
    return w.str(item.*.value);
}
const Body = struct {
    list: std.ArrayList(u8) = .empty,
    fn append(data: [*]const u8, size: usize, n: usize, ctx: ?*anyopaque) callconv(.c) usize {
        const body: *Body = @ptrCast(@alignCast(ctx.?));
        const count = size * n;
        if (body.list.items.len + count > 16 << 20) return 0;
        body.list.appendSlice(std.heap.c_allocator, data[0..count]) catch return 0;
        return count;
    }
};
fn control(url: Z) ![]u8 {
    const h = try http(url);
    defer curl.curl_easy_cleanup(h);
    var body = Body{};
    errdefer body.list.deinit(std.heap.c_allocator);
    try set(h, curl.CURLOPT_TIMEOUT, @as(c_long, 45));
    try set(h, curl.CURLOPT_WRITEFUNCTION, &Body.append);
    try set(h, curl.CURLOPT_WRITEDATA, &body);
    if (curl.curl_easy_perform(h) != curl.CURLE_OK) {
        try io.check();
        return error.Network;
    }
    return body.list.toOwnedSlice(std.heap.c_allocator);
}
const Asset = struct { name: String, browser_download_url: String, digest: ?String = null };
const Release = struct { tag_name: String, draft: bool = false, assets: []const Asset };
fn match(a: Alloc, s: String, pattern: String) !bool {
    return pattern.len == 0 or w.c.fnmatch((try io.z(a, pattern)).ptr, (try io.z(a, s)).ptr, w.c.FNM_CASEFOLD) == 0;
}
fn contains(text: String, part: String) bool {
    return std.ascii.indexOfIgnoreCase(text, part) != null;
}
fn select(a: Alloc, releases: []const Release, opt: Options) !Remote {
    for (releases) |release| {
        const tag = release.tag_name;
        if (release.draft or tag.len == 0 or (!io.eq(opt.tag, "latest") and !try match(a, tag, opt.tag)) or !try match(a, tag, opt.version)) continue;
        for (release.assets) |item| {
            const name = item.name;
            if (!try match(a, name, if (opt.asset.len == 0) "*.AppImage" else opt.asset)) continue;
            const arm = contains(name, "aarch64") or contains(name, "arm64");
            if (opt.arch.len == 0 and (contains(name, "armhf") or contains(name, "armv7") or contains(name, "i686") or contains(name, "i386") or contains(name, "riscv64"))) continue;
            const x86 = contains(name, "x86_64") or contains(name, "amd64") or contains(name, "x64");
            if (opt.arch.len != 0) {
                if (!contains(name, opt.arch) and !try match(a, name, opt.arch)) continue;
            } else if ((arm and @import("builtin").cpu.arch != .aarch64) or (x86 and @import("builtin").cpu.arch != .x86_64)) continue;
            const hash = item.digest orelse "";
            return .{ .url = try io.z(a, item.browser_download_url), .version = tag, .sha256 = if (std.mem.startsWith(u8, hash, "sha256:")) hash[7..] else "" };
        }
    }
    return error.NoMatchingRelease;
}
fn github(a: Alloc, opt: Options) !Remote {
    if (std.mem.count(u8, opt.github, "/") != 1 or std.mem.indexOf(u8, opt.github, "..") != null) return error.InvalidRepository;
    for (opt.github) |ch| if (!std.ascii.isAlphanumeric(ch) and std.mem.indexOfScalar(u8, "._-/", ch) == null) return error.InvalidRepository;
    const latest = io.eq(opt.tag, "latest") and opt.version.len == 0;
    const url = try io.fmt(a, "https://api.github.com/repos/{s}/releases{s}", .{ opt.github, if (latest) "/latest" else "" });
    const data = try control(url);
    defer std.heap.c_allocator.free(data);
    const parse = std.json.ParseOptions{ .ignore_unknown_fields = true, .allocate = .alloc_always };
    if (latest) return select(a, &.{try std.json.parseFromSliceLeaky(Release, a, data, parse)}, opt);
    return select(a, try std.json.parseFromSliceLeaky([]Release, a, data, parse), opt);
}
pub fn field(head: String, key: String) String {
    var lines = std.mem.splitScalar(u8, head, '\n');
    while (lines.next()) |line| if (std.mem.startsWith(u8, line, key)) return std.mem.trim(u8, line[key.len..], " \r");
    return "";
}
fn manifest(a: Alloc, r: *Remote, keep: bool) !void {
    const data = try control(r.url);
    defer std.heap.c_allocator.free(data);
    const end = std.mem.indexOf(u8, data, "\n\n") orelse return error.InvalidManifest;
    const head = data[0..end];
    const target = try io.z(a, field(head, "URL:"));
    r.sha1 = try a.dupe(u8, field(head, "SHA-1:"));
    r.length = try std.fmt.parseInt(i64, field(head, "Length:"), 10);
    if (target.len == 0 or r.sha1.len != 40 or r.length <= 0) return error.InvalidManifest;
    const uri = curl.curl_url() orelse return error.InvalidUrl;
    defer curl.curl_url_cleanup(uri);
    if (curl.curl_url_set(uri, curl.CURLUPART_URL, r.url.ptr, 0) != 0 or curl.curl_url_set(uri, curl.CURLUPART_URL, target.ptr, 0) != 0) return error.InvalidUrl;
    var location: [*c]u8 = null;
    if (curl.curl_url_get(uri, curl.CURLUPART_URL, &location, 0) != 0) return error.InvalidUrl;
    defer curl.curl_free(location);
    r.url = try io.z(a, w.str(location));
    r.sha256 = "";
    if (keep) r.manifest = try a.dupe(u8, data);
}
pub fn resolve(a: Alloc, source: String, options: Options, keep: bool) !Remote {
    var opt = options;
    var delta = std.mem.startsWith(u8, source, "zsync|");
    var r: Remote = undefined;
    if (std.mem.startsWith(u8, source, "gh-releases-zsync|")) {
        var fields = std.mem.splitScalar(u8, source, '|');
        _ = fields.next();
        const owner = fields.next() orelse return error.InvalidRepository;
        const project = fields.next() orelse return error.InvalidRepository;
        opt.github = try io.fmt(a, "{s}/{s}", .{ owner, project });
        opt.tag = fields.next() orelse return error.InvalidRepository;
        opt.asset = fields.next() orelse return error.InvalidRepository;
        r = try github(a, opt);
        delta = true;
    } else if (source.len == 0 and opt.github.len != 0) r = try github(a, opt) else r = .{ .url = try io.z(a, if (delta) source[6..] else source) };
    if (delta or std.mem.endsWith(u8, r.url, ".zsync")) try manifest(a, &r, keep);
    const h = try http(r.url);
    defer curl.curl_easy_cleanup(h);
    try set(h, curl.CURLOPT_NOBODY, @as(c_long, 1));
    try set(h, curl.CURLOPT_TIMEOUT, @as(c_long, 25));
    if (curl.curl_easy_perform(h) == curl.CURLE_OK) {
        var len: i64 = -1;
        _ = curl.curl_easy_getinfo(h, curl.CURLINFO_CONTENT_LENGTH_DOWNLOAD_T, &len);
        if (len >= 0 and r.length >= 0 and len != r.length) return error.Stale;
        if (len >= 0) r.length = len;
        const etag = header(h, "ETag");
        r.validator = try a.dupe(u8, if (std.mem.startsWith(u8, etag, "\"")) etag else header(h, "Last-Modified"));
    } else if (status(h) != 405 and status(h) != 501) {
        try io.check();
        return error.Network;
    }
    if (opt.sha256.len != 0) {
        if (r.sha256.len != 0 and !std.ascii.eqlIgnoreCase(opt.sha256, r.sha256)) return error.Checksum;
        r.sha256 = opt.sha256;
    }
    if (r.version.len == 0) {
        const key = if (r.sha256.len != 0) r.sha256 else if (r.sha1.len != 0) r.sha1 else if (r.validator.len != 0) r.validator else r.url;
        r.version = (try io.hex(a, key))[0..12];
        r.generated_version = true;
    }
    return r;
}
test "release rules filter drafts, tags, architecture and asset names" {
    var arena = std.heap.ArenaAllocator.init(std.testing.allocator);
    defer arena.deinit();
    const assets = [_]Asset{ .{ .name = "tool-x64.AppImage", .browser_download_url = "https://example.com/x64" }, .{ .name = "tool-arm64.AppImage", .browser_download_url = "https://example.com/arm" } };
    const r = try select(arena.allocator(), &.{ .{ .tag_name = "v3", .draft = true, .assets = &assets }, .{ .tag_name = "beta", .assets = &assets }, .{ .tag_name = "v2", .assets = &assets } }, .{ .tag = "v*", .asset = "tool-*.AppImage", .arch = "arm64", .version = "*2" });
    try std.testing.expectEqualStrings("https://example.com/arm", r.url);
}
