# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: the verified checkpoint is the current private `main`
slice on base `1d1c32e`, with 278 passing hermetic tests, 18 passing real two-VM SSH
integration tests, and ten passing on-device Android instrumentation tests. Den pid
listing, attach-existing/detach-viewer operations, the attach-ready handshake and
the generic host route bridge are implemented on `feat/android-attach-existing`.
The worktree adds the binary route codec, no-PTY cbssh adapter, a typed ClientRequest
endpoint (49 tests; independent re-review found no blocking, high, or medium issues),
a client session (52 tests; named input cannot be redirected by host focus and
host-driven tab mutations update UI state), and a visible Compose
Connect/list/takeover/tab/detach/reconnect workflow. Terminal rendering uses
`org.connectbot:termlib:0.4.0` with a per-leg emulator registry: real VT rendering,
special keys, bracketed paste, resize with verified rows/columns ordering, and the
fixed 1000-line scrollback are all proven on the emulator, including an end-to-end
test where remote `stty size` reported the resized geometry through the whole
termlib-to-remote-PTY chain. The headless
den-d VM runs host builds and verifies the APK label `Den`. The separate den-e
emulator VM (4 vCPUs, 8 GiB RAM, 40 GiB disk) is booted and provisioned on the right
niri output, and its API 37 x86_64 AVD passed listing, takeover, tab switching,
detach, reconnect, visible host-key error, host-close auto-detach, live remote-shell
keyboard/paste/resize, and the focused termlib JNI/VT/keys/paste/resize/scrollback
tests. Physical phone, separate windows, creation, public visibility, branch protection,
and release publication remain later approvals.

Read [FIRST-RELEASE.md](FIRST-RELEASE.md) first. It is the authoritative scope for the
first emulator-tested release: existing workspaces and real tabs only, tab switching,
routed whole-workspace takeover, explicit attach/detach/reconnect, two-VM integration
tests, and host/GitHub APK builds.

## Current scaffold

- `core` is pure Kotlin and contains wire-type den list and zmx name parsing, capability
  negotiation, attach planning, local real-tab filtering, session identity, root-only
  and tab-only workspace enumeration, app-local tab selection, viewer route validation,
  hardened shell quoting, and fail-closed query/claim/focus/attach-existing/detach-viewer
  command construction with exact `DEN_ATTACH_READY`, `DEN_ROUTE`, and `DEN_CLIENT`
  context. Listing requires capability 16; takeover and reconnect additionally require
  capability 32 before mutation.
- `core` also provides a suspend `WorkspaceController` with capability-checked listing,
  root-first takeover over one shared route, app-local selection, validated reconnect
  over a fresh transport and route, selective claim retry, bounded exact legacy-route
  cleanup, terminal-leg input/output and resize access, exact failure compensation,
  and idempotent detach. A closed controller fails fast instead of reusing a closed
  transport. Fake-transport tests prove command and cleanup order.
- `core` also provides the typed routed `ClientRequest` endpoint with bounded
  buffered bytes and outbound queue frames, a Close handshake, and an after-close
  callback. It has 49 tests, and an independent re-review found no blocking, high,
  or medium issues.
- `app` contains the cbssh transport with literal private-LAN validation, strict
  host-key and public-key authentication, concurrent exec draining, a 10 second exec
  timeout, a 16 MiB per-stream cap, PTY attach handshake, concurrent attach
  stdout/stderr draining, terminal input/output/resize, and remote forwarding. Ready and structured-error markers use
  stdout, so parsing does not depend on a server merging PTY stderr. Unexpected remote
  EOF is exceptional; local close is normal. `DenClientSession` wires the controller,
  endpoint, and route bridge into one session (52 tests; named input cannot be
  redirected by host focus, and host-driven tab mutations update UI state). A visible
  Compose workflow now covers Connect, list, takeover, tab switching, terminal I/O,
  detach, and reconnect. Rendering uses termlib `Terminal` composables backed by a
  per-leg `DenTerminalRegistry` that keys emulators by exact attach-leg identity, so
  reconnect closes and recreates emulators instead of reusing stale native state; a
  bounded raw buffer remains only as a fallback. A debug-only activity and ten
  androidTest cases exercise the real workflow and the termlib proofs on the
  emulator. The manifest includes the Android Internet permission.
