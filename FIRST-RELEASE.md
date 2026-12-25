# First native Android release

Status: authoritative working scope, 2026-12-23. Den pid listing,
attach-existing/detach-viewer daemon operations, the attach-ready handshake and the
generic host route bridge are implemented on `feat/android-attach-existing`. The
verified 0.1.1 worktree is on private `main` base `c692539`, with 290 passing
hermetic tests, 18 passing key-based and 3 passing password real SSH integration
tests, and 16 passing on-device Android instrumentation tests. The worktree adds the binary route codec,
no-PTY cbssh adapter, a typed ClientRequest endpoint (49 tests; independent re-review
found no blocking, high, or medium issues), a client session (52 tests; named input
cannot be redirected by host focus and host-driven tab mutations update UI state),
and a visible Compose Connect/list/takeover/tab/detach/reconnect workflow.
Terminal rendering uses `org.connectbot:termlib:0.4.0` through a per-leg emulator
registry; JNI loading, VT rendering, special keys, bracketed paste, resize ordering,
and the 1000-line scrollback cap are proven on the emulator, including an end-to-end
remote-PTY resize check. Keyboard and resize callbacks use one ordered event pump;
stale session/route events are dropped and event cancellation is isolated. The headless
den-d VM runs host builds and verifies the APK label `Den`. The separate den-e
emulator VM (4 vCPUs, 8 GiB RAM, 40 GiB disk) is booted and provisioned on the right
niri output. Its API 37 x86_64 AVD passed real listing, takeover, tab switching,
detach, reconnect, visible host-key error, host-close auto-detach, live remote-shell
keyboard/paste/resize, and the focused termlib proofs.

## 1. Observable outcome

On an Android emulator on the same LAN as an existing den host, the first app must:

1. Connect with a user-configured SSH endpoint and either an OpenSSH private key or
   password. Private-key auth requires a pinned host key. Password auth accepts a
   pinned or remembered key; on first use it shows the presented SHA-256 fingerprint
   for acknowledgment, remembers that key per host and port after SSH authentication,
   and rejects changed keys. After legitimate rotation, pasting the new key replaces
   the remembered key after SSH authentication.
2. List existing den workspaces and their real tab sessions.
3. Attach to a selected existing tab and exchange terminal input/output.
4. Switch between existing tabs without creating a workspace, tab, editor, or
   replacement session.
5. Take over the whole selected workspace through den's existing routed
   last-opener-owns behavior.
6. Detach explicitly, reconnect explicitly, and recover after a dropped connection
   without killing the remote session.
7. Show a visible error and refresh when a selected session vanished or its identity
   changed. It must never fall back to an attach that creates.
8. Open a workspace only through the explicit New workspace with fzf action. This
   uses den's `ssh-newworkspace-<pid>` picker and routed `open-workspace` handoff;
   ordinary listing, takeover, and reconnect keep the non-creating contract above.

The desktop or VM remains the owner of den, dend, zmx, PTYs, workspace processes,
Neovim, niri, and Ghostty. Android owns only connection state, native UI, keyboard
input, and terminal rendering.

## 2. Non-goals

- Running den, dend, or zmx on Android.
- Adding Android as a compositor or adding a new dend TCP listener/token system.
- Creating workspaces or tabs outside the explicit den pick-workspace flow in item 8.
- Separate Android windows, local Android workspaces, and graphical desktop
  streaming.
- Cellular, public Internet, VPN, headscale, Tailscale, mosh, and relays.
- Physical-phone acceptance and release publication.
- Public repository visibility, branch protection, fleet management, and enterprise
  provisioning.
- Always-on background SSH or a foreground service without a measured need.

## 3. Existing behavior to reuse

- `den list -j` exposes `name`, `kind`, `display_name`, `workspace`, `created`,
  `attached`, `viewed_from`, and `screen_alive` in
  `../den/crates/protocol/src/lib.rs`. The den feature branch adds the optional `pid`
  already printed by `zmx list`; synthetic workspace rows have no pid.
- Den can synthesize workspace rows. Candidate attach names must also occur in
  `zmx list --short`; synthesized rows are not attach candidates.
- Each real tab is a separate zmx session named `<workspace>:<tab>`; see
  `../den/crates/daemon/src/naming.rs`.
