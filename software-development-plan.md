# Android dock onto den - software development plan

Document status: plan only, 2026-12-22. No implementation or real-device
validation has been done. Detailed evidence and sources are in the linked
appendices.

## 1. Outcome and non-goals

The outcome is a dock that feels like one action, not a remote-admin project:

- One tap or one command shows the same zmx session and the same editor already
  running on the desktop.
- Docking never creates a second session or editor.
- Sleep, roaming and a dropped SSH connection recover without desktop rescue.
- The phone always shows docked, reconnecting, detached or unreachable.
- Keyboard, readable text and text clipboard work before visual polish.

Phase 1 explicitly excludes an Android den/dend/zmx port, a new daemon, a new
protocol, a custom Android app, graphical streaming, headscale, image
clipboard, mount mode and always-on background SSH.

## 2. Recommended architecture

```text
Android                         Desktop, unchanged
+---------------------+        +-----------------------------+
| Termux + OpenSSH    |        | sshd                        |
| dock script         |  SSH   |   -> session existence check|
| Termux:API/Widget   | -----> |   -> den attach-session     |
| extra-keys layout   |  VPN   |      or zmx attach          |
+---------------------+        |   -> existing zmx PTY       |
                               |   -> existing Neovim        |
                               |   -> dend/niri/Ghostty      |
                               +-----------------------------+
```

The phone is a thin terminal, not a second den screen and not a second session
home. This reuses the SSH workflow documented by zmx, den's attach and events
interfaces, and the existing Neovim socket integration.

Installing den or zmx on Android is rejected for phase 1: current den binaries
target glibc Linux rather than Termux's bionic environment, den provisioning
assumes systemd/linger, and a second zmx would split session identity.

## 3. Reuse before writing

| Need | Reuse first | Avoid for now |
| --- | --- | --- |
| SSH and reconnect | OpenSSH, ControlMaster/ControlPersist, autossh, zmx's SSH guide | a new transport protocol |
| Same session | Desktop zmx attach and multi-client support | zmx or dend on Android |
| Session selection | `den list -j` or `zmx list` over SSH | a new listing service |
| Attach environment | `den attach-session` after an existence check | calling attach for a missing name |
| Editor | Existing Neovim and DEN_WORKSPACE socket pattern | an Android editor port |
| One-tap dock | Termux:Widget and a small script | a custom Android app |
| Keyboard | Hardware keyboard plus Termux extra-keys | a new input stack |
| Clipboard | On-demand Termux:API to/from desktop wl-clipboard; OSC 52 only for small in-session copies | the Wayland image bridge |
| Events | `den events` and `den capture` over SSH | a new listener |
| Later graphics | wayvnc plus an Android VNC client, after an on-desktop proof | adding a display stack now |
| Later transport | current VPN, then direct WireGuard or headscale by evidence | headscale in phase 1 |

Sources checked on 2026-12-22 include zmx `docs/posts/ssh.md` and
`docs/posts/getting-started.md`, den `docs/howto.md`, `docs/protocol.md` and
`crates/cli/src/attach.rs`, the Termux project and OSC 52 issue #5324,
headscale's Android guide, and niri's screencasting documentation. Full URLs
and caveats are in `research/existing-tools.md` and `headscale-later.md`.

## 4. Phase 0 and phase 1: prove the manual path, then automate it

### Phase 0 - one week of measurements, no new code

Use the current VPN and an Android SSH client to attach manually to the existing
Vibe/zmx session. Record time-to-visible, reconnects, legibility, battery,
manual recovery and any moment a graphical app was actually needed. Answer the
device, terminal-app and current-VPN questions in `questions/`. This follows
den's existing phone-access advice: measure SSH before writing a listener.

Phase-0 entrance gate: the phone must reach the desktop sshd over the current
VPN on both WiFi and mobile data. If it cannot, solve the network path before
starting the manual dock slice; headscale may move earlier only by that evidence.

### Phase 1A - manual vertical slice on one real device

1. Install Termux from one consistent source and add OpenSSH.
2. Create a dedicated ed25519 key for the phone; install only its public key on
   the desktop.
3. Verify the desktop host-key fingerprint out of band, then pin it.
4. Prove the current VPN route from the phone, including mobile data.
5. List sessions over SSH and select the exact existing dock target.
6. Attach with `ssh -t desktop zmx attach <session>` and confirm the same
   Neovim is visible on Android and the desktop.