- `:app:sshIntegrationTest` runs real server tests separately and is never up-to-date.
  The default unit-test task excludes `*IntegrationTest`, and `.github/workflows/build.yml`
  runs the hermetic core/app tests, lint, and both debug APK builds using the
  GitHub-hosted Android SDK.

Previous transport checkpoint, verified inside den-d in evidence `run.cBgXm6` using
separate test, lint, and assemble invocations:

```sh
gradle --init-script ci/maven-central-mirror.init.gradle \
  :core:test :app:testDebugUnitTest --rerun-tasks
gradle --init-script ci/maven-central-mirror.init.gradle :app:lintDebug
gradle --init-script ci/maven-central-mirror.init.gradle :app:assembleDebug
```

Result: 67 tests, 0 failures, 0 errors, 0 skipped; all 29 test tasks executed; lint and
`assembleDebug` passed. This is 57 core tests plus 10 app tests; the 11 real integration
tests are excluded from the hermetic task. Twelve JUnit XML files are saved in the
evidence directory. The sideloadable APK is also saved there: 16,127,611 bytes with
SHA-256 `448f4858b8f8be5236424ac347c8450b69233ea632aeb4b94f67cebf457701d0`.
`aapt2 dump badging` verifies package `de.pandale.den.android`,
`application-label:'Den'`, and `android.permission.INTERNET`. GitHub run 51367371029
also passed the full build for the previous clean commit `4e213b4`.

Real two-VM evidence `ssh-run.qiPYRp` records 11 additional tests with zero failures,
errors, or skips and fresh saved JUnit XML. They cover strict key rejection, large exec
drains, the wired 16 MiB overflow and post-cap reuse, exec timeout and reuse, PTY
input/resize, normal local close, exceptional remote EOF, post-close exec,
claimed-by-other, binary forwarding, and real den workspace takeover/detach. Both
reconnect variants assert a real route Close request, remote attach-leg termination,
and exactly one claim; one cleans exact legacy routes and the other drops the old
transport first. Candidate den-c evidence `attach-ready-review4-workspace.log` records
828 passed, 0 failed, and 3 ignored across 21 suites, followed by a successful build.
All of this is host-JVM evidence, not Android runtime proof.

## Current checkpoint

Den-d evidence `run.c9ofTY` records 278 hermetic tests with zero failures, errors or
skips across 22 XML files, followed by lint and both APK assemblies. Build heaps are
phase-specific because den-d is fixed at 2 GiB: tests and lint use a 512m Gradle heap
with a 192m Kotlin daemon, and the assemble-only invocations use a 768m Gradle heap
after the Kotlin daemons stop. The checkpoint app APK is 33,679,380 bytes with
SHA-256 `7678a14f202fdd65b601d2d0acc2668b938aa671d32d29bce9acc98ef4f00d41`; the
androidTest APK is 1,167,576 bytes with SHA-256
`5ca71af2970b5aced8b8fee609b09cacc210461fc750a8e0aef6e97d32578640`. `aapt2` verifies
package `de.pandale.den.android`, application label `Den`, and the Internet
permission, and the APK content listing contains `lib/x86_64/libjni_cb_term.so`.
The app APK is sideloadable with real termlib VT rendering.

Real two-VM evidence `ssh-run.u24BJm` records 18 tests with zero failures, errors or
skips across 3 XML files (12 CbsshIntegration, 2 DenClientSessionIntegration, 4
DenWorkspaceIntegration), using real den-c and the real route-helper, including a
Close reply DATA + app CLOSE before the detach callback. These are host-JVM results
run against the exact `run.c9ofTY` source.

