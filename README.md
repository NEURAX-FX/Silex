# Silex

A simple package manager frontend.

![Silex Discover](docs/screenshots/discover.png)

## Status

**Early development (`v0.1.0` — pre-alpha).**

- **Implemented:** AppStream browsing, DNF5 and AppImage management, shared queue, change review and execution.
- **Planned:** Additional backends including Flatpak, and repository management actions.

## Modules

- `appstream` — Pure-Kotlin/JVM AppStream XML parser, multi-format catalog decompressor (`gzip`, `xz`, `zstd`, `bzip2`), locale fallback, component merging, lazy/eager pool indexing, and icon resolver (GraalVM Native Image friendly).
- `desktop` — Linux desktop client built with Compose Multiplatform, Nucleus Framework (no-AWT Tao backend), and Miuix.
- `native` — Zig core, DNF5 and AppImage plugins, on-demand worker and [C ABI SDK](docs/native.md).
- `backend` — Kotlin transaction API, state flows and JNI bridge.
- `examples` — CLI example for inspecting local system AppStream catalogs.

## Requirements

- Linux desktop environment with system AppStream metadata (e.g. Fedora, Flatpak)
- Local GraalVM 25 with `JAVA_HOME` set. Automatic JDK downloads are disabled.
- Zig 0.16, libsystemd, libcurl, libarchive and OpenSSL development files, squashfs-tools and `rsvg-convert`. See [build and test instructions](docs/native.md).

The [Linux Native Image workflow](.github/workflows/linux-native.yml) builds ARM64 and x86-64 archives. Verify the included checksum, extract the archive and launch `silex/bin/silex-desktop`. Keep the `bin` and `lib` directories together. Running the native build does not require a JDK.

## Usage

```bash
# Run the desktop client
./gradlew :desktop:run

# Run unit tests
./gradlew :nativeTest :backend:test :appstream:test :desktop:test

# Inspect local AppStream catalogs from the CLI
./gradlew :examples:run --args="summary"
```

## Design

UI architecture, visual constraints, and UX guidelines are documented in [DESIGN.md](DESIGN.md).