- Existing SSH remote-driven mode already supplies host-side attach processes,
  route registration, procfs liveness/recovery, claim/claim-back, and
  `ClientRequest` routing. Reuse it rather than building a parallel remote protocol.
- Whole-workspace routing needs a live routed attach leg for a real workspace root,
  when one exists, and every real member tab. Synthetic workspace rows are never
  attach legs. A command from an unattached real root or background member can
  otherwise fall back to local drawing or ClaimBack. Only the selected tab is
  rendered and receives input; background legs remain attached for routing.
- The app should invoke the host den CLI over SSH for ping, list, claim, attach, and
  detach cleanup. Kotlin does not need to reimplement den's Unix-socket protocol in
  the first slice.
- Switching app tabs changes only the rendered leg. Closing the workspace closes all
  local legs without killing remote sessions. It must never issue `Kill`,
  `DetachAll`, or an equivalent remote operation.

## 4. Recommended host contract

### 4.1 Den: attach-existing operation and capability

Add a small fixed operation rather than changing the meaning of existing attach:

```text
AttachExisting {
    session: String,
    created: u64,
    pid: u32,
    route: Option<String>,
    client: Option<String>,
}

DetachViewer {
    session: String,
    route: String,
}
```

Add capability bit 16 named `attach-existing`. The app must check the capability
and require a listed `pid` before using these operations. An old daemon without the
capability is rejected visibly; the app must not send a request whose unknown fields
could be ignored and then fall back to creation. Separate operations leave every
existing `AttachSession` caller and its create-on-demand behavior unchanged.

Capability bit 32, named `attach-ready`, advertises the opt-in CLI handshake. The app
requires both bits before takeover or reconnect; read-only listing needs only bit 16.
The host must install matching daemon and CLI versions because dend advertises this
CLI-implemented bit. With `DEN_ATTACH_READY=1`, the hidden CLI emits and flushes
`DEN_ATTACH_READY_V1:` on stdout immediately before the unchanged zmx exec. Pre-exec
failures emit `DEN_ATTACH_ERROR_V1 ` plus the `ApiError` JSON on stdout, the same
stream as the ready marker, allowing the adapter to distinguish `claimed-by-other`
from other failures without parsing human text, colliding exit codes, or depending on
a server merging PTY stderr. Human diagnostics stay on stderr. The CLI removes both
`DEN_ROUTE` and `DEN_ATTACH_READY` from the zmx environment. Without the opt-in,
behavior is unchanged. A host with only bit 16 can be listed, but mutation is rejected
before claim or attach rather than risking an attach that the app cannot classify.

`AttachExisting` must:

- Query a fresh session list directly and validate the exact real session name,
  `created`, and `pid` before registering a viewer or changing claim/route state.
- Return the existing `no-session` error for a missing name or identity mismatch.
- Return the existing-session attach reply only; never take the pending, SSH,
  new-workspace, or new-tab creation paths.
- Preserve current route registration, status snapshots, viewer limits, and procfs
  recovery for a valid attach.
- Leave default `AttachSession` wire fixtures and behavior compatible.

`DetachViewer` must be idempotent and remove only the viewer and route matching both
`session` and the exact nonce route. It must not kill the zmx session or remove a
new attach that uses a fresh route. This gives explicit detach and failed-attach
compensation an immediate cleanup path instead of waiting for the 10 second sweep.

Implementation status: `26d96a5`, `2a64f1b`, `f041c6b`, and `2adb6bb` on
`feat/android-attach-existing` add optional pid listing, both daemon operations,
capability advertisement, the Restore guard, wire fixtures, and host CLI entry points.
The attach-ready change adds bit 32 and the opt-in handshake without changing zmx.
Final den-c evidence `attach-ready-review4-workspace.log` records 828 passed, 0 failed,
and 3 ignored across 21 suites, followed by a successful candidate build. The internal CLI
commands are hidden from root help and have direct subcommand help.

The internal host CLI `attach-existing <session> <created> <pid>` and
`detach-viewer <session> <route>` entry points carry the existing `DEN_ROUTE` and
`DEN_CLIENT` context. Attach-existing also honors `DEN_ATTACH_READY=1` for the versioned
success and structured-error markers. Neither command exposes general remote exec.

