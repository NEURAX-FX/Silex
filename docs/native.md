# Native transactions

## Build and run

Use Zig 0.16, GraalVM 25 (`JAVA_HOME`) and the system C headers. On Fedora install `zig systemd-devel libcurl-devel libarchive-devel openssl-devel squashfs-tools librsvg2-tools dnf5daemon-server patchelf`. Run as the desktop user, with the system bus and a Polkit agent. Do not start the GUI with sudo.

```sh
(cd native && zig build -j1 -Doptimize=ReleaseSmall)
./gradlew :desktop:run --max-workers=1
```

The build puts `libsilex.so`, `libsx-dnf5.so` and `libsx-appimage.so` under `native/zig-out/lib` and `silex-appimage-worker` under `native/zig-out/bin`. Keep the sibling `bin` and `lib` directories together when distributing. `SILEX_NATIVE_DIR` overrides the library directory (normally `../lib` relative to the executable); `silex.plugin.dir` selects a separate trusted plugin directory for tests. `zig build core -Djni=false -j1` builds the standalone core and header without Java. The shipped native implementations, including the JNI entry points, are Zig. The header is the language boundary; the C test executables are independent SDK consumers.

The [Linux Native Image workflow](../.github/workflows/linux-native.yml) runs `:desktop:linuxNativeDistribution` on native ARM64 and x86-64 GitHub runners. The workflow uses `-Psilex.imageBuilderHeap=8g -Psilex.imageBuilderThreads=4` on the hosted builders only. The local defaults remain 1,280 MiB and one thread. The runtime heap limit is separate from the builder's heap and from total PSS. Download the artifact for the target architecture, unzip it, run `sha256sum -c *.tar.gz.sha256`, then unpack the tarball. The complete Nucleus runtime, including `bin/lib` and its Skiko library, must accompany `bin/silex-desktop`. Do not set `SILEX_NATIVE_DIR` or `SILEX_APPIMAGE_WORKER` for a standard installation.

## Architecture

The AppStream library knows nothing about transactions. The desktop offers each explicit `pkgname` separately and checks it by exact name with DNF5. Component IDs, release history and bundle IDs are not RPM installation candidates. Ctrl+P opens installed software, Ctrl+U shows updates, Ctrl+I imports an AppImage and Ctrl+J toggles the shared queue without leaving the current page. Expand an application for package changes and options. Edits automatically invalidate and recompute the preview. Only explicit confirmation starts execution.

RPM cleanup and recommended-package settings apply to the current DNF goal only. Keeping a package for this transaction does not change its installation reason. Marking it as manually installed is a separate, immediately confirmed action: it uses `dnf5 mark user` via Polkit (`pkexec` outside root) because the daemon has no mark operation. The remaining changes must be reviewed again. Provider selections are exact version and repository requests, not overrides of the dependency solver. The final plan includes all removals, replacements and downgrades.

`backend` owns Kotlin state and serializes prepared handles on an IO dispatcher. Queries open short-lived independent handles. JNI borrows a receiver only on the calling thread; byte arrays carry standard UTF-8, not modified UTF-8. `NativeCalls.accept` is registered in the backend JAR's Native Image JNI metadata. No JVM references survive a native operation. Logs retain the last 128 entries, problems 64, progress 32 and live events 48, with individual event strings limited to 1,024 UTF-16 code units. Plans and required package data are not truncated.

`native/core/core.zig` validates plugins, copies requests, brokers questions and tracks the cancellation window. Each backend group resolves as a unit. Preview retains a sorted multiset of fingerprints of material changes, not a live daemon goal. Execution re-resolves, compares row identities including versions, origin, sizes, reasons and backend data, and executes that fresh goal only on agreement. Changes to a queue or a stale revision prevent execution. A changed plan returns to review. Successful groups leave the queue; failure or cancellation stops later groups. This is not distributed atomic commit. A refresh generation invalidates displayed package status after execution.

DNF5 uses `org.rpm.dnf.v0` on the system bus. One session holds all requested RPM actions for one goal. The daemon handles dependency resolution, downloads, verification, Polkit and RPM execution. Its key-import question must be answered explicitly. Download cancellation is not offered during an RPM commit. Installed-only queries disable loading available repositories. Replacement removals are separate rows. Version locking, history/undo/redo and offline operations require future negotiated extensions.

## Writing a plugin

Use [silex.h](../native/include/silex.h) as the ABI definition. The [Zig DNF5 descriptor](../native/backends/dnf5/plugin.zig) and [complete C fixture](../native/tests/mock.c) illustrate two languages. The latter includes a typed extension, questions, cancellation and teardown. To build it in isolation:

```sh
mkdir -p build/sdk-example
cc -std=c11 -D_GNU_SOURCE -fPIC -shared -Inative/include native/tests/mock.c -o build/sdk-example/libsx-mock.so
```

