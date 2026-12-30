# Silex

A simple package manager frontend.

![Silex Discover](docs/screenshots/discover.png)

## Status

**Early development (`v0.1.0` — pre-alpha).**

- **Implemented:** Pure-JVM AppStream metadata parser and catalog pool, live filesystem watching, icon/screenshot loading, and the desktop catalog UI (Discover, Categories, Search, App Details, Sources, Settings, and Diagnostics).
- **In progress / planned:** Package manager backends (DNF/RPM, Flatpak, etc.), global transaction queue, install/update/remove execution, and repository management actions.

## Modules

- `appstream` — Pure-Kotlin/JVM AppStream XML parser, multi-format catalog decompressor (`gzip`, `xz`, `zstd`, `bzip2`), locale fallback, component merging, lazy/eager pool indexing, and icon resolver (GraalVM Native Image friendly).
- `desktop` — Linux desktop client built with Compose Multiplatform, Nucleus Framework (no-AWT Tao backend), and Miuix.
- `examples` — CLI example for inspecting local system AppStream catalogs.

## Requirements

- Linux desktop environment with system AppStream metadata (e.g. Fedora, Flatpak)
- JDK 25 / GraalVM 25

## Usage

```bash
# Run the desktop client
./gradlew :desktop:run

# Run unit tests
./gradlew :appstream:test :desktop:test

# Inspect local AppStream catalogs from the CLI
./gradlew :examples:run --args="summary"
```

## Design

UI architecture, visual constraints, and UX guidelines are documented in [DESIGN.md](DESIGN.md).