The Kotlin core now enumerates root-only and tab-only workspaces and requires a
validated `ViewerRoute` for attach and detach commands. Attach commands set the exact
`DEN_ATTACH_READY`, `DEN_ROUTE`, and `DEN_CLIENT` environment through `env`; detach uses
the same route value. Den-d evidence `run.cBgXm6` records 57 passing core tests and 10
passing app unit tests, lint, APK assembly, and `aapt2` verification of package
`de.pandale.den.android`, label `Den`, and the Internet permission. The evidence
directory contains the JUnit XML and sideloadable APK; its SHA-256 is
`448f4858b8f8be5236424ac347c8450b69233ea632aeb4b94f67cebf457701d0`.

### 4.2 Accepted den-only handoff race

Decision 2026-12-23: the user accepted den-only identity validation. No zmx changes
are made for this release. The host CLI execs plain `zmx attach <session>` after the
`AttachExisting` reply, preserving the argv required by den's procfs liveness,
ClaimBack SIGHUP, and restart recovery checks.

`zmx attach` creates a missing session. If the validated session disappears after
the den reply and before or during the zmx handoff, a replacement can therefore be
created and attached. The `created` and `pid` check rejects stale list identities but
cannot close this handoff race. The first release must document the limitation in the
app and release notes and must not claim full identity protection.

A future same-connected-socket identity check in zmx needs a separate design and
approval. The frozen `Info` wire struct remains unchanged.

### 4.3 Takeover and tab routing

Use the existing claim, attach, route, and ClaimBack path with this sequence:

1. Refresh `den list` and `zmx list`; validate every real root and member name,
   `created`, and `pid` before claiming anything. Skip synthetic roots.
2. Use one SSH master per workspace with concurrent attach channels and one reverse
   route transport. The app serves `ClientRequest` on that route. Keep a routed leg
   for a real root when present and every real member, but render and accept input
   for only the selected tab.
3. Run `den claim <workspace>`, then attach a real root first when present and every
   member with `attach-existing`. Registering the root route before zmx `Init` keeps
   `remote_owned` guarding workspace-kind auto-restore. Member routes provide the
   workspace guard when no real root exists.
4. App tab taps switch only the rendered leg; they do not run plain host
   `den focus`. Commands inside remote sessions carry `DEN_SESSION` and arrive as
   routed `FocusTab`, `EnsureTab`, or `OpenWorkspace` requests.
5. The app accepts requests only for workspaces it successfully took over.
   `EnsureTab` refreshes and displays only a verified real session. `OpenWorkspace`
   refuses app-initiated creation. `FocusTab` selects an existing leg. `Close` is
   idempotent local detach. `Status` and `Notify` are display-only.
6. If claim or any attach fails, close the legs, call `DetachViewer` for each exact
   route, and use the existing host focus/ClaimBack path to return the workspace to
   the desktop. Test this compensation and its window behavior; do not add an
   atomic takeover flag that cannot make separate requests transactional.
7. Explicit detach closes the attach legs, calls `DetachViewer`, then closes the
   route transport and SSH master. Reconnect uses a fresh route nonce and claims
   again only when the host reports `claimed-by-other`.
8. Desktop ClaimBack may SIGHUP the host attach processes and send `Close`; the app
   handles it idempotently. After process death and viewer sweeping, existing
   last-opener-owns failover may return the workspace to the host on a later
   command. Test and document that behavior rather than adding persistent new
   ownership state.

`WorkspaceAttach.renderTabs` keeps the real root first for attach order. Selection
defaults to the first real member tab and falls back to the root only when no member
exists. Selecting another render tab changes only the app-local identity; it does not
run host focus. `DenCommand.focus` is reserved for explicit ClaimBack compensation.

Do not attach the same zmx session in two Android windows in the first release.
zmx output is shared, user input can take leadership, and the leader controls the
shared PTY size. Different tab sessions have independent leaders and sizes.
Manual non-den clients cannot be forced into the app's input policy.

### 4.4 Routed restore guard

Without a guard, a routed `Request::Restore` can fall through `RouteFail::Local` and
dispatch with `Ownership::Deferred`; `restore_workspace` has no `remote_owned` guard.
It can therefore draw windows or tabs on the host while a live Android viewer owns the
workspace.

When `is_viewed(from)` is true, routed restore must return a visible
`unreachable-host`/`no-screen` error with no side effects. Preserve existing behavior
when no live viewer exists. Add root and member regression tests for live viewers,
dead routes, and the existing failover after viewer sweeping. Most other dead-route
failures already refuse local drawing while `is_viewed` is true.