7. Type in both directions, detach and reattach, then toggle airplane mode.
8. Record every rough edge before writing the dock script.

### Phase 1B - smallest dock script and terminal configuration

Automate only the proven steps:

- Resolve the configured desktop alias and exact session name.
- List and verify that the session exists. The script enforces attach-only
  behavior; neither `den attach-session` nor raw `zmx attach` is called for a
  missing name. Raw `zmx attach` is an upsert, and `den attach-session` can
  create tab, ssh and new-workspace targets. A missing plain workspace is also
  refused by the daemon, providing a second guard.
- Prefer `den attach-session` after that check when dend answers, preserving
  den's environment and labels. Raw `zmx attach` is the visible fallback when
  dend is down and the session still exists.
- Add a Termux:Widget shortcut, extra-keys layout and readable font settings.
- Mirror den's bounded reconnect policy: retry a dropped established SSH link
  with capped backoff, give up visibly after bounded quick failures, and never
  retry authentication or host-key failures.
- Show docked, reconnecting, detached and unreachable states. Do not present
  stale content as live.
- Bridge the system clipboard in both directions on demand:
  `termux-clipboard-get` to desktop `wl-copy`, and desktop `wl-paste` to
  `termux-clipboard-set`, using the desktop's Wayland session environment.
  Terminal paste alone reaches only the session, not the desktop system
  clipboard. OSC 52 is optional for small in-session copies, not this gate.

Gate-required components are session picker/attach, shortcut and keys,
reconnect/state, and the clipboard bridge. Notifications, boot autostart and
other polish are optional. Where practical, reuse `scripts/e2e_remote.py` and
the den_test fake SSH/zmx harness to test script logic headlessly before the
real-device gate; real-device evidence remains mandatory.

No always-on background service is needed in phase 1.

## 5. Acceptance gate for phase 1

Thresholds below are proposed until the device and user confirm them. Every
test requires evidence on real Android hardware; none has been executed.

| Gate | Proposed pass evidence |
| --- | --- |
| Dock cost | At most one tap or one command; no typed credentials after setup |
| Time to visible | <= 5 s on VPN WiFi and <= 15 s on mobile data |
| Session identity | Same session names, start times and editor process count before/during/after |
| Two-way input | Input appears in the other client within 1 s; no duplicate session |
| Reconnect | Session survives sleep/roam; reattach <= 20 s or one tap plus <= 5 s |
| Keyboard | 100% of the defined key set, including Esc, Ctrl+C, Ctrl+\\, arrows and Tab |
| Legibility | 80x24 text readable without zoom; sustained rating >= 4/5 |
| External display, conditional | If required by the device answer, the same session is visible without clipping and keyboard input works; otherwise out of phase 1 |
| Text clipboard | Both system clipboards match by hash in <= 2 actions and <= 5 s using the Termux:API/wl-clipboard bridge |
| Detach | Visible detached state <= 2 s; desktop session remains alive |
| Recovery | At most one phone tap and zero desktop commands for defined failures |
| Failure safety | Changed host key or revoked key fails visibly with no retry storm |
| State | Docked/reconnecting/detached/unreachable is always explicit |

AT-1..AT-13 in `ssh-docking.md` is the single normative acceptance list.
DRK/NMR scenarios in `ux-acceptance.md` provide detailed steps and evidence for
the same behaviors, not additional independent gates. Mapping: AT-1 to DRK-01;
AT-2/3 to DRK-02/03; AT-4 to DRK-10; AT-5 to DRK-04/05; AT-6 to DRK-06; AT-7
to DRK-07/08; AT-8 to DRK-09; AT-9/10 to NMR-07/09; AT-11 to DRK-11; AT-12 to
NMR-10. AT-13 is optional notifications. If texts diverge, this plan and the AT
list win and the other document must be corrected.

Phase 1 is done only when the manual slice and scripted path pass, evidence is
saved, and remaining rough edges have owners.

## 6. Security and privacy requirements

- Use a per-device ed25519 key and revoke it independently of other devices.
- Decide the key scope before daily use: an unrestricted key grants a full
  desktop user shell, including files and commands, not just session attach.
  Either accept that explicitly for a personal device or use authorized_keys
  `restrict` plus a forced command limited to the dock wrapper, with its own
  acceptance test.
