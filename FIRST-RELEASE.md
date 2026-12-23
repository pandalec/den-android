# First native Android release

Status: authoritative working scope, 2026-12-23. Den pid listing and
attach-existing/detach-viewer daemon operations are implemented on
`feat/android-attach-existing`; the live-viewed routed Restore guard has focused VM
coverage. The app scaffold and thirty-four pure core tests pass, and repeated GitHub
scaffold APK builds pass. Host CLI, the small zmx change, Android runtime spikes,
host SDK installation, app implementation, and device tests remain pending. zmx and
SDK work still need explicit approval.

## 1. Observable outcome

On an Android emulator on the same LAN as an existing den host, the first app must:

1. Connect with a user-configured SSH endpoint, public key, and pinned host key.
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

The desktop or VM remains the owner of den, dend, zmx, PTYs, workspace processes,
Neovim, niri, and Ghostty. Android owns only connection state, native UI, keyboard
input, and terminal rendering.

## 2. Non-goals

- Running den, dend, or zmx on Android.
- Adding Android as a compositor or adding a new dend TCP listener/token system.
- Creating workspaces or tabs from the app.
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

Implementation status: `26d96a5` and `2a64f1b` on `feat/android-attach-existing` add
optional pid listing, both daemon operations, capability advertisement, wire fixtures,
and tests. Den-c passed 50 protocol, 4 capability, 77 remote-driven, 8 socket, 9 basic,
and 28 tab tests for the ops patch. The host CLI entry points below remain pending.

Add host CLI `attach-existing <session> <created> <pid>` and
`detach-viewer <session> <route>` entry points. Attach carries the existing
`DEN_ROUTE` and `DEN_CLIENT` context. Neither command exposes general remote exec.

### 4.2 zmx: close the final handoff race

A den-only check is not sufficient. The host CLI currently execs plain
`zmx attach`, and `zmx attach` creates a missing session
(`../zmx/src/client.zig` and `../zmx/src/loop.zig`). If the session disappears after
the den reply, a den-only guard can therefore still recreate it.

The recommended small zmx addition is a flag form of the existing attach command:

```text
zmx attach --existing --created <created> --pid <pid> <session>
```

It must:

- Connect to the existing Unix socket without calling the create/ensure path.
- Reuse `probeSession` or equivalent on that same connected socket and require both
  `Info.created_at` and `Info.pid` to match before the normal client `Init` loop.
  A probe timeout means unknown, never missing.
- Keep using the verified descriptor for `Init`, so a replacement session cannot
  receive the attach through a second connection.
- Preserve the `zmx attach ... <session>` argv shape required by den's procfs
  liveness, ClaimBack SIGHUP, and restart recovery checks.
- Leave existing `zmx attach` create-or-attach behavior unchanged.

`created_at` has one-second granularity. Adding `pid` distinguishes normal
same-second recreation; same-second PID reuse remains a theoretical residual. Do
not change the frozen `Info` wire struct. If that residual is unacceptable, a
future random instance id needs a new IPC tag and a separate design decision.

This zmx work requires a separate feature branch and explicit user approval. If it
is not approved, the first release must either accept and document the disappearance
race or stop before attach; it must not claim identity protection it does not have.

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

## 5. Android transport and rendering spikes

The transport is not decided yet. Prove the smallest reusable stack before building
the app around it:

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
- termlib is the preferred terminal rendering candidate. Its README still lists
  paste as planned, but the code implements bracketed paste. Prove that behavior,
  JNI loading on the emulator ABI, resize, special keys, and scrollback. Its 1000
  line scrollback limit is fixed in the current API.
- Fallbacks are Termux reusable terminal libraries or a ConnectBot fork. Do not
  write a new SSH stack or VT parser.

Spike status: run 51346841435 passes the selected cbssh host-JVM tests and termlib's
filtered `PipelineThreadingTest` after building the host JNI library. Android runtime
behavior remains unproven.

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
- `zmx attach --existing` proves missing-session, stale-created, stale-pid,
  correct-identity, and replacement-during-attach cases. Its argv remains visible
  to den procfs recovery. Existing zmx attach behavior remains unchanged.

### App tests

- Group den rows by workspace and filter candidates against real zmx names.
- Preserve name plus `created` and `pid` across reconnect and reject missing,
  non-positive, or ambiguous identity rows.
- Quote every SSH remote command through one hardened construction path with
  hostile-input tests.
- Own reconnect in one session controller; libraries and views do not start
  independent retry loops.
- Rotation, resize, tab switch, close, and process death do not kill remote sessions.
- Paste, special keys, detach, and visible errors have focused UI tests.

Implementation status: 34 pure core tests pass, covering wire-type den list and zmx
name parsing, capability negotiation, attach planning, reconnect identity comparison,
local real-tab identity filtering, and exact query/claim/attach-existing/detach-viewer
argv. Full build run 51351549050 passed for `511500d`; its app test task is NO-SOURCE
because app tests do not exist yet. Transport and reconnect ownership, rotation/resize,
UI, and device behavior remain unimplemented.

### Two-VM integration tests

One VM runs the Android emulator and APK; the other runs the den integration peer.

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

- Host and GitHub builds run unit tests, lint, and `assembleDebug`.
- The emulator installs the resulting APK with `adb` and passes the integration
  smoke suite.
- Screenshots are required only for visual tab strip, takeover, error, and detach
  states. Headless protocol and command tests do not need screenshots.
- Save commands, logs, APK hash, and test results as evidence. Do not claim a
  physical-phone result from emulator evidence.

## 7. Current gates

- Explicit approval for the small zmx attach `--existing` branch.
- Verified VM SSH trust or an authorized out-of-band console path.
- Explicit agreement to the official Android SDK terms before SDK download.
- cbssh transport, reverse route bridge, and termlib rendering spike results.
- Claim/attach compensation and routed-restore regression proof in the den VMs.