Implementation status: the narrow `is_viewed(from)` guard, member dead-route
regression, and unviewed control pass focused den-c suites: 78 remote-driven, 10
restore, and 7 headless tests. Root-viewer and post-sweep acceptance cases remain.

### 4.5 Workspace controller

`WorkspaceController` owns one suspend `WorkspaceTransport` and serializes state with a
mutex. Capability and identity validation finish before mutation. Takeover claims the
workspace, attaches the real root first and every member over one shared `ViewerRoute`,
and selects a render tab locally. Failed claim or attach closes attempted legs, detaches
exact attempted session+route pairs in reverse order, runs `den focus` for ClaimBack,
and closes the transport while preserving the original error. Explicit detach closes
legs and exact viewers in reverse order, closes the transport, and is idempotent.
Reconnect requires a distinct transport and fresh route, validates the complete fresh
snapshot before mutation, and preserves selection. Snapshot or stale-identity failure
closes only the new transport and leaves the current attachment untouched. Reconnect
attempts new attach legs before claiming and retries once after `ClaimedByOtherException`.
Legacy legs and exact old session+route viewers are closed best-effort before the old
transport closes; a broken old connection still falls back to the existing sweeper.
`AttachLeg` exposes output, input, resize, and close for the terminal UI. Detach and
compensation mark the controller closed before closing its legs and transport; subsequent
listing, takeover, or reconnect fails fast and the UI must create a fresh controller and
transport.

Fifteen fake-transport tests in den-d evidence `run.cBgXm6` prove listing, shared-route
takeover, app-local selection, attach and claim compensation, reverse idempotent
detach, closed-controller refusal, missing-capability and attach-ready mutation refusal,
reconnect success and selection preservation, selective claim retry, no claim for other
failures, stale-identity and snapshot-failure cleanup, bounded legacy cleanup, exact
legacy-route cleanup, and fresh route/transport refusal. The app-layer cbssh adapter
implements the same contract. Real evidence `ssh-run.qiPYRp` adds 11 passing two-VM
tests, including real workspace takeover/detach and two ClaimBack/reconnect variants
with exactly one claim. Both assert the route Close request and remote leg termination;
one verifies exact old-route cleanup and the other drops the old transport first.

## 5. Android transport and rendering spikes

cbssh 0.6.16 is integrated in the app layer with strict host-key pinning, public-key
or password authentication, persistent master connections, exec, PTY attach, concurrent
attach stdout/stderr draining, resize, and remote forwarding. Password auth also supports
explicit first-use host-key acknowledgment with persistent per-host/port trust and
changed-key rejection. A current-upstream submodule was rejected because den-android
uses SHA-256 and upstream uses SHA-1; the stable Maven release is the tested version.
Android runtime compatibility, especially Ktor networking, is covered by emulator
acceptance tests.

Real payload status: two genuine OpenSSH runs in disposable den-c evidence
`cbssh-payload-20261223-154759` passed with exact 300-byte and 500-byte binary payload
hashes in both directions and zero failures. This proves cbssh remote TCP forwarding
on the host JVM. It does not prove Android runtime, external-interface binding, the
UNIX-socket bridge, or termlib rendering.

- cbssh has public-key auth, strict host-key verification, exec PTYs, resize,
  concurrent channels, and high-level TCP forwarding. Prove Android runtime
  compatibility, especially Ktor networking. Its transport factory allows a
  `java.net.Socket` fallback without changing the SSH protocol code.
- cbssh keepalive sends one-way `SSH_MSG_IGNORE` and does not detect drops. The app
  must bound `ping()` with a timeout and consume `disconnectedFlow` in its single
  session controller.
- Streamlocal forwarding is protocol definitions only in cbssh; the sshlib main
  sources have no high-level API or channel dispatch. UNIX-socket forwarding needs
  a library extension or a different route transport.
- The leading route candidate is one SSH master per workspace, concurrent attach
  channels, a cbssh remote TCP forward to an app-loopback `ClientRequest` server,
  and a host-side `ncat`/`socat` UNIX-to-TCP bridge. Spike tool availability,
  loopback binding, socket permissions, cleanup, and multiple simultaneous requests.
  Compare a small cbssh streamlocal extension. Do not start a new den TCP
  token/listener architecture by default.