- Verify host keys out of band. Never disable strict host-key checking.
- Keep credentials out of scripts, logs and this repository.
- Bind any later graphical or clipboard forward to loopback and reach it through
  SSH; do not expose a new public listener.
- Use bounded reconnects and visible errors for authentication and host-key
  failures.
- Keep Termux packages from one signing source.
- Later headscale ACLs should allow only the required phone-to-desktop SSH port.

## 7. Later decisions, each with its own evidence gate

### Polish

Consider ntfy notifications, mosh, Termux:Boot and external-display/DeX polish
only after phase-1 measurements identify the problem each one solves.

### Graphical docking

Enter this work only if thin terminal fails a must-have: sustained legibility
below 4/5 or a measured graphical-app need of at least 2 hours/week. First prove
wayvnc on the actual niri desktop, bound to loopback and reached through SSH.
Compare bVNC, Sunshine/Moonlight and RustDesk against the same acceptance
scenarios, including battery and reconnect. Otherwise keep the thin terminal.

### Transport and headscale

Keep the current VPN initially. Prefer direct WireGuard when the only problem
is reachability. Consider headscale only for measured CGNAT/reachability,
identity/ACL/DNS or multi-device requirements. Headscale is a self-hosted
control-server implementation, not a new VPN protocol or an Android client;
the official Tailscale Android client accepts a custom coordination server.
Record DERP dependency, enrollment outage behavior, ACLs, battery and a rollback
drill before migration. Interest in self-hosting is not a trigger.

## 8. Questions that can change the design

The complete question logs remain in `questions/`. Item 2 is the phase-0
entrance blocker, item 3 blocks the phase-1B script but not the manual slice,
and item 1 is the execution prerequisite. The rest can remain recorded while
their assumptions are tested:

1. Which Android device, ROM, terminal app and keyboard will be used? This is
   the execution prerequisite for the manual slice.
2. Can the phone reach the desktop over the current VPN on WiFi and mobile
   data? This is the phase-0 entrance gate.
3. Is the dock target the current Vibe zmx session, and is shared viewing or
   takeover the intended behavior? The exact name blocks phase 1B, not the
   manual slice.
4. Is terminal-only enough, or are graphical apps a measured requirement?
5. What clipboard, external-display and notification behavior is required?
6. What are Android's background, sleep and battery limits on the target device?
7. How are the phone key and first host-key verification provisioned, and is
   full-shell access accepted or restricted to the dock wrapper?
8. Which measured condition would justify mosh, graphical streaming or headscale?

Until answered, the plan assumes one personal Android device, Termux, a thin
terminal, the existing VPN, text clipboard and user-initiated docking.

## 9. Delivery sequence

1. Save phase-0 measurements and resolve the device/VPN questions.
2. Pass the manual vertical slice and save its evidence.
3. Implement only the small dock script and terminal configuration.
4. Pass the phase-1 acceptance gate on the real device.
5. Write a decision record for each later polish, graphics or transport item;
   do not start it without the required evidence.

## 10. Document map

- `ssh-docking.md`: detailed SSH architecture, vertical slice and AT tests.
- `ux-acceptance.md`: product principles, DRK scenarios and recovery matrix.
- `research/existing-tools.md`: tool research, den seams and source quality.
- `headscale-later.md`: transport comparison, triggers and migration tests.
- `questions/`: unanswered questions, working assumptions and decision impact.

Baseline note: appendices initially inspected `origin/main` at
`v0.10.8-1-geda0579`, one commit after the v0.10.8 tag. The parallel #35
working branch then changed the protocol to v2. The mapping below was inferred
from v0.10.8 serde aliases and must be rechecked against the final 0.10.9
artifacts: `tool` to `tab`, `project` to `workspace`, `surface` to `screen`,
`window_alive` to `screen_alive`, ClientRequest `open-project` to
`open-workspace`, `open-remote-project` to `open-remote-workspace`, `taken-over`
to `claimed-by-other`, `window-opened`/`window-closed` to
`screen-opened`/`screen-closed`, and `projects` to `workspaces`. At that
baseline the v1 names were still emitted; the appendices are not the v2
contract by themselves.