1. Export `silex_backend(abi, host_size)` as an unmangled C symbol from `libsx-<id>.so`. Return a static `sx_backend` or NULL. ABI is major:minor, 16 bits each; accept a matching major and no newer minor than the host supports. Check sizes before reading fields. Fields grow by appending. The core rejects incomplete callbacks, incompatible descriptors and empty IDs. Discovery loads native code: never scan an untrusted directory.
2. Advertise exact actions with `SX_CAP(action)` and independent feature bits. `open` returns instance state; `close` releases it. `query` sends `SX_PACKAGE` rows with exact installable `after`, origin, and installed/update flags. Return `SX_UNSUPPORTED` for unsupported features. For advanced APIs, `extension` checks name, ABI and requested minimum size before returning a borrowed function table. The table must not outlive the plugin. The mock's `test.counters` demonstrates negotiation.
3. `prepare` must not change the system. Solve the full request array and send every `SX_CHANGE` including indirect changes. Use `SX_SIZE_UNKNOWN` when sizes are unavailable, not zero. Disk is a signed delta. Fill `size` on every event. A successful plan is non-null, backend-owned and immutable. `destroy_plan` runs on every non-null output, even if preparation fails. `execute` must reject stale inputs before mutation. Only the core produces terminal results.
4. All strings are NUL-terminated UTF-8, borrowed only for the call. Never transfer allocator ownership. Do not retain a host, callback payload or request without copying. No exceptions may cross the ABI. Serialize calls per instance. Callbacks run synchronously on the calling thread. Only `sx_cancel` and `sx_answer` may race the owner; never destroy an active handle. `ask` blocks until answered or cancelled. Set `SX_CANCELLABLE` only during interruptible stages and check `cancelled` before irreversible work.
5. A consumer calls `sx_discover`, `sx_open`, `sx_create`, `sx_put`/`sx_remove`, `sx_resolve`, then `sx_execute` with the reviewed `sx_revision`. Replace by exact request name within a backend. Release transactions before `sx_close`. See [the ABI consumer](../native/tests/abi.c).

ABI 1.1 adds `SX_CAP_RELATIONS` and the `SX_RELATIONS`, `SX_PROVIDERS` and `SX_REQUIRED_BY` queries (see `silex.h`), plus `SX_WEAK_DEPENDENCY` and `SX_UNUSED` reasons. The DNF plugin accepts an optional JSON policy on the first request, e.g. `{"clean":false,"weak":true,"exclude":"optional-a,optional-b"}`. `SX_MARK_USER` must be submitted alone and requires an installed package name and exact EVR.arch.

## AppImage

The plugin spawns a single-use worker over an inherited Unix sequenced-packet socket. It verifies and stages the entire group before publication. Under the registry lock, sibling hard links preserve old files, including desktop entries and current-version links. On failure the worker restores them in reverse order. The next locked open rolls back an interrupted publication or finishes cleaning up a committed one. Custom installation volumes must support hard links, symlinks and atomic renames. External readers can see individual renames during publication; the guarantee does not extend across package managers.

Type 1 ISO 9660 and Type 2 SquashFS AppImages are inspected without executing the runtime. Only selected archive entries are read. Menu entries use a generated executable path, not the archive's `Exec`. PNG icons are size-bounded, and SVG icons are rasterized to PNG via `rsvg-convert` with a fixed viewport, timeout and address-space limit. Import software from trusted publishers; a digest verifies bytes, not publisher identity.

`name` is a stable ASCII application ID. `source` may be an absolute local path, HTTPS URL, `zsync|URL` or `gh-releases-zsync|owner|project|tag|asset-glob`. HTTP is allowed for loopback test servers. `options` is a UTF-8 JSON object. For example:

```json
{"directory":"/home/alice/Applications","desktop":true,"retain":2,"github":"owner/project","tag":"v*","asset":"*.AppImage","arch":"aarch64","version":"v2.*"}
```

Omit `source` for repository selection. `tag` defaults to `latest`. `update` overrides embedded update information; `sha256` pins the current download, not all future upgrades. `retain` counts old versions (0–32). Store records under `$XDG_DATA_HOME/silex/appimages`, images under `directory/<id>` (default `$XDG_DATA_HOME/silex/images/<id>`), menu entries under `$XDG_DATA_HOME/applications`. The default XDG data home is `~/.local/share`.

The queue shows one progress bar per image, including the resumed prefix and reused blocks. It reports installation only after the whole AppImage group has been published. For direct downloads without a declared version the preview omits the internal content identifier.

Validated transfers use up to four ranges from 256 KiB, direct positional writes, a contiguous resumable prefix keyed to the plan, and full-file fallback if ranges are ignored. The zsync rolling checksum locates blocks even when offsets shift. After strong block comparison, up to 128 disjoint gaps are fetched before falling back to a complete response. The whole file is streamed through SHA-256 and, for zsync, checked against the manifest SHA-1. Without a validator or checksum, download a single complete response; an unchanged URL alone cannot establish freshness. Keep a checksum or a versioned release source for reliable updates.

## Reproducible checks

