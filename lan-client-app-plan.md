# LAN Android client app - development plan

Historical plan, superseded by FIRST-RELEASE.md. Retained for research only.

Document status: plan only, 2026-12-23. No app code, den changes, builds, or
real-device tests have been performed for this plan.

## 1. Outcome

Build a standalone Android thin client that connects directly to one desktop
den instance over the local Wi-Fi network. The app must be able to:

- Pair with the desktop using SSH.
- List desktop workspaces and sessions.
- Attach to an existing desktop session and interact with it from the phone.
- Open a workspace at a directory on the desktop, then attach to that session.
- Detach, reconnect, and reattach without replacing the remote session.

The desktop remains the owner of den, dend, zmx, PTYs, workspace processes,
and the configured launcher, including Neovim. The phone owns only the UI, SSH
connection, terminal rendering, keyboard input, and connection state.

Assumptions for this plan:

- The deliverable is a standalone app, not a Termux wrapper.
- The first version supports one personal phone and one manually configured
  desktop. The initial endpoint is a numeric LAN IP address and SSH port.
- "Local network" means the phone's current Wi-Fi subnet. Cellular, VPN, and
  public Internet routes are out of scope and must be rejected.
- The desktop already runs sshd, den, dend, and zmx with a compatible protocol
  version. The current den protocol is v2.
- Connections are user-initiated and initially run while the app is in the
  foreground. The remote session must survive app disconnect or process death.
- The first release is terminal-only and does not run local Android workspaces.

## 2. Non-goals for the first release

- Running den, dend, or zmx on Android.
- Local Android workspaces, launchers, or Neovim instances.
- Internet access, relays, headscale, Tailscale, mosh, or VPN fallback.
- Automatic network discovery or Internet DNS in the initial pairing flow.
- Graphical desktop streaming, mount mode, port forwarding, or image clipboard.
- Always-on background SSH or a foreground service without a measured need.
- Full remote-driven den routing, takeover management, or routed tab creation.
- Multiple saved desktops, fleet management, or enterprise provisioning.
- Adding JNI or a Rust core solely to reuse protocol types. The checked-in den
  protocol fixtures are the compatibility contract for the first Kotlin app.

## 3. Architecture

```text
Host setup -> LAN policy -> SSH authentication and host-key verification
            -> den list/dirs -> open-detached when requested
            -> attach-session with a PTY -> Android terminal UI
```

Use a Kotlin Android app with replaceable SSH and terminal components. Select
maintained dependencies in phase 0 rather than writing an SSH stack or VT
parser. The SSH component must support public-key authentication, strict
host-key verification, exec channels, PTYs, window changes, timeouts, and
cancellation. The terminal component must support VT rendering, scrollback,
resize, and the required special keys.

| Component | Responsibility |
| --- | --- |
| Host setup UI | Enter the desktop user, numeric LAN IP, and port; show pairing and fingerprint state. |
| LAN policy | Allow only routes through the current local Wi-Fi interface and reject every other route before connecting. |
| Credential store | Hold the per-device private key, public key, pinned desktop host key, and endpoint metadata. |
| SSH transport | Provide exec without a PTY for queries and exec with a PTY for terminal attachment. |
| Den gateway | Implement ping, list, dirs, open-detached, existence checks, and attach-session. |
| Session controller | Own the connection state machine and every reconnect decision. |
| Terminal UI | Render output, send keyboard input, handle resize, detach, clipboard, and visible errors. |

The session controller is the only component allowed to retry a connection.
The SSH library, terminal view, and UI must not start independent retry loops.

### Existing den code: reuse and limits

- Reuse the protocol shapes and checked-in fixtures as test contracts. Implement
  only the request and reply models needed by the app.
- Do not cross-compile the current CLI unchanged. `../den/crates/cli/src/client.rs:35-55`
  connects to a local Unix socket, and `../den/crates/cli/src/attach.rs:35-75`
  executes a local zmx. Neither behavior matches a thin Android client.
- Run den commands on the desktop through SSH. The app renders the resulting
  terminal stream; it does not execute attach locally.
- Keep protocol version negotiation explicit. Refuse incompatible peers before
  opening or changing a workspace.

## 4. LAN-only enforcement

LAN-only is a required behavior, not just a documentation label.

1. Start with a numeric IP address and port so the first release does not depend
   on Internet DNS or a discovery protocol.
2. Before opening a socket, inspect Android network, link, and route information.
   Require an allowed local Wi-Fi interface, a destination inside that
   interface's local prefix, and a route through that same interface.