- termlib 0.4.0 is integrated and proven on the emulator. Its README still lists
  paste as planned, but the code implements bracketed paste; emulator tests prove
  the wrapping, JNI loading on the x86_64 ABI, resize rows/columns ordering, special
  keys, and the fixed 1000-line scrollback cap.
- Fallbacks are Termux reusable terminal libraries or a ConnectBot fork. Do not
  write a new SSH stack or VT parser.

Spike status: run 51346841435 passes the selected cbssh host-JVM tests and termlib's
filtered `PipelineThreadingTest` after building the host JNI library. Read-only source
review also verified that published termlib 0.4.0 is source-identical to the reviewed
pin for `lib/src`. Current evidence `ssh-run.Ak3MwC` passes 18 key-based tests using
real den-c and the real route-helper, and `password-run.hxDnWI` passes 3 isolated
password/host-key tests, so the reverse UNIX route bridge and both auth methods are
proven on the host JVM. Den-e evidence `emu-auth-run.BqA1i6` and
`emu-regression-run.SrtwNT` pass 16 tests on the Android runtime with the exact
`run.JkeHIG` APKs: real takeover/tab/detach/reconnect, visible error/host-close
behavior, both auth methods and host-key acknowledgment, a live remote-shell
keyboard/paste/resize round trip, and the focused termlib proofs. Rotation,
network-drop, process-death, and dend-restart behavior remain unimplemented or
unproven.

## 6. Acceptance and evidence matrix

### Host protocol tests

- Missing tab, SSH, new-workspace, and plain workspace targets return `no-session`
  and cause no process, screen, route, viewer, or journal side effects.
- A stale `created` or `pid` returns `no-session`, including when a replacement with
  the same name exists. A matching name, `created`, and `pid` attaches only the
  existing session and preserves route, status, claim, and viewer behavior.
- `DetachViewer` is idempotent, removes only the exact session+route pair, never
  kills the session, and cannot remove a newer attach with a fresh route nonce.
- Routed restore with a live root or member viewer returns an error and causes no
  host screen, tab, process, route, or journal side effects.
- Old request fixtures still round-trip; old daemons fail closed in the app.
- CLI `attach-existing` proves exact request fields and plain `zmx attach` argv;
  missing or stale daemon identities return `no-session` without an exec.
  `detach-viewer` sends the exact session and route.
- The opt-in ready marker is flushed before fake-zmx output, `DEN_ATTACH_READY` and
  `DEN_ROUTE` are absent from the zmx environment, and structured stdout errors preserve
  the exact `claimed-by-other`, `no-session`, `unsupported`, `invalid-argument`, and `io`
  wire codes, including daemon-down and malformed replies. A host with only bit 16 can
  be listed but is refused before mutation. Normal attach without the opt-in is unchanged.
- The accepted den-only handoff race is visible in app and release documentation.
  No test claims that replacement during the handoff is prevented.

### App tests

- Group den rows by workspace and filter candidates against real zmx names.
- Preserve name plus `created` and `pid` across reconnect and reject missing,
  non-positive, or ambiguous identity rows.
- Quote every SSH remote command through one hardened construction path with
  hostile-input tests.
- Missing capability, stale identity, and the accepted den-only handoff limitation
  have visible UI text.
- Own reconnect in one session controller; libraries and views do not start
  independent retry loops.
- Rotation, resize, tab switch, close, and process death do not kill remote sessions.
- Paste, special keys, detach, and visible errors have focused UI tests.

Implementation status: 290 hermetic tests pass in den-d evidence `run.JkeHIG`,
including ordered terminal-event delivery after mid-stream cancellation. Real SSH
evidence `ssh-run.Ak3MwC` passes 18 key-based tests and `password-run.hxDnWI` passes
3 password/host-key tests against the exact same source. A visible Compose
Connect/list/takeover/tab/terminal/detach/reconnect workflow exists with real termlib
VT rendering per leg. Den-e evidence `emu-auth-run.BqA1i6` and
`emu-regression-run.SrtwNT` pass 16 on-device tests with the exact `run.JkeHIG` APKs;
all seven unique final visual screenshots were inspected, including the live
remote-shell keyboard/paste/resize evidence. The endpoint has 49 tests with no
blocking, high, or medium issues in independent re-review, and the client session has
52 tests. Earlier `run.cBgXm6`, `ssh-run.qiPYRp`, `run.viz7K3`, `ssh-run.OGqvfm`,
`run.vnO35A`, `ssh-run.2SU3I3`, and `emu-run.FWhIO7-all` evidence is retained as
history for the transport, controller, endpoint, and pre-termlib slices.
Rotation/resize UI beyond the proven resize chain, and the remaining
network/process/daemon failure cases remain unimplemented or unproven.

