# First native Android release

Status: authoritative working scope, 2026-12-23. The recommended host contract is
defined below, but the small zmx change still needs explicit approval. No app code,
den changes, zmx changes, SDK installation, APK build, or device test has completed
yet.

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
  `../den/crates/protocol/src/lib.rs`.
- Den can synthesize workspace rows. Candidate attach names must also occur in
  `zmx list --short`; synthesized rows are not attach candidates.
- Each real tab is a separate zmx session named `<workspace>:<tab>`; see
  `../den/crates/daemon/src/naming.rs`.
- Existing SSH remote-driven mode already supplies host-side attach processes,
  route registration, procfs liveness/recovery, claim/claim-back, and
  `ClientRequest` routing. Reuse it rather than building a parallel remote protocol.
- The app should invoke the host den CLI over SSH for ping, list, claim, and attach.
  Kotlin does not need to reimplement den's Unix-socket protocol in the first slice.
- Closing an app tab or window closes only local channels. It must never issue
  `Kill`, `DetachAll`, or an equivalent remote operation.

## 4. Recommended host contract

### 4.1 Den: attach-existing operation and capability

Add a small fixed operation rather than changing the meaning of existing attach:

```text
AttachExisting {
    session: String,
    created: u64,
    route: Option<String>,
    client: Option<String>,
}
```

Add an `attach-existing` capability bit. The app must check the capability before
using the operation. An old daemon without the capability is rejected visibly; the
app must not send a request whose unknown fields could be ignored and then fall back
to creation. A separate operation also leaves every existing `AttachSession`
caller and its create-on-demand behavior unchanged.

The daemon operation must:

- Validate the session name and require an exact real session name plus matching
  `created` before registering a viewer or changing claim/route state.
- Return the existing `no-session` error for a missing name or identity mismatch.
- Return the existing-session attach reply only; never take the pending, SSH,
  new-workspace, or new-tab creation paths.
- Preserve current route registration, status snapshots, viewer limits, and
  procfs recovery for a valid attach.
- Leave default `AttachSession` wire fixtures and behavior compatible.

Add a host CLI `attach-existing <session> <created>` entry point for the SSH app.
It carries the existing `DEN_ROUTE` and `DEN_CLIENT` context and must not expose a
general remote-exec operation.

### 4.2 zmx: close the final handoff race

A den-only check is not sufficient. The host CLI currently execs plain
`zmx attach`, and `zmx attach` creates a missing session
(`../zmx/src/client.zig` and `../zmx/src/loop.zig`). If the session disappears after
the den reply, a den-only guard can therefore still recreate it.

The recommended small zmx addition is an `attach-existing <session> <created>`
command that:

- Connects to the existing Unix socket without calling the create/ensure path.
- Requests `Info` on that same connected socket and requires `created_at` to match.
- Starts the normal client `Init` loop only after the identity check succeeds.
- Keeps the connected descriptor tied to that daemon instance, so a replacement
  session with the same name cannot receive the attach.
- Leaves existing `zmx attach` create-or-attach behavior unchanged.

This zmx work requires a separate feature branch and explicit user approval. If it
is not approved, the first release must either accept and document the disappearance
race or stop before attach; calling the result race-free would be incorrect.

### 4.3 Takeover and tab routing

Use the existing claim, attach, route, and ClaimBack path. The app may present one
workspace and an app-owned strip of its real tabs, with one active terminal PTY.
Background app tabs are detached locally while their remote sessions stay alive.

The route trace must prove the exact root-versus-tab attach sequence before
implementation. In particular:

- Verify whether tab-only routed attaches are sufficient or a workspace-root attach
  is required for whole-workspace ownership.
- Verify which `ClientRequest` messages the app must answer and how `EnsureTab`,
  `FocusTab`, and `Close` map to local UI without creating remote sessions.
- Test claim-success/attach-failure behavior. Add an atomic takeover operation only
  if the existing sequence cannot provide acceptable failure behavior.
- Test workspace-kind auto-restore with an existing desktop screen, without one,
  and with detached member tabs. Tab-kind attach must not trigger member restore.
- Test desktop ClaimBack and close behavior, then reattach from Android.

Do not attach the same zmx session in two Android windows in the first release.
zmx output is shared, user input can take leadership, and the leader controls the
shared PTY size. Different tab sessions have independent leaders and sizes.

## 5. Android transport and rendering spikes

The transport is not decided yet. Prove the smallest reusable stack before building
the app around it:

- cbssh has high-level TCP forwarding and explicit host-key verification. Prove
  Android runtime compatibility, public-key auth, exec PTYs, resize, concurrent
  channels, keepalive drop detection, and the required reverse route transport.
- Streamlocal definitions exist in cbssh, but a high-level streamlocal forwarding
  API has not been found. Prove it or reject it with a focused spike.
- If cbssh cannot carry the route socket, compare an app-local TCP listener with a
  host-side `ncat`/`socat` UNIX-to-TCP bridge against a small generic den loopback
  route target. Do not start a new token/listener architecture by default.
- termlib is the preferred terminal rendering candidate. Prove JNI loading on the
  emulator ABI, resize, special keys, scrollback, and paste. Its README lists paste
  as planned, so a fallback is required if the spike fails.
- Fallbacks are Termux reusable terminal libraries or a ConnectBot fork. Do not
  write a new SSH stack or VT parser.

## 6. Acceptance and evidence matrix

### Host protocol tests

- Missing tab, SSH, new-workspace, and plain workspace targets return `no-session`
  and cause no process, screen, route, or journal side effects.
- A stale `created` value returns `no-session`, including when a replacement with
  the same name exists.
- A matching name and `created` attaches the existing session and preserves route,
  status, claim, and viewer behavior.
- Old request fixtures still round-trip; old daemons fail closed in the app.
- zmx attach-existing proves missing-session, stale-identity, correct-identity, and
  replacement-during-attach cases. Existing zmx attach behavior remains unchanged.

### App tests

- Group den rows by workspace and filter candidates against real zmx names.
- Preserve name plus `created` across reconnect and reject ambiguous rows.
- Quote every SSH remote command through one hardened construction path with
  hostile-input tests.
- Own reconnect in one session controller; libraries and views do not start
  independent retry loops.
- Rotation, resize, tab switch, close, and process death do not kill remote sessions.
- Paste, special keys, detach, and visible errors have focused UI tests.

### Two-VM integration tests

One VM runs the Android emulator and APK; the other runs the den integration peer.

- Fresh list shows only real existing tabs and no synthesized attach candidate.
- Explicit attach shows the expected editor/process and accepts input/output.
- Tab switch preserves each remote session name, `created`, and process identity.
- Whole-workspace takeover follows the existing last-opener-owns behavior and does
  not open duplicate desktop windows or tabs.
- Remote `ClientRequest` focus/close/tab notifications produce the proven local UI
  behavior without app-initiated creation.
- Explicit detach leaves the remote session alive; desktop ClaimBack works;
  reconnect refuses a stale identity and succeeds after a fresh list.
- Network drop, emulator process death, and dend restart recover without duplicate
  sessions or windows.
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

- Explicit approval for the small zmx attach-existing branch.
- Verified VM SSH trust or an authorized out-of-band console path.
- Explicit agreement to the official Android SDK terms before SDK download.
- cbssh transport and termlib rendering spike results.
- Final root-versus-tab takeover sequence and claim/attach failure-atomicity proof.
