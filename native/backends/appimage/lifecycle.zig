const std = @import("std");
const io = @import("io.zig");
const w = @import("wire.zig");
const c = w.c;
const net = @import("remote.zig");
const image = @import("extract.zig");
const transfer = @import("transfer.zig");
const Batch = @import("batch.zig").Batch;
const String = io.String;
const Z = io.Z;
const Alloc = io.Alloc;
const Version = struct { version: String, sha: String, bytes: usize, name: String, comment: String, icon: String, update: String };
const State = struct { options: net.Options, source: String, versions: []const Version };
const Paths = struct {
    data: Z,
    registry: Z,
    pub fn init(a: Alloc) !Paths {
        const xdg = w.str(c.getenv("XDG_DATA_HOME"));
        const home = w.str(c.getenv("HOME"));
        const data = if (std.fs.path.isAbsolute(xdg)) try io.z(a, xdg) else if (std.fs.path.isAbsolute(home)) try io.fmt(a, "{s}/.local/share", .{home}) else return error.InvalidDirectory;
        return .{ .data = data, .registry = try io.fmt(a, "{s}/silex/appimages", .{data}) };
    }
    pub fn lock(paths: Paths, a: Alloc, exclusive: bool) !c_int {
        try io.mkdir(paths.registry);
        const path = try io.fmt(a, "{s}/.lock", .{paths.registry});
        const fd = c.open(path.ptr, c.O_RDWR | c.O_CREAT | c.O_CLOEXEC | c.O_NOFOLLOW, @as(c_uint, 0o600));
        if (fd < 0) return error.Open;
        const mode: c_int = if (exclusive) c.LOCK_EX else c.LOCK_SH;
        if (c.flock(fd, mode | c.LOCK_NB) != 0) {
            io.close(fd);
            return error.Busy;
        }
        return fd;
    }
};
pub const Store = Paths;
fn validate(id: String) !void {
    if (id.len == 0 or id.len > 128 or id[0] == '.') return error.InvalidId;
    for (id) |ch| if (!std.ascii.isAlphanumeric(ch) and std.mem.indexOfScalar(u8, "._-+", ch) == null) return error.InvalidId;
}
const App = struct {
    a: Alloc,
    paths: Paths,
    id: String,
    state_path: Z,
    desktop: Z,
    dir: Z,
    current: Z,
    previous: ?State,
    revision: String,
    fn load(a: Alloc, paths: Paths, id: String, options: *net.Options, custom: bool) !App {
        try validate(id);
        const state_path = try io.fmt(a, "{s}/{s}.json", .{ paths.registry, id });
        const raw = io.readFile(a, state_path, 1 << 20) catch |err| if (err == error.NotFound) null else return err;
        const old = if (raw) |data| try std.json.parseFromSliceLeaky(State, a, data, .{}) else null;
        if (old) |s| {
            if (s.versions.len == 0) return error.InvalidState;
            if (!custom) options.* = s.options;
            if (options.directory.len != 0 and !io.eq(options.directory, s.options.directory)) return error.DirectoryChanged;
            options.directory = s.options.directory;
        }
        if (options.directory.len == 0) options.directory = try io.fmt(a, "{s}/silex/images", .{paths.data});
        if (!std.fs.path.isAbsolute(options.directory) or std.mem.indexOfAny(u8, options.directory, "\x00\n\r\t\\\"`$%") != null or std.mem.indexOf(u8, options.directory, "/../") != null or options.retain > 32) return error.InvalidDirectory;
        const dir = try io.fmt(a, "{s}/{s}", .{ options.directory, id });
        return .{ .a = a, .paths = paths, .id = id, .dir = dir, .current = try io.fmt(a, "{s}/current.AppImage", .{dir}), .state_path = state_path, .desktop = try io.fmt(a, "{s}/applications/silex-{s}.desktop", .{ paths.data, id }), .previous = old, .revision = try io.hex(a, raw orelse "") };
    }
    fn file(app: App, sha: String, ext: String) !Z {
        if (sha.len != 64 or std.mem.indexOfNone(u8, sha, "0123456789abcdef") != null) return error.InvalidState;
        return io.fmt(app.a, "{s}/{s}.{s}", .{ app.dir, sha, ext });
    }
    fn activate(app: App, batch: *Batch, v: Version, desktop: bool) !void {
        const path = try app.file(v.sha, "AppImage");
        const link = try batch.replace(app.current);
        if (c.symlink(path.ptr, link.ptr) != 0) return error.Link;
        if (!desktop) return batch.remove(app.desktop);
        try io.mkdir(try io.fmt(app.a, "{s}/applications", .{app.paths.data}));
        const entry = try io.fmt(app.a, "[Desktop Entry]\nType=Application\nName={s}\nComment={s}\nExec=\"{s}\"\nIcon={s}\nTerminal=false\nCategories=Utility;\n", .{ v.name, v.comment, app.current, if (v.icon.len == 0) "application-x-executable" else v.icon });
        try io.atomic(app.a, try batch.replace(app.desktop), entry);
    }
    fn discard(app: App, batch: *Batch, v: Version) !void {
        try batch.remove(try app.file(v.sha, "AppImage"));
        try batch.remove(try app.file(v.sha, "png"));
    }
};
fn updateSource(state: State) String {
    if (state.options.update.len != 0) return state.options.update;
    if (state.options.github.len != 0) return "";
    const embedded = state.versions[0].update;
    if (std.mem.startsWith(u8, embedded, "zsync|") or std.mem.startsWith(u8, embedded, "gh-releases-zsync|")) return embedded;
    return state.source;
}
fn row(id: String, v: Version, source: String, installed: bool) !void {
    var e = w.Event{ .kind = c.SX_PACKAGE, .flags = if (installed) c.SX_IS_INSTALLED else 0, .disk = @intCast(v.bytes) };
    try w.put(&e.name, id);
    try w.put(&e.after, v.version);
    try w.put(&e.message, v.name);
    try w.put(&e.source, source);
    try io.send(&e);
}
fn queryOne(a: Alloc, paths: Paths, id: String, kind: u32) !void {
    var opt = net.Options{};
    const app = try App.load(a, paths, id, &opt, false);
    const state = app.previous orelse return;
    const current = state.versions[0];
    if (kind != c.SX_UPDATES) {
        try row(id, current, state.source, true);
        if (kind == c.SX_VERSIONS) for (state.versions[1..]) |v| try row(id, v, state.source, false);
        return;
    }
    const source = updateSource(state);
    if (opt.github.len == 0 and (source.len == 0 or source[0] == '/')) return;
    const r = try net.resolve(a, source, opt, false);
    if (io.eq(current.version, r.version) or io.eq(current.sha, r.sha256)) return;
    var e = w.Event{ .kind = c.SX_PACKAGE, .flags = c.SX_IS_UPDATE, .download = if (r.length >= 0) r.length else c.SX_SIZE_UNKNOWN };
    try w.put(&e.name, id);
    try w.put(&e.before, current.version);
    try w.put(&e.after, r.version);
    try w.put(&e.source, source);
    try w.put(&e.message, current.name);
    try io.send(&e);
}
pub fn query(a: Alloc, paths: Paths, req: *const w.Request) !void {
    const name = w.str(&req.name);
    if (name.len != 0) return queryOne(a, paths, name, req.action);
    const dir = c.opendir(paths.registry.ptr) orelse {
        if (std.c.errno(@as(c_int, -1)) == .NOENT) return;
        return error.Open;
    };
    defer _ = c.closedir(dir);
    while (c.readdir(dir)) |entry| {
        const file = std.mem.sliceTo(entry.*.d_name[0..], 0);
        if (!std.mem.endsWith(u8, file, ".json")) continue;
        var tmp = std.heap.ArenaAllocator.init(std.heap.c_allocator);
        defer tmp.deinit();
        try queryOne(tmp.allocator(), paths, file[0 .. file.len - 5], req.action);
    }
}
const Input = union(enum) { remove, history: Version, local: struct { path: Z, sha: String }, remote: net.Remote };
pub const Plan = struct {
    app: App,
    opt: net.Options,
    source: String,
    version: String,
    input: Input,
    identity: Z,
    pub fn prepare(a: Alloc, paths: Paths, req: *const w.Request, execute: bool) !Plan {
        const raw = w.str(&req.options);
        const id = w.str(&req.name);
        const action = req.action;
        var opt = if (raw.len == 0) net.Options{} else try std.json.parseFromSliceLeaky(net.Options, a, raw, .{});
        const app = try App.load(a, paths, id, &opt, raw.len != 0);
        const old = app.previous;
        if (action != c.SX_INSTALL and old == null) return error.NotInstalled;
        if (action == c.SX_INSTALL and old != null) return error.AlreadyInstalled;
        const versions: []const Version = if (old) |s| s.versions else &.{};
        var source = w.str(&req.source);
        var version = w.str(&req.version);
        var generated_version = false;
        var input: Input = undefined;
        var download: i64 = 0;
        var disk: i64 = 0;
        var key: String = "";
        if (action == c.SX_REMOVE) {
            input = .remove;
            version = "";
            source = old.?.source;
            for (versions) |v| disk -= @intCast(v.bytes);
        } else if ((action == c.SX_ROLLBACK or action == c.SX_DOWNGRADE or action == c.SX_REINSTALL) and source.len == 0) {
            const start: usize = if (action == c.SX_REINSTALL) 0 else 1;
            const target = for (versions[start..]) |v| {
                if (version.len == 0 or io.eq(version, v.version)) break v;
            } else return error.NoHistory;
            version = target.version;
            key = target.sha;
            source = old.?.source;
            input = .{ .history = target };
        } else {
            if (source.len == 0 and old != null and opt.github.len == 0) source = updateSource(old.?);
            if (source.len == 0 and opt.github.len == 0) return error.MissingSource;
            if (source.len != 0 and source[0] == '/') {
                const path = try io.z(a, source);
                const meta = try image.extract(a, path, null);
                const file = try io.digest(a, path, null, "");
                if (opt.sha256.len != 0 and !std.ascii.eqlIgnoreCase(opt.sha256, file.sha)) return error.Checksum;
                generated_version = version.len == 0 and meta.version.len == 0;
                if (version.len == 0) version = if (meta.version.len > 0) meta.version else file.sha[0..12];
                key = file.sha;
                disk = @intCast(file.bytes);
                input = .{ .local = .{ .path = path, .sha = file.sha } };
            } else {
                const r = try net.resolve(a, source, opt, execute and old != null);
                key = try io.fmt(a, "{s}\x00{s}\x00{s}\x00{s}\x00{d}", .{ r.url, r.validator, r.sha1, r.sha256, r.length });
                generated_version = version.len == 0 and r.generated_version;
                if (version.len == 0) version = r.version;
                download = if (r.length < 0) c.SX_SIZE_UNKNOWN else r.length;
                disk = download;
                input = .{ .remote = r };
            }
            if (disk != c.SX_SIZE_UNKNOWN) {
                var kept: usize = 0;
                for (versions) |v| {
                    if (io.eq(v.version, version) or io.eq(v.sha, key) or kept >= opt.retain) disk -= @intCast(v.bytes) else kept += 1;
                }
            }
        }
        const identity = try io.hex(a, try io.fmt(a, "{s}\x00{s}\x00{s}\x00{s}", .{ app.revision, source, version, key }));
        if (execute) {
            if (!io.eq(identity, w.str(&req.expected))) return error.Stale;
        } else {
            var e = w.Event{ .kind = c.SX_CHANGE, .action = action, .download = download, .disk = disk };
            try w.put(&e.name, id);
            try w.put(&e.before, if (old != null) versions[0].version else "");
            // The generated identity is still fingerprinted, but is not a release version.
            if (!generated_version) try w.put(&e.after, version);
            try w.put(&e.source, if (source.len > 0) source else opt.github);
            try w.put(&e.digest, identity);
            try w.put(&e.message, identity);
            try io.send(&e);
        }
        return .{ .app = app, .opt = opt, .source = source, .version = version, .input = input, .identity = identity };
    }
    fn stageFile(p: Plan, batch: *Batch) !Version {
        const app = p.app;
        const a = app.a;
        const temp = try app.file(p.identity, "part");
        const file = switch (p.input) {
            .local => |local| blk: {
                try io.stage(c.SX_VERIFYING);
                try io.unlink(temp);
                const file = try io.digest(a, local.path, temp, "");
                if (!io.eq(file.sha, local.sha)) {
                    try io.unlink(temp);
                    return error.Stale;
                }
                break :blk file;
            },
            .remote => |*r| try transfer.fetch(a, app.id, r, temp, if (app.previous) |s| try app.file(s.versions[0].sha, "AppImage") else null),
            .history => |v| {
                try io.stage(c.SX_VERIFYING);
                const file = try io.digest(a, try app.file(v.sha, "AppImage"), null, "");
                if (!io.eq(file.sha, v.sha)) return error.Checksum;
                return v;
            },
            .remove => unreachable,
        };
        errdefer io.unlink(temp) catch {};
        const icon = try app.file(file.sha, "png");
        const meta = try image.extract(a, temp, .{ .batch = batch, .path = icon });
        if (c.chmod(temp.ptr, 0o755) != 0) return error.Permission;
        try io.rename(temp, try batch.replace(try app.file(file.sha, "AppImage")));
        return .{ .name = meta.name, .comment = meta.comment, .icon = meta.icon, .sha = file.sha, .bytes = file.bytes, .version = p.version, .update = meta.update };
    }
    pub fn stage(p: Plan, batch: *Batch) !void {
        const app = p.app;
        const a = app.a;
        if (p.input == .remove) {
            try batch.remove(app.desktop);
            try batch.remove(app.current);
            for (app.previous.?.versions) |v| try app.discard(batch, v);
            return batch.remove(app.state_path);
        }
        try io.mkdir(app.dir);
        const v = try p.stageFile(batch);
        const old: []const Version = if (app.previous) |s| s.versions else &.{};
        var versions: std.ArrayList(Version) = .empty;
        try versions.append(a, v);
        for (old) |item| {
            if (versions.items.len > p.opt.retain) break;
            if (!io.eq(item.sha, v.sha) and !io.eq(item.version, v.version)) try versions.append(a, item);
        }
        var options = p.opt;
        options.sha256 = "";
        const state = State{ .source = p.source, .versions = versions.items, .options = options };
        const json = try std.json.Stringify.valueAlloc(a, state, .{});
        if (json.len > 1 << 20) return error.TooLarge;
        try app.activate(batch, v, options.desktop);
        try io.atomic(a, try batch.replace(app.state_path), json);
        for (old) |item| {
            for (versions.items) |kept| {
                if (io.eq(item.sha, kept.sha)) break;
            } else try app.discard(batch, item);
        }
    }
};