Den-e evidence `emu-run.WzgWRnmr` records `OK (10 tests)` on the API 37 x86_64 AVD
using the exact `run.c9ofTY` APKs. The five acceptance tests cover real listing,
whole-workspace takeover, existing-tab switching, explicit detach, reconnect identity
preservation, a visible wrong-host-key error, real host-close auto-detach, and a live
remote bash session where typed keys, pasted text, and a resize all reached the
remote PTY (remote `stty size` reported `33 101` after `emulator.resize(33, 101)`,
proving the columns-to-widthChars and rows-to-heightRows mapping end to end). The
five focused termlib tests prove ANSI/VT parsing with URL extraction, byte-exact
special keys (Up, Enter, Ctrl-C), bracketed paste wrapping only when mode 2004 is
enabled, resize callback rows/columns/pixel ordering, and the 1000-line scrollback
cap. Logcat records the x86_64 `libjni_cb_term.so` native load and shows no fatal
exceptions, ANRs, or native crashes. All five screenshots were inspected, including
`shot-terminal-input.png` showing the live remote shell with executed key and paste
input rendered by termlib.

Previous endpoint checkpoint, retained as history: base commit `dd4e382` is pushed to
private `main`; GitHub build `51398194811` passes. Den-d evidence `run.viz7K3`
recorded 98 hermetic tests with zero failures, errors or skips across 14 XML files,
followed by lint and APK assembly; that checkpoint APK was 16,147,928 bytes with
SHA-256 `472092d522138236a648c02bda660fdde06a7efc254bfaaf8ba9a7bb3146366a`. Real
two-VM evidence `ssh-run.OGqvfm` recorded 14 tests with zero failures, errors or
skips, including a real den UNIX ClientRequest and answering CLOSE through the
Android endpoint, plus a slow 3 MB remote-exit tail with exact content, exit status
and capped stderr. The unfixed tail regression remains in `ssh-run.OD1B7s` (1,138,688
of 3,000,000 bytes), and fixed evidence `ssh-run.brkOcJ` passes all 13 tests in that
slice. Den evidence commit `1c0d72f` updated the VM runners to defaults of 98
hermetic and 14 real tests at that time; den CI `51398360369` passes.

## Library spikes

- cbssh 0.6.16 is the integrated Maven dependency. A current-upstream submodule was
  rejected because this SHA-256 repository cannot contain a SHA-1 submodule. The
  stable release exposes the required APIs and is the version exercised by
  `ssh-run.qiPYRp`; no upstream source is vendored.
- cbssh: selected host-JVM tests pass in run 51346841435. Two real OpenSSH remote-
  forwarding runs in disposable den-c evidence `cbssh-payload-20261223-154759` also
  delivered exact 300-byte and 500-byte binary payloads in both directions with zero
  failures. This is host-JVM evidence, not Android runtime or external-bind proof.
- termlib: `org.connectbot:termlib:0.4.0` is the integrated Maven dependency;
  read-only source review verified it is source-identical to reviewed pin
  `fd428c04` for `lib/src`. Emulator evidence `emu-run.WzgWRnmr` proves the x86_64
  JNI load, real VT rendering, byte-exact special keys, bracketed paste, resize
  rows/columns/pixel ordering (also end to end against a remote PTY), and the fixed
  1000-line scrollback cap. Scrollback is fixed upstream at 1000 lines;
- `ci/maven-central-mirror.init.gradle` avoids the Maven Central HTTP 429 seen in run
  51345461677.

## Historical plans

The remaining Markdown files are preserved research and earlier proposals. They are
not the current implementation contract. In particular, the Termux/VPN-first plan and
the earlier app plan predate the decisions to use a native app, LAN only, existing
sessions only, and routed whole-workspace takeover.

- [software-development-plan.md](software-development-plan.md)
- [ssh-docking.md](ssh-docking.md)
- [lan-client-app-plan.md](lan-client-app-plan.md)
- [ux-acceptance.md](ux-acceptance.md)
- [research/existing-tools.md](research/existing-tools.md)
- [headscale-later.md](headscale-later.md)

Headscale and physical-phone work remain later decisions.
