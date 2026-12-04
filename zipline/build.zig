const std = @import("std");

pub fn build(b: *std.Build) !void {
  try setupTarget(b, .linux, .aarch64, "aarch64");
  try setupTarget(b, .linux, .x86_64, "amd64");
  try setupTarget(b, .macos, .aarch64, "aarch64");
  try setupTarget(b, .macos, .x86_64, "x86_64");
  try setupTarget(b, .windows, .aarch64, "aarch64");
  try setupTarget(b, .windows, .x86_64, "amd64");
}

fn setupTarget(b: *std.Build, tag: std.Target.Os.Tag, arch: std.Target.Cpu.Arch, dir: []const u8) !void {
  const lib = b.addLibrary(.{
    .name = "quickjs",
    .linkage = .dynamic,
    .root_module = b.createModule(.{
      .target = b.resolveTargetQuery(.{
        .cpu_arch = arch,
        .os_tag = tag,
        // We need to explicitly specify gnu for linux, as otherwise it defaults to musl.
        // See https://github.com/ziglang/zig/issues/16624#issuecomment-1801175600.
        .abi = if (tag == .linux) .gnu else null,
      }),
      .optimize = .ReleaseSmall,
    }),
  });

  var version_buf: [64]u8 = undefined;
  const version = try readVersionFile(b, &version_buf);
  var quoted_version_buf: [64]u8 = undefined;
  const quoted_version = try std.fmt.bufPrint(&quoted_version_buf, "\"{s}\"", .{ version });
  lib.root_module.addCMacro("CONFIG_VERSION", quoted_version);

  lib.root_module.addIncludePath(b.path("native/include/share"));
  lib.root_module.addIncludePath(
    switch (tag) {
      .windows => b.path("native/include/windows"),
      else => b.path("native/include/unix"),
    }
  );

  const hot_c_flags: []const []const u8 = if (tag == .windows)
    &.{ "-std=gnu99", "-O2", "-DNDEBUG", "-fstrict-aliasing" }
  else
    &.{ "-std=gnu99", "-O2", "-DNDEBUG", "-fstrict-aliasing", "-fvisibility=hidden" };

  const cold_c_flags: []const []const u8 = if (tag == .windows)
    &.{ "-std=gnu99", "-Os", "-DNDEBUG", "-fstrict-aliasing" }
  else
    &.{ "-std=gnu99", "-Os", "-DNDEBUG", "-fstrict-aliasing", "-fvisibility=hidden" };

  const cpp_flags: []const []const u8 = if (tag == .windows)
    &.{ "-std=c++11", "-Os", "-DNDEBUG", "-fstrict-aliasing" }
  else
    &.{ "-std=c++11", "-Os", "-DNDEBUG", "-fstrict-aliasing", "-fvisibility=hidden" };

  lib.root_module.link_libc = true;
  // Hot interpreter & SIMD JNI string bridge compiled at -O2 (JS_CallInternal is ~56% of CPU).
  lib.root_module.addCSourceFiles(.{
    .files = &.{
      "native/jni_string_util.c",
      "native/quickjs/quickjs.c",
    },
    .flags = hot_c_flags,
  });
  // Cold Unicode/RegExp tables and glue stay at -Os to keep mobile/desktop binary size compact.
  lib.root_module.addCSourceFiles(.{
    .files = &.{
      "native/common/context-no-eval.c",
      "native/common/finalization-registry.c",
      "native/common/global-gc.c",
      "native/quickjs/cutils.c",
      "native/quickjs/dtoa.c",
      "native/quickjs/libregexp.c",
      "native/quickjs/libunicode.c",
    },
    .flags = cold_c_flags,
  });

  lib.root_module.link_libcpp = true;
  lib.root_module.addCSourceFiles(.{
    .files = &.{
      "native/Context.cpp",
      "native/ExceptionThrowers.cpp",
      "native/InboundCallChannel.cpp",
      "native/OutboundCallChannel.cpp",
      "native/quickjs-jni.cpp",
    },
    .flags = cpp_flags,
  });

  const install = b.addInstallArtifact(lib, .{
    .dest_dir = .{
      .override = .{
        .custom = dir,
      },
    },
  });

  b.getInstallStep().dependOn(&install.step);
}

fn readVersionFile(b: *std.Build, version_buf: []u8) ![]const u8 {
  const version = try std.Io.Dir.cwd().readFile(
    b.graph.io,
    "native/quickjs/VERSION",
    version_buf,
  );

  return std.mem.trim(u8, version, "\r\n");
}
