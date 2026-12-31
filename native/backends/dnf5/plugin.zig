const std = @import("std");
const bus = @import("bus.zig");
const c = bus.c;
const Host = [*c]const c.sx_host;
const Ptr = ?*anyopaque;
fn open(out: [*c]Ptr, _: [*c]const u8, _: Host) callconv(.c) i32 {
    out.* = null; // Sessions belong to the individual query or goal.
    return c.SX_OK;
}
fn close(_: Ptr) callconv(.c) void {}
fn prepare(_: Ptr, requests: [*c]const c.sx_request, count: usize, host: Host, plan: [*c]Ptr) callconv(.c) i32 {
    for (requests[0..count]) |r| {
        if (r.action == c.SX_MARK_USER) {
            if (count != 1 or r.version == null or r.version[0] == 0 or r.name[0] == '-') return c.SX_INVALID;
        } else if (r.action < c.SX_INSTALL or r.action > c.SX_REINSTALL) return c.SX_UNSUPPORTED;
        // Never let a component's package mapping expand into a DNF glob or path.
        for ([_][*c]const u8{ r.name, r.version }) |field| {
            if (field == null) continue;
            for (std.mem.span(field)) |ch| if (!std.ascii.isAlphanumeric(ch) and std.mem.indexOfScalar(u8, "_-.+:~^%", ch) == null) return c.SX_INVALID;
        }
    }
    return bus.resolve(requests[0..count], host, plan);
}
const api = c.sx_backend{ .size = @sizeOf(c.sx_backend), .abi = c.SX_ABI, .id = "dnf5", .capabilities = 0x3e | (@as(u64, 1) << c.SX_MARK_USER) | c.SX_CAP_REPOS | c.SX_CAP_UPDATES | c.SX_CAP_RELATIONS, .open = open, .close = close, .prepare = prepare, .query = bus.query, .execute = bus.run, .destroy_plan = bus.release };
export fn silex_backend(abi: u32, size: u32) [*c]const c.sx_backend {
    return if (abi >> 16 == c.SX_ABI >> 16 and size >= @sizeOf(c.sx_host)) &api else null;
}
