# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: architecture and acceptance contract are defined. There
are 67 passing hermetic unit tests and 11 passing real two-VM SSH integration tests.
Den pid listing, attach-existing/detach-viewer operations, and the attach-ready
handshake are implemented on `feat/android-attach-existing`; the live-viewed routed
Restore guard has focused VM coverage. Host CLI is implemented with the accepted
den-only race; no zmx changes are planned. The headless den-d VM runs host builds and
verifies the APK label `Den`. The SSH adapter is verified on the host JVM, but Android
runtime, the Compose workspace UI, terminal rendering, and emulator/device tests remain
pending. SDK provisioning is approved inside den-d; emulator system images and
acceptance still need an explicit memory target.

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
  transport. Fifteen fake-transport tests prove command and cleanup order.
- `app` contains the cbssh transport with literal private-LAN validation, strict
  host-key and public-key authentication, concurrent exec draining, a 10 second exec
  timeout, a 16 MiB per-stream cap, PTY attach handshake, concurrent attach
  stdout/stderr draining, terminal input/output/resize, and remote forwarding. Ready and structured-error markers use
  stdout, so parsing does not depend on a server merging PTY stderr. Unexpected remote
  EOF is exceptional; local close is normal. The Compose activity is still minimal;
  workspace UI and terminal rendering are not implemented yet. The manifest includes
  the Android Internet permission.
- `:app:sshIntegrationTest` runs real server tests separately and is never up-to-date.
  The default unit-test task excludes `*IntegrationTest`, and `.github/workflows/build.yml`
  runs the hermetic core/app tests, lint, and a debug APK build using the
  GitHub-hosted Android SDK.

Verified inside den-d, not on the workstation, in evidence `run.cBgXm6` using separate
test, lint, and assemble invocations:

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
  Google Maven Central mirror. Emulator ABI/JNI, resize, keys, paste, and scrollback
  remain unverified.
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