3. Reject cellular, VPN, public Internet, and ambiguous routes with a visible
   explanation. A private IP range alone is not proof of a local route.
4. Recheck the policy on every reconnect and after a network change.
5. Do not fall back to another network, resolver, relay, or transport.

Android's Internet socket permission is not a LAN-only permission. This check
is app policy, not a security boundary against a modified app. SSH
authentication and host-key verification remain mandatory. Phase 0 must prove
the route checks on the target device; if they cannot be made reliable, stop
and resolve that before calling the app LAN-only.

## 5. Remote den interaction

### Pairing

1. The user enters the desktop SSH user, numeric LAN IP, and port.
2. The app generates a dedicated keypair for the phone.
3. The user installs only the public key on the desktop.
4. The app displays the desktop host-key fingerprint. The user confirms it out
   of band, after which the app pins it.
5. The app runs a read-only ping/list check before enabling workspace actions.

### List and attach to an existing session

1. Query the desktop with read-only operations such as `den ping -j` and
   `den list -j` over SSH exec channels.
2. Let the user select an exact workspace or session.
3. Check that the session still exists immediately before attachment.
4. Open an SSH exec channel with a PTY and run the desktop's attach-session
   flow. The desktop CLI, dend, and zmx perform the actual attach.
5. Connect that PTY stream to the Android terminal view.

### Open a desktop workspace

1. Offer directories returned by the desktop's dirs operation, or allow an
   absolute desktop path to be entered.
2. Call the desktop's open-detached operation so creation does not draw a new
   Ghostty screen on the desktop.
3. Obtain the exact session identity returned by that operation.
4. Verify the session and attach to it using the same path as an existing
   session.
5. Report partial autostart or tab failures visibly; never claim that the whole
   workspace opened when only some members started.

There is one current CLI gap to resolve in phase 0: the hidden open-detached
command prints human-readable text and is not included in the CLI's JSON command
set (`../den/crates/cli/src/args.rs:23-29`,
`../den/crates/cli/src/main.rs:43-54`, and
`../den/crates/cli/src/render.rs:82-100`). Add a stable JSON form to that
existing command, or an equivalent narrow JSON wrapper, so the app does not
parse phrases such as "opened <session>". This should not require a new daemon,
network listener, or wire-protocol operation.

### Command construction

SSH exec requires careful remote command construction. Prefer fixed operations
and validated arguments. Route every unavoidable remote command string through
one hardened quoting function. Property-test spaces, quotes, dollar signs,
command substitution, semicolons, backticks, newlines, and leading dashes.
Never concatenate raw workspace paths, session names, or host input into a
shell command.

### Simultaneous desktop and phone attachment

The first release may use zmx's existing multi-client attach behavior, but this
must be tested and documented rather than assumed. Record input leadership,
resize/reflow behavior, and what each client displays. Do not claim takeover,
`viewed_from`, or routed-tab support when using plain SSH attachment. If those
are required, they become a separate remote-driven protocol work package.

## 6. Security requirements

- Use a per-device key that can be revoked independently.
- Use Android Keystore where the selected SSH stack supports it. Otherwise use
  app-private storage excluded from backups and document that fallback.
- Verify and pin the desktop host key. Never disable strict host-key checking.
- Fail visibly on a changed host key, revoked key, or authentication failure.
  Do not retry these failures.
- Decide before daily use whether the key grants a full desktop shell or is
  restricted to a forced command. A restricted wrapper must allow only the
  fixed query, open, and attach operations and needs its own acceptance tests.
- Keep private keys, session content, and credentials out of logs and crash
  reports.
- Expose fixed app operations, not an arbitrary remote-command field.
- Treat the LAN as untrusted. Local reachability does not replace SSH identity
  and authorization.

## 7. Delivery phases

### Phase 0 - feasibility spike

No full UI yet. Prove the risky boundaries on the target phone and desktop:

- Select SSH and terminal dependencies against the required capability list.
- Connect to a numeric LAN IP and prove the local-route allow/deny checks.
- Prove key generation, public-key authentication, host-key pinning, and visible
  authentication/host-key failures.
- Prove exec queries, a PTY attach stream, terminal rendering, resize, and the
  required special keys.
- Attach manually to one existing desktop session and record input leadership
  and resize behavior while the desktop remains attached.
- Resolve the machine-readable open-detached result and command quoting strategy.

Exit condition: a minimal prototype can reject a non-LAN route, list desktop
sessions, attach to one existing session, render output, accept input, and
detach without harming the remote session.

