# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: the verified checkpoint is the current private `main`
slice on base `dd4e382`, with 270 passing hermetic tests, 18 passing real two-VM SSH
integration tests, and four passing on-device Android acceptance tests. Den pid
listing, attach-existing/detach-viewer operations, the attach-ready handshake and
the generic host route bridge are implemented on `feat/android-attach-existing`.
The worktree adds the binary route codec, no-PTY cbssh adapter, a typed ClientRequest
endpoint (49 tests; independent re-review found no blocking, high, or medium issues),
a client session (52 tests; named input cannot be redirected by host focus and
host-driven tab mutations update UI state), and a visible Compose
Connect/list/takeover/tab/raw-I/O/detach/reconnect workflow. Raw Compose output
remains an interim preview, not a VT terminal; termlib
JNI/keys/paste/resize/scrollback remains unimplemented and unproven. The headless
den-d VM runs host builds and verifies the APK label `Den`. The separate den-e
emulator VM (4 vCPUs, 8 GiB RAM, 40 GiB disk) is booted and provisioned on the right
niri output, and its API 37 x86_64 AVD passed listing, takeover, tab switching,
detach, reconnect, visible host-key error, and host-close auto-detach tests.
Physical phone, separate windows, creation, public visibility, branch protection,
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
  Compose workflow now covers Connect, list, takeover, tab switching, raw I/O, detach,
  and reconnect; its raw output view is an interim preview, not a VT terminal, and
  termlib rendering is not integrated yet. A debug-only activity and four androidTest
  cases exercise the real workflow on the emulator. The manifest includes the Android
  Internet permission.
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

Den-d evidence `run.vnO35A` records 270 hermetic tests with zero failures, errors or
skips across 21 XML files, followed by lint and both APK assemblies. The checkpoint
APK is 16,259,763 bytes with SHA-256
`24b788ebf32441f09ea2e5b52e64e6e1135ea1ba38afc0a0e0c27630debeb0b1`; the androidTest
APK is 1,134,250 bytes with SHA-256
`2864bed91efa5025cc82c9466b1028aa4ee9546c14bb0be4d487d2a080150abb`. `aapt2` verifies
package `de.pandale.den.android`, application label `Den`, and the Internet
permission. The app APK is sideloadable but still has interim raw terminal output.

Real two-VM evidence `ssh-run.2SU3I3` records 18 tests with zero failures, errors or
skips across 3 XML files (12 CbsshIntegration, 2 DenClientSessionIntegration, 4
DenWorkspaceIntegration), using real den-c and the real route-helper, including a
Close reply DATA + app CLOSE before the detach callback. These are host-JVM results.

Den-e evidence `emu-run.FWhIO7-all` records `OK (4 tests)` on the API 37 x86_64 AVD
using the exact `run.vnO35A` APKs. The tests cover real listing, whole-workspace
takeover, existing-tab switching, explicit detach, reconnect identity preservation,
a visible wrong-host-key error, and real host-close auto-detach. All four screenshots
were inspected. `secret-scan.txt` records zero findings across 10 files and 8 actual
secret patterns; `den-c-cleanup.txt` records an empty isolated zmx list, no route
bridge process, and no client route socket. Termlib rendering and the remaining
failure/rotation/network cases are still pending.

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
- termlib: run 51346841435 built the host JNI library and executed
  `:lib:testDebugUnitTest` filtered to `PipelineThreadingTest` successfully using the
  Google Maven Central mirror. Read-only source review verified that published
  `org.connectbot:termlib:0.4.0` is source-identical to reviewed pin `fd428c04` for
  `lib/src` and includes x86_64 JNI, Compose rendering, special keys, bracketed paste,
  resize, and a fixed 1000-line scrollback. It is not integrated yet; resolved AAR/APK
  contents and emulator ABI/JNI, resize, keys, paste, and scrollback remain unverified.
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
