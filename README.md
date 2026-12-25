# den-android

Native Android client for den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status: version 0.2.4 adds configured `[[tools]]` launchers from Android
and Neovim, text and image clipboard sharing, mouse-aware touch input including
held taps, restore only from attached tab pages, and workspace root plus two-tab
geometry. Configured tools and clipboard integration require den/dend 0.10.12 or
newer. The existing-workspace and real-tab scope keeps an explicit New workspace
action that runs den's remote fzf picker and attaches the selected workspace
without changing the non-creating takeover path.
Sensitive SSH fields use native secure input without IME suggestions or personalized
learning. Material 3 tabs route real keyboard input to the selected termlib emulator,
including after tab switches and reconnects. The terminal supports full-width
scrolling, local scrollback, page gestures, and stays usable above the IME. Stale
routes reconnect automatically after app switching and lock/unlock. A separate
Settings page persists Light, Dark, and System app themes, Default and Catppuccin
terminal palettes, Custom/Light/Dark/System terminal color modes, System monospace
or JetBrains Mono NF fonts, terminal font size, and extra-keys enabled state,
visibility, and order. Custom preserves the selected terminal palette; Light uses
Catppuccin Latte, Dark uses Catppuccin Mocha, and System follows Android day/night.
A native tab overview selects tabs, and an Android Keystore encrypted record
restores the selected workspace and tab after app restart. Known hosts, the
configurable extra-keys row, workspace refresh, and menu navigation remain part of
the installed-APK acceptance suite. Physical phone acceptance,
separate windows, public visibility, and branch protection remain later approvals.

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
  capability 32 before mutation. A separate picker path constructs `attach-session`
  only for `ssh-newworkspace-<pid>` and its explicit routed `open-workspace` handoff;
  it refreshes real member identities before publication and never substitutes this
  create-on-demand path for existing-workspace takeover.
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
- `app` contains the cbssh transport with literal private-LAN validation, OpenSSH
  private-key or password authentication, strict pinned host keys, and password-auth
  trust on first use: an acknowledged fingerprint is stored per host and port after
  SSH authentication, and a changed key is rejected. A manually pasted replacement
  key is also stored after SSH authentication. It also provides concurrent exec draining, a 10 second exec
  timeout, a 16 MiB per-stream cap, PTY attach handshake, concurrent attach
  stdout/stderr draining, terminal input/output/resize, and remote forwarding. Ready and structured-error markers use
  stdout, so parsing does not depend on a server merging PTY stderr. Unexpected remote
  EOF is exceptional; local close is normal. `DenClientSession` wires the controller,
  endpoint, and route bridge into one session (52 tests; named input cannot be
  redirected by host focus, and host-driven tab mutations update UI state). A visible
  Compose workflow now covers Connect, list, takeover, the remote fzf new-workspace
  picker, tab switching, terminal I/O, detach, and reconnect. Rendering uses termlib `Terminal` composables backed by a
  per-leg `DenTerminalRegistry` that keys emulators by exact attach-leg identity, so
  reconnect closes and recreates emulators instead of reusing stale native state; a
  bounded raw buffer remains only as a fallback. Debug-only activities and androidTest
  cases exercise the real workflow, authentication, host-key acknowledgment, and
  termlib proofs on the emulator. The manifest includes the Android Internet and
  local-network permissions.
- `:app:sshIntegrationTest` runs real key-based server tests separately, and
  `:app:sshPasswordIntegrationTest` runs the isolated password and host-key fixture.
  Neither is up-to-date. The default unit-test task excludes `*IntegrationTest`, and `.github/workflows/build.yml`
  runs the hermetic core/app tests, lint, and both debug APK builds using the
  GitHub-hosted Android SDK.

### Installed-APK VM integration

`scripts/den_android_integration.py` installs the debug app and androidTest APKs,
loads both test configurations, runs all 56 installed-APK checks (55 instrumentation
tests plus real Gboard input), pulls screenshots, and scans the evidence for private
keys and password properties. The app must be debuggable so the runner can use
`run-as`. The runner removes existing app and test packages first, so fresh installs
and signing-key changes are supported.

The real Neovim case expects the current den.nvim checkout at `den.nvim` inside the
configured remote `runtimeDir`. The real Vibe case expects `vibe` 3.2.4 on the test
`PATH`. Both cases create isolated remote configuration and work directories; the
Vibe case uses a dummy key and never reads the user's Vibe configuration.

Copy the two Python drivers, both APKs, and both properties files into den-e, then
run from that directory:

```sh
python3 den_android_integration.py \
  --adb "$HOME/android-sdk/platform-tools/adb" \
  --app-apk app-debug.apk \
  --test-apk app-debug-androidTest.apk \
  --config den-e2e.properties \
  --password-config den-password-e2e.properties \
  --ime-driver den_android_ime_test.py \
  --evidence "$HOME/den-android-emulator-target/integration-evidence"
```

`scripts/den_password_fixture.py` provisions the isolated password sshd only inside
den-d. It writes `fixture.env` and `den-password-e2e.properties` without printing
the synthetic password. Pass `--stop` with the same `--directory` to stop only that
fixture process.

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

## 0.2.3 verification gate

The 0.2.3 release gate is 390 hermetic tests, 20 key-based real SSH tests, 3 isolated
password tests, and the 46 installed-APK checks above. Every gate must pass against
the exact release source before the version is tagged and published.

## Historical checkpoints

Den-d evidence `run.JkeHIG` records 290 hermetic tests with zero failures, errors or
skips across 24 XML files, followed by lint and both APK assemblies. The tested
worktree hash is `c93111c7ac7dcd883971a2d2152afce4db64413273afcc57ed62331351fb16ff`.
The app APK is 35,787,354 bytes with SHA-256
`2c97c63624175d1a3d8e2a331059ec6d1f43af33d9b35dca322d252419d8f25e`; the androidTest
APK is 1,175,911 bytes with SHA-256
`7d8b57413aa2062d2d252626a90012d5d80eb6ebed9330ae14100cd873fd9bb3`. `aapt2` verifies
package `de.pandale.den.android`, version 0.1.1, application label `Den`, the Internet
permission, and `lib/x86_64/libjni_cb_term.so`.

Real SSH evidence `ssh-run.Ak3MwC` records 18 key-based tests with zero failures,
errors or skips across 3 XML files using real den-c and the real route-helper.
`password-run.hxDnWI` records 3 isolated real OpenSSH password/host-key tests with
zero failures, errors or skips. Both ran against the exact `run.JkeHIG` source.

Den-e evidence `emu-auth-run.BqA1i6` passes 11 tests: password form 1, host-key
prompt/store 2, termlib 5, and real Android password transport 3.
`emu-regression-run.SrtwNT` passes all 5 workflow tests together on the same exact
APKs, covering listing, takeover, tab switching, detach, reconnect, visible errors,
host-close auto-detach, and live remote-shell keyboard/paste/resize. This is 16
on-device tests total. Both runs completed cleanup with zero secret-scan findings.
All seven unique final screenshots were inspected; `shot-terminal-input.png` shows
`KEY_OK` and `PASTE_OK` executed in the correct order through termlib.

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
  `fd428c04` for `lib/src`. Emulator evidence `emu-auth-run.BqA1i6` proves the x86_64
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