### Two-VM integration tests

Final acceptance uses one VM for the Android emulator and APK and another for the den
integration peer. `ssh-run.Ak3MwC` and `password-run.hxDnWI` use the host JVM on den-d
and prove the transport, endpoint, session, controller, and both auth methods against
the exact final source. `emu-auth-run.BqA1i6` and `emu-regression-run.SrtwNT` use the
API 37 x86_64 AVD on den-e and prove the Android-runtime auth/host-key, listing,
takeover, tab switch, detach, reconnect, visible-error, host-close, live remote-shell
keyboard/paste/resize, and termlib cases. They do not yet prove rotation, network drop,
process death, or dend restart.

- Fresh list shows a real root when present and the tabs, with no synthesized attach
  candidate. Root-only and tab-only workspaces attach only real legs.
- Takeover keeps routed legs for a real root when present and every member while
  rendering only the selected tab. A command from a real root or a background member
  cannot trigger ClaimBack, auto-restore, or host drawing while its viewer is live.
- Explicit attach shows the expected editor/process and accepts input/output.
- Tab switch preserves every remote session name, `created`, `pid`, and process
  identity. Only the selected leg renders and receives input.
- Whole-workspace takeover follows the existing last-opener-owns behavior and does
  not open duplicate desktop windows or tabs.
- Remote `ClientRequest` focus/close/tab notifications produce the proven local UI
  behavior without app-initiated creation. Routed restore is visibly refused.
- Claim/attach failure compensation cleans exact routes and returns ownership
  according to the existing host focus/ClaimBack path.
- Explicit detach leaves every remote session alive; desktop ClaimBack works;
  reconnect refuses a stale identity and succeeds after a fresh list.
- Network drop, emulator process death, and dend restart follow the documented
  ownership and existing failover state without duplicate sessions or unintended
  windows.
- Non-LAN routes are rejected before connecting.

### Build and installation

- The den-d host build runs unit tests, lint, `assembleDebug`, and
  `assembleDebugAndroidTest` with phase-specific heaps (512m Gradle plus 192m Kotlin
  for tests and lint, 768m Gradle for the assemble-only invocations after the Kotlin
  daemons stop) because den-d is fixed at 2 GiB; the GitHub workflow is configured
  for the same tasks and both artifacts.
- The emulator installed the exact host-built APKs with `adb` and passed all 16
  instrumentation tests in `emu-auth-run.BqA1i6` and `emu-regression-run.SrtwNT`.
- Screenshots are required only for visual tab strip, takeover, error, and detach
  states. Headless protocol and command tests do not need screenshots.
- Save commands, logs, APK hash, and test results as evidence. Do not claim a
  physical-phone result from emulator evidence.

## 7. Current gates

- Headless den-d has verified SSH trust, static LAN addressing, idempotent SDK/Gradle
  provisioning, and repeatable host builds. Den-e (4 vCPUs, 8 GiB RAM, 40 GiB disk) is
  booted on the right niri output with nested KVM, the exact API 37 x86_64 system
  image, and a working Android-to-den-c route. Its AVD passed all 16 instrumentation
  tests in `emu-auth-run.BqA1i6` and `emu-regression-run.SrtwNT`; rotation,
  network-drop, process-death, and dend-restart acceptance remain pending.
- Android cbssh runtime behavior and termlib rendering are proven on the emulator:
  JNI load, VT rendering, special keys, bracketed paste, resize ordering (also end to
  end against a remote PTY), and the 1000-line scrollback cap. Host-JVM remote TCP
  payload, real route-helper, endpoint, session, and controller integration proof are
  complete.
- Remaining root/post-sweep routed-restore proof and real failure-compensation cases;
  successful takeover, detach, and ClaimBack/reconnect now have real integration
  coverage in addition to fake-transport failure tests.
- App-visible documentation of the accepted den-only handoff race.
- Physical phone, separate windows, creation, public visibility, branch protection,
  and release publication remain later approvals.