### Phase 1 - existing-session vertical slice

Implement host setup, LAN policy, credential storage, session listing, exact
existence checks, attach-session, terminal UI, and explicit detach. Do not add
workspace creation yet.

Exit condition: LAN-1 through LAN-5 and LAN-10 through LAN-12 pass on a real
phone.

### Phase 2 - open a desktop workspace

Add the desktop directory picker/path input, machine-readable open-detached,
partial-failure reporting, and attach to the returned session.

Exit condition: LAN-6 passes for both a new workspace and an already existing
workspace, with no duplicate session and no unintended desktop screen.

### Phase 3 - connection and device hardening

Add the single-owner reconnect state machine, network-change handling, app
background/process-death behavior, rotation and resize handling, and security
failure tests. Add text clipboard only after the core path is stable.

Exit condition: LAN-7 through LAN-12 pass repeatedly on the real device.

### Phase 4 - separately gated polish

Consider saved host aliases, home-screen shortcuts, events, notifications, or
full remote-driven routing only after the core acceptance gate passes. Each
item needs its own scope and acceptance tests. Background SSH requires evidence
that foreground-only behavior is insufficient.

## 8. Acceptance gates

Thresholds are proposed until confirmed on the target device.

| ID | Required evidence |
| --- | --- |
| LAN-1 | A public, cellular, or VPN route is rejected before SSH. The allowed Wi-Fi route connects. Network changes are rechecked. |
| LAN-2 | Pairing works with the confirmed fingerprint. A changed host key or revoked key fails visibly with no retry storm. |
| LAN-3 | The app's workspace/session list matches the desktop's JSON list, including attached and detached state. |
| LAN-4 | Attaching preserves session name, start time, and editor process count. No duplicate session appears. Proposed time to visible: <= 5 s on the same Wi-Fi. |
| LAN-5 | Input works in both directions, proposed within 1 s on the LAN. The defined key set, including Esc, Ctrl+C, Ctrl+\\, arrows, and Tab, works completely. |
| LAN-6 | Opening a workspace uses the selected desktop path, creates or reuses exactly one workspace, reports tab failures, and attaches to the returned session without an unintended desktop screen. |
| LAN-7 | Detach, app backgrounding, and app process death leave the remote session and editor alive. Reattach reaches the same session. |
| LAN-8 | An established connection that drops reconnects with capped backoff and explicit state. Authentication and host-key failures are not retried. |
| LAN-9 | Rotation, resize, and simultaneous desktop/phone attachment follow the documented policy without silent session replacement or unexplained display corruption. |
| LAN-10 | Hostile paths and session names are rejected or safely quoted. Tests prove that no injected command executes. |
| LAN-11 | Logs, crash reports, and backups contain no private key, credentials, or captured session content. |
| LAN-12 | The phone runs no den/dend/zmx daemon, and the desktop gains no new network listener. The existing desktop workflow still works. |

## 9. Verification strategy

- Unit-test the LAN policy, protocol models, command quoting, and session state
  machine. Use the den protocol fixtures as compatibility tests.
- Use instrumented Android tests with a fake SSH endpoint for authentication,
  host-key changes, exec/PTY behavior, cancellation, and dropped connections.
  Do not use real credentials in test fixtures.
- Run the complete acceptance table on one real phone and the real desktop.
  Record app version, Android version, den version, network type, and evidence
  for every case.
- Include preservation cases: an existing desktop attachment remains usable,
  detached sessions keep running, and opening from the phone does not change
  workspace identity.

Stop and revisit the architecture if the selected SSH stack cannot enforce host
keys or provide a PTY, the terminal cannot produce the required keys, LAN-only
routing cannot be enforced reliably, or open-detached cannot return a stable
session identity without an accepted desktop change.

## 10. Decisions to record before implementation

1. Target phone, Android version, ROM, and available hardware keyboard.
2. Confirmation that standalone is required and Termux is not an acceptable
   backend.
3. Exact LAN policy: this plan assumes the current Wi-Fi subnet only.
4. SSH and terminal dependencies, selected by the phase-0 capability spike.
5. Full-shell versus restricted desktop key.
6. Simultaneous attach, resize, and takeover policy.
7. Whether foreground-only connections are sufficient or background reconnect
   is a real requirement.
8. The accepted machine-readable open-detached interface.

The app is done when the existing-session and open-workspace paths pass every
applicable LAN gate on real hardware, the evidence is saved, and no non-LAN
fallback or local session daemon has been introduced.