```sh
(cd native && zig build test test-libs install -j1 -Doptimize=ReleaseSmall)
python3 native/tests/appimage.py
./gradlew :backend:test :desktop:test --max-workers=1
# Root only, on a machine with bubblewrap, createrepo_c, rpmbuild, Polkit and DNF5:
(cd native && zig build test-rpm -j1 -Doptimize=ReleaseSmall)
```

The AppImage integration test needs `mksquashfs`, `unsquashfs`, `zsyncmake`, `genisoimage`, `rsvg-convert` and Python 3. It uses a temporary XDG home and a loopback HTTP server. Set `SILEX_TEST_GITHUB=1` to also download two public appimagetool releases, update and roll back without launching either image. `SILEX_TEST_LIB` selects the installed library directory.

The RPM test also needs `rpm-sign`, GnuPG, OpenSSL, Python D-Bus, PyGObject and python-pam. It refuses to run on the host database. Bubblewrap isolates the system bus, RPM database, PAM stack and temporary admin identity from the host. The test signs both metadata and packages, checks refusal, then uses an unprivileged DNF5 client with a test Polkit agent and real PAM checks. It does not exercise a graphical password dialog.

## Acceptance report — Fedora 45 aarch64

System: Zig 0.16.0, GraalVM CE 25.0.2+10.1, DNF5 5.4.10.0, systemd 262.2. The [hosted Linux build](https://github.com/NEURAX-FX/Silex/actions/runs/52962584172) compiled ARM64 and x86-64 Native Images and ran both packaged executables in daemon mode. The ARM64 archive was also exercised on Fedora under KWin Wayland. No x86-64 graphical session was tested.

- DNF5: the isolated client rejected the repository key, then checked its fingerprint and approved it. Polkit issued `Repo.confirm_key` and `execute_trusted_transaction` challenges, both verified through private PAM. The daemon installed a primary package and dependency, then resolved upgrade, reinstall, removal and installation together. File and RPM database checks confirmed version 2.0, restoration of a missing dependency file by reinstall, downgrade to 1.0 and final removal.
- AppImage: Type 1 ISO, Type 2 SquashFS, PNG, SVG, sanitized desktop entries, history, four ranges, interrupted resume, full fallback, wrong digest and stale input passed. With a 73-byte shift the rolling zsync matcher fetched 4,096 of 655,433 bytes. Tests covered failed staging, mid-publication rollback, interrupted rollback and committed-journal cleanup. The public `AppImage/appimagetool` ARM64 releases were installed at 1.9.0, updated to 1.9.1, rolled back and removed without executing the downloaded payloads.
- KWin Wayland: the JVM [installed list](screenshots/installed.png) and [review](screenshots/transaction.png) used a temporary XDG home. The packaged Native Image imported two loopback URLs in a single transaction. [Parallel download](screenshots/progress.png) displayed four separate ranges. Both current links and desktop entries were present after the completion page appeared. No library or Worker path override was used.

### Memory observations

These are **sampled** high-water observations, not additive totals. PSS and SwapPss came from `/proc/<pid>/smaps_rollup`. The 128 MiB goal applies to the full Native Image GUI, not the JVM or backend processes. Each ARM64 batch used a 1240 × 820 window under a private KWin Wayland compositor with Mali-G720, Zink and PanVK, `-Xmx32m -Xmn3m`, and a 120 ms interval plus sampling overhead. The initial run collected 372 samples; the [bounded-preview build](https://github.com/NEURAX-FX/Silex/actions/runs/52967203115) collected 368. These are single runs on a device under variable memory pressure, not a controlled estimate of savings.

| Process or allocation | Observation | Scope |
| --- | ---: | --- |
| ARM64 Native Image, initial batch | 185,881 KiB PSS | Discovery, import, review, two downloads and completion |
| ARM64 Native Image, bounded previews | 169,275 KiB PSS | Same workflow; peak at 6.86 s, before the download worker was observed |
| AppImage worker, bounded-preview batch | 5,064 KiB PSS | Direct child, excluding extractors; GUI peak during worker samples: 116,851 KiB |
| JVM GUI | 313,128 KiB PSS | Highest observed across desktop runs; exceeds 128 MiB |
| JVM GUI, final navigation run | 294,413 KiB PSS | 18 s, approximately 350 ms sampling interval |
| AppImage worker | 4,685 KiB PSS | 39 worker processes sampled at approximately 2 ms; excludes extractor subprocesses |
| DNF5 daemon | 90,611 KiB PSS | System service during host package query, not private RPM fixture |
| GUI DMA-BUFs | 16,875,520 bytes | Open system-exported buffers deduplicated by inode at one point, not total GPU memory |

The device uses compressed swap. The final navigation run also reached 187,592 KiB GUI SwapPss, not necessarily at the same instant as peak resident PSS. Private Mali allocations could not be attributed reliably. Do not infer total GPU usage from DMA-BUF sizes.

A separate startup profile showed substantial resident mappings for executable code, Skiko, system fonts and the graphics driver in addition to anonymous memory. Reducing the Java heap alone did not achieve 128 MiB. Some device runs were terminated by the kernel under memory pressure. A completed run is not a guarantee of stability under that pressure.
