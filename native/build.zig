const std = @import("std");
const Build = std.Build;

const Config = struct {
    b: *Build,
    target: Build.ResolvedTarget,
    optimize: std.builtin.OptimizeMode,

    fn module(cfg: Config, root: ?[]const u8) *Build.Module {
        const mod = cfg.b.createModule(.{
            .root_source_file = if (root) |file| cfg.b.path(file) else null,
            .target = cfg.target,
            .optimize = cfg.optimize,
            .link_libc = true,
        });
        mod.addIncludePath(cfg.b.path("include"));
        return mod;
    }
    fn library(cfg: Config, name: []const u8, root: ?[]const u8) *Build.Step.Compile {
        return cfg.b.addLibrary(.{ .name = name, .linkage = .dynamic, .root_module = cfg.module(root) });
    }
};

fn sources(mod: *Build.Module, files: []const []const u8) void {
    mod.addCSourceFiles(.{ .files = files, .flags = &.{ "-std=c11", "-D_GNU_SOURCE" } });
}

pub fn build(b: *Build) void {
    const cfg: Config = .{ .b = b, .target = b.standardTargetOptions(.{}), .optimize = b.standardOptimizeOption(.{}) };
    const jni = b.option(bool, "jni", "Include Kotlin JNI bindings") orelse true;
    const core = cfg.library("silex", if (jni) "lib.zig" else "core/core.zig");
    if (jni) {
        const java = b.graph.environ_map.get("JAVA_HOME") orelse "/usr/lib/jvm/java-25-openjdk";
        core.root_module.addSystemIncludePath(.{ .cwd_relative = b.pathJoin(&.{ java, "include" }) });
        core.root_module.addSystemIncludePath(.{ .cwd_relative = b.pathJoin(&.{ java, "include/linux" }) });
    }
    core.installHeader(b.path("include/silex.h"), "silex.h");
    const install_core = b.addInstallArtifact(core, .{});
    b.getInstallStep().dependOn(&install_core.step);
    b.step("core", "Install core and public headers").dependOn(&install_core.step);

    const dnf = cfg.library("sx-dnf5", "backends/dnf5/plugin.zig");
    dnf.root_module.linkSystemLibrary("systemd", .{ .use_pkg_config = .no });
    b.installArtifact(dnf);

    const appimage = cfg.library("sx-appimage", "backends/appimage/plugin.zig");
    b.installArtifact(appimage);
    const worker = b.addExecutable(.{ .name = "silex-appimage-worker", .root_module = cfg.module("backends/appimage/worker.zig") });
    worker.root_module.linkSystemLibrary("curl", .{ .use_pkg_config = .no });
    worker.root_module.linkSystemLibrary("crypto", .{ .use_pkg_config = .no });
    worker.root_module.linkSystemLibrary("archive", .{ .use_pkg_config = .no });
    b.installArtifact(worker);

    const mock = cfg.library("sx-mock", null);
    sources(mock.root_module, &.{"tests/mock.c"});
    const libs = b.step("test-libs", "Install JNI core and isolated test plugin");
    libs.dependOn(&install_core.step);
    libs.dependOn(&b.addInstallArtifact(mock, .{ .dest_dir = .{ .override = .{ .custom = "test" } } }).step);
    const other = cfg.library("sx-other", null);
    other.root_module.addCSourceFiles(.{ .files = &.{"tests/mock.c"}, .flags = &.{ "-D_GNU_SOURCE", "-DMOCK_ID=\"other\"" } });
    libs.dependOn(&b.addInstallArtifact(other, .{ .dest_dir = .{ .override = .{ .custom = "test" } } }).step);
    const invalid = cfg.library("sx-invalid", null);
    sources(invalid.root_module, &.{"tests/invalid.c"});
    const live = b.addExecutable(.{ .name = "transaction-test", .root_module = cfg.module(null) });
    sources(live.root_module, &.{"tests/transaction.c"});
    live.root_module.linkLibrary(core);
    const rpm = b.step("test-rpm", "Test DNF5 in a disposable private bus and rpmdb");
    const sandbox = b.addSystemCommand(&.{ "bash", "tests/isolated-rpm.sh" });
    sandbox.step.dependOn(&install_core.step);
    sandbox.step.dependOn(&b.addInstallArtifact(live, .{}).step);
    sandbox.step.dependOn(&b.addInstallArtifact(dnf, .{}).step);
    rpm.dependOn(&sandbox.step);
    const suite = b.step("test", "Exercise core and public plugin ABI");
    const unit = b.addTest(.{ .root_module = cfg.module("core/core.zig") });
    suite.dependOn(&b.addRunArtifact(unit).step);
    const batch = b.addTest(.{ .root_module = cfg.module("backends/appimage/batch.zig") });
    suite.dependOn(&b.addRunArtifact(batch).step);
    const releases = b.addTest(.{ .root_module = cfg.module("backends/appimage/remote.zig") });
    suite.dependOn(&b.addRunArtifact(releases).step);
    const abi = b.addExecutable(.{ .name = "abi-test", .root_module = cfg.module(null) });
    sources(abi.root_module, &.{"tests/abi.c"});
    abi.root_module.linkLibrary(core);
    const run = b.addRunArtifact(abi);
    run.addFileArg(mock.getEmittedBin());
    run.addArtifactArg(invalid);
    suite.dependOn(&run.step);
}
