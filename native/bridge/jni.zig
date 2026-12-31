const std = @import("std");
const c = @cImport({
    @cInclude("silex.h");
    @cInclude("jni.h");
});
const Env = [*c]c.JNIEnv;
const Obj = c.jobject;
const Bytes = c.jbyteArray;
const alloc = std.heap.c_allocator;
const Sink = struct {
    env: Env,
    receiver: Obj,
    method: c.jmethodID,

    // A coroutine may resume on another thread. Bind only for the synchronous call.
    fn bind(env: Env, receiver: Obj) ?Sink {
        const j = env.*.*;
        const cls = j.GetObjectClass.?(env, receiver) orelse return null;
        defer j.DeleteLocalRef.?(env, cls);
        const method = j.GetMethodID.?(env, cls, "accept", "(IIIIII[B[B[B[B[BJJJJ)V") orelse return null;
        return .{ .env = env, .receiver = receiver, .method = method };
    }
    fn emit(ctx: ?*anyopaque, event: [*c]const c.sx_event) callconv(.c) void {
        const s: *Sink = @ptrCast(@alignCast(ctx.?));
        const env = s.env;
        const j = env.*.*;
        if (j.ExceptionCheck.?(env) != 0 or j.PushLocalFrame.?(env, 6) < 0) return;
        defer _ = j.PopLocalFrame.?(env, null);
        const e = event.*;
        var args: [15]c.jvalue = undefined;
        inline for (.{ e.kind, e.stage, e.flags, e.action, e.reason, e.code }, 0..) |v, i| args[i] = .{ .i = @bitCast(v) };
        // The ABI uses UTF-8, not JNI's modified UTF-8.
        for ([_][*c]const u8{ e.name, e.before, e.after, e.source, e.message }, 6..) |text, i| {
            args[i] = .{ .l = null };
            if (text == null or text[0] == 0) continue;
            const n: c.jsize = @intCast(std.mem.len(text));
            const a = j.NewByteArray.?(env, n) orelse return;
            j.SetByteArrayRegion.?(env, a, 0, n, @ptrCast(text));
            if (j.ExceptionCheck.?(env) != 0) return;
            args[i].l = a;
        }
        inline for (.{ e.download, e.disk, e.current, e.total }, 11..) |v, i| args[i] = .{ .j = @bitCast(v) };
        j.CallVoidMethodA.?(env, s.receiver, s.method, &args);
    }
};
const Handle = struct {
    plugin: ?*c.sx_plugin = null,
    tx: ?*c.sx_tx = null,
    sink: Sink = undefined,
    fn from(id: c.jlong) *Handle {
        return @ptrFromInt(@as(usize, @bitCast(id)));
    }
    fn destroy(h: *Handle) void {
        c.sx_destroy(h.tx);
        c.sx_close(h.plugin);
        alloc.destroy(h);
    }
};
fn input(env: Env, bytes: Bytes) ?[:0]u8 {
    const j = env.*.*;
    const n = j.GetArrayLength.?(env, bytes);
    const data = alloc.allocSentinel(u8, @intCast(n), 0) catch return null;
    j.GetByteArrayRegion.?(env, bytes, 0, n, @ptrCast(data.ptr));
    if (j.ExceptionCheck.?(env) != 0 or std.mem.indexOfScalar(u8, data, 0) != null) {
        alloc.free(data);
        return null;
    }
    return data;
}
export fn Java_io_silex_backend_NativeCalls_discover(env: Env, self: Obj, dir: Bytes) c.jint {
    if (c.sx_version() != c.SX_ABI) return c.SX_UNSUPPORTED;
    var out = Sink.bind(env, self) orelse return c.SX_ERROR;
    const path = input(env, dir) orelse return c.SX_INVALID;
    defer alloc.free(path);
    return c.sx_discover(path.ptr, Sink.emit, &out);
}
export fn Java_io_silex_backend_NativeCalls_open(env: Env, self: Obj, file: Bytes) c.jlong {
    const path = input(env, file) orelse return 0;
    defer alloc.free(path);
    const sink = Sink.bind(env, self) orelse return 0;
    const h = alloc.create(Handle) catch return 0;
    h.* = .{ .sink = sink };
    if (c.sx_open(path.ptr, "", Sink.emit, &h.sink, &h.plugin) == c.SX_OK) h.tx = c.sx_create(h.plugin, Sink.emit, &h.sink);
    if (h.tx == null) {
        h.destroy();
        return 0;
    }
    h.sink = undefined;
    return @bitCast(@intFromPtr(h));
}
export fn Java_io_silex_backend_NativeCalls_query(env: Env, self: Obj, id: c.jlong, kind: c.jint, name: Bytes) c.jint {
    var out = Sink.bind(env, self) orelse return c.SX_ERROR;
    const term = input(env, name) orelse return c.SX_INVALID;
    defer alloc.free(term);
    return c.sx_query(Handle.from(id).plugin, @bitCast(kind), term.ptr, Sink.emit, &out);
}
export fn Java_io_silex_backend_NativeCalls_put(env: Env, self: Obj, id: c.jlong, action: c.jint, name: Bytes, version: Bytes, source: Bytes, options: Bytes) c.jint {
    const h = Handle.from(id);
    h.sink = Sink.bind(env, self) orelse return c.SX_ERROR;
    defer h.sink = undefined;
    var request = c.sx_request{ .size = @sizeOf(c.sx_request), .action = @bitCast(action) };
    var strings: [4][:0]u8 = undefined;
    var count: usize = 0;
    defer for (strings[0..count]) |s| alloc.free(s);
    inline for (.{ "name", "version", "source", "options" }, .{ name, version, source, options }) |key, value| {
        strings[count] = input(env, value) orelse return c.SX_INVALID;
        @field(request, key) = strings[count].ptr;
        count += 1;
    }
    return c.sx_put(h.tx, &request);
}
export fn Java_io_silex_backend_NativeCalls_resolve(env: Env, self: Obj, id: c.jlong) c.jlong {
    const h = Handle.from(id);
    h.sink = Sink.bind(env, self) orelse return -c.SX_ERROR;
    defer h.sink = undefined;
    const rc = c.sx_resolve(h.tx);
    return if (rc == 0) @bitCast(c.sx_revision(h.tx)) else -rc;
}
export fn Java_io_silex_backend_NativeCalls_execute(env: Env, self: Obj, id: c.jlong, revision: c.jlong) c.jint {
    const h = Handle.from(id);
    h.sink = Sink.bind(env, self) orelse return c.SX_ERROR;
    defer h.sink = undefined;
    return c.sx_execute(h.tx, @bitCast(revision));
}
export fn Java_io_silex_backend_NativeCalls_cancel(_: Env, _: Obj, id: c.jlong) c.jint {
    return c.sx_cancel(Handle.from(id).tx);
}
export fn Java_io_silex_backend_NativeCalls_answer(_: Env, _: Obj, id: c.jlong, yes: c.jboolean) c.jint {
    return c.sx_answer(Handle.from(id).tx, yes);
}
export fn Java_io_silex_backend_NativeCalls_destroy(_: Env, _: Obj, id: c.jlong) void {
    Handle.from(id).destroy();
}
