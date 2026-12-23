# SSH docking plan - Android onto den, phase 1

- Date: 2026-12-22
- Status: plan only. No implementation, no builds, no changes to any repository.
- Baseline: den v0.10.8-1-geda0579 at origin/main (commit eda0579) in /home/panda/Git/github.com/den.
  That working tree is being edited by another agent; this plan cites only
  origin/main content via path:line and changes nothing there.
- Companion document: questions/ssh-questions.md (all open questions, with
  assumptions and why each answer matters).
- ASCII only, per project rule.

## 1. Context and desired outcome

Today the user reaches the desktop through a VPN, runs Vibe there, and
attaches zmx to the Vibe session. It works but feels rough.

Desired outcome: dock an Android device onto den over SSH now (headscale
possibly later), with the same zmx session and the same editor (Neovim), and
an experience as simple and polished as a well-designed desktop dock.

Standing constraint from the task: reuse existing SSH, den, zmx, Neovim and
terminal/display tools before proposing new daemons, protocols, or an
Android app.

## 2. Decision summary

Recommend the thin terminal path:

- Android runs exactly two things: a terminal emulator (Termux) with an
  OpenSSH client, and one small dock script (session picker plus reconnect
  wrapper). No den, no dend, no zmx daemon on Android.
- The desktop keeps owning everything it owns today: sshd, zmx (the PTYs),
  dend (the registry), niri/Ghostty (the screens), Neovim (the launcher
  inside the workspace session).
- Docking is `ssh -t desktop zmx attach <session>`: the same zmx session,
  the same Neovim, multi-client attach that zmx already supports.
- The only new code is the Android-side dock script. It mirrors patterns
  that already exist in den and zmx (citations in section 5); it introduces
  no new daemon, no new protocol, and no Android app.

Phase 1 delivers a vertical slice on a real device (section 7) with
observable acceptance tests (section 8). Graphical desktop streaming and
headscale are explicitly out of scope for phase 1 (sections 3.3, 9, 10).

## 3. Options evaluated

### 3.1 Option A - thin terminal attachment (recommended)

Android is a plain SSH terminal. The dock script first lists and verifies the
exact session, then sshd runs `den attach-session <session>` or
`zmx attach <session>`. Raw zmx attach is an upsert, but the script never calls
it for a missing name. The session, the PTY, Neovim and dend all stay on the
desktop exactly as they are today.

Tradeoffs:
- Gains: zero new infrastructure on the desktop; reuses the user's existing
  ssh setup (keys, config, VPN route); works over high-latency or lossy
  links (text only); tiny battery cost; session identity unchanged (same
  zmx session, same DEN_SESSION environment, same Neovim socket).
- Costs: terminal-only (no graphical apps); special-key friction on a touch
  keyboard (mitigated, section 6.8); den's remote-driven conveniences do not
  apply (see the consequence note in section 4); multi-client resize follows
  zmx leader election (section 6.7).

### 3.2 Option B - install den/zmx/dend on Android (rejected)

- den ships glibc Linux binaries (Rust, workspace version 0.10.8,
  rust-version 1.88, den Cargo.toml; release artifacts are
  den-v<version>-linux-<arch>.tar.gz per den docs/howto.md "Remote hosts").
  Termux is Android with the bionic libc, not glibc Linux: those binaries do
  not run there. Running den on Android means a real port (NDK toolchain,
  bionic compatibility), not an install step.
- Even ported, dend on Android would own no sessions and draw nothing: den's
  own model already has a name for that role, a session host on backend
  "none" (den docs/howto.md "A host without a compositor"), and it exists to
  serve screens that ask for sessions. Android would be a session host with
  no sessions and no screens asking - pure cost.
- den's host provisioning assumes systemd user units and linger
  (`den host add` installs ~/.config/systemd/user/den.service and runs
  `loginctl enable-linger`, den README.md "Remote hosts"); neither exists on
  Android.
- zmx on Android is buildable in principle (Zig) but pointless: PTY
  persistence already lives on the desktop, and a second zmx would create a
  second session home. Session names hash the machine
  (/etc/machine-id, den README.md "Limits"), so an Android zmx would mint
  different workspace names and split identity - the opposite of "the same
  zmx session".
- Verdict: violates the reuse constraint, adds a port and a daemon for no
  functional gain. Rejected.

### 3.3 Option C - graphical desktop streaming (deferred; non-goal in phase 1)

Streaming the desktop's screen (for example wayvnc, RDP, or
Sunshine/Moonlight) to an Android client.

| aspect                | thin terminal (A)                              | graphical streaming (C)                          |
| --------------------- | ---------------------------------------------- | ------------------------------------------------ |
| bandwidth             | text only, works on poor links                 | high, latency-sensitive                          |
| battery               | small                                          | heavy (video decode, always-on radio)            |
| fidelity              | terminal apps only                             | full desktop, including graphical apps           |
| new infrastructure    | none on the desktop                            | new always-on streaming service + client app     |
| small-screen use      | text scales, terminal-reflow concerns only     | desktop UI on a phone screen is cramped          |
| reuse constraint      | reuses ssh + zmx + Neovim as they are          | adds a new display stack beside niri/Ghostty     |

Verdict: streaming is the right answer only if graphical (non-terminal)
apps must be used from Android. Nothing in the stated goal requires that.
Deferred; listed as a non-goal for phase 1 (section 9) and as an open
question (questions/ssh-questions.md).

## 4. Recommended architecture

```
 Android device                          desktop (unchanged)
+---------------------------+      VPN     +----------------------------------+
| Termux (F-Droid/GitHub)   |   ---------> | sshd                             |
|  + openssh client         |   ssh -t     |  +-> zmx attach <session>        |
|  + dock script (new,      |              |       +-> zmx daemon (PTY owner) |
|    the only new code)     |              |            +-> Neovim (launcher) |
|  + Termux:API (clipboard, |              |            +-> tabs (den sessions)|
|    optional)              |              |  +-> dend (registry, unchanged)  |
+---------------------------+              |  +-> niri / Ghostty (unchanged)  |
                                           +----------------------------------+
```

What runs where:

| piece                | Android            | desktop              |
| -------------------- | ------------------ | -------------------- |
| ssh client           | yes (Termux)       | sshd (already there) |
| zmx client (attach)  | no - runs on desktop via ssh RemoteCommand/ssh -t command | yes |
| zmx daemon (PTYs)    | no                 | yes (unchanged)      |
| den CLI / dend       | no                 | yes (unchanged)      |
| Neovim               | no                 | yes, inside the workspace session (unchanged) |
| dock script          | yes (new, small)   | no                   |

Consequence to state plainly: plain `ssh -t desktop zmx attach <session>`
bypasses den's remote-driven mode. That mode (den docs/protocol.md
"Remote-driven mode", den docs/howto.md "Use a den host from here") requires
the den CLI on the client machine: the client runs `den host attach`, which
registers a GHOSTTY_SURFACE_ID, asks its local dend for `remote-argv`, and
reconnects (den crates/cli/src/attach.rs:162, crates/cli/src/pick.rs:167).
Android cannot run the den CLI (section 3.2), so these den remote features
do not apply to the dock:

- `viewed_from` / `on <client>` in listings (den docs/protocol.md, session
  object) - the session still shows as attached (dend polls zmx), but
  without a client name. Verify on device (acceptance test AT-11).
- The image clipboard bridge (wl-clipboard plus Wayland on both sides, den
  docs/howto.md "Copied images across machines") - Android has no Wayland.
  Text system clipboard uses the Termux:API/wl-clipboard bridge in section
  6.9; OSC 52 is optional for small in-session copies.
- Status relay and notify routing to the viewing screen (den docs/howto.md
  "Status badges for your tabs") - notifications stay on the desktop's
  screen; an Android-side path is optional phase-1 scope (section 6.11).

Everything terminal-native keeps working: the session, its scrollback, its
environment (DEN_SESSION, DEN_WORKSPACE), the Neovim instance and its
socket, optional small OSC 52 copies, and the Termux:API system-clipboard
bridge (den.nvim README.md "Clipboard"; section 6.9).

## 5. Repository seams (what this plan reuses, with citations)

All den citations are origin/main at v0.10.8-1-geda0579 (commit eda0579). zmx citations
are the local clone at /home/panda/Git/github.com/zmx.

| seam                                  | citation                                                        | what the dock reuses |
| ------------------------------------- | --------------------------------------------------------------- | -------------------- |
| zmx attach is an upsert; detach key   | zmx docs/posts/getting-started.md (usage block; ctrl+\\ detach; ZMX_NO_DETACH_KEY; `env -u ZMX_SESSION zmx attach other`) | attach/detach semantics, detach key choice (section 6.5, 6.8) |
| zmx over SSH                          | zmx docs/posts/ssh.md (ssh -t; RequestTTY yes; ControlMaster/ControlPersist; autossh) | connection shape and reconnect tooling (section 6.1, 6.6) |
| zmx multi-client leader and resize    | zmx src/loop.zig:649 (leader_client_fd), :921-922 (new leader), :977 (leadership follows user input), :714 (resizeTerm), :1043-1110 (Resize IPC, TIOCSWINSZ, SIGWINCH on re-attach); zmx src/ipc.zig:56 (Resize) | resize and two-screen behavior (section 6.7) |
| zmx socket protocol constants         | den crates/zmx/src/lib.rs (HEADER_LEN, TAG_OUTPUT/TAG_INFO/TAG_TAIL, socket_dir(), session_socket()) | confirms zmx sockets live under ZMX_DIR or XDG_RUNTIME_DIR/zmx on the desktop; nothing to replicate on Android |
| den's attach construction             | den crates/cli/src/attach.rs:34 (run_attach: `zmx attach [--labels] <session> den gate -- <argv>`, env passthrough, ZMX_SESSION/DEN_ROUTE removed) | the exact attach shape den itself uses; the dock issues the same zmx attach the desktop would |
| den's reconnect pattern to mirror     | den crates/cli/src/attach.rs:123-160 (CONNECTED_AFTER = 7s, MAX_QUICK_FAILURES = 12, struct Reconnect: retry only ssh exit 255, backoff 1<<n capped, never retry a link that never connected) | the dock script's reconnect loop copies this policy (section 6.6) |
| den remote attach flow (not available on Android) | den crates/cli/src/attach.rs:162 (run_remote_attach), crates/cli/src/pick.rs:167 (run_ssh_den), crates/cli/src/main.rs:120 (Command::Ssh planning) | documents what the dock does NOT get; bounds phase-1 scope |
| session naming and identity           | den README.md "Concepts" and "Limits"; den docs/vocabulary.md (frozen words; names hash machine-id and path) | dock addresses sessions by their existing den/zmx names; no new naming |
| socket protocol reference             | den docs/protocol.md (attach object, events, capabilities, remote-driven mode) | reference for what dend exposes; phase 1 adds no ops |
| host provisioning and trust model     | den README.md "Remote hosts" and "Security and trust"; den docs/howto.md "Remote hosts" | the desktop side already exists; the dock reuses the same ssh trust model (section 6.2, 6.12) |
| editor integration pattern            | den integrations/README.md and integrations/nvim/nvim-open (DEN_WORKSPACE socket); den.nvim README.md | Neovim stays the desktop's launcher; nothing to integrate on Android (section 6.10) |
| status and notification sequences     | den docs/howto.md "Status badges for your tabs" (OSC 9, OSC 777, OSC 7501, OSC 9;4) | optional Android notification path reuses these (section 6.11) |

## 6. Design details

### 6.1 Connection setup

- Install Termux from F-Droid (stable) or GitHub releases; do not mix sources
  with the Google Play fork - all Termux apps and plugins must share one
  signing key (Termux project announcement, GitHub termux/termux-app
  discussion #4000; accessed 2026-12-22). The Play version is deprecated.
- Install the openssh package in Termux. Generate a dedicated keypair on the
  device (section 6.3); add the public key to the desktop's
  ~/.ssh/authorized_keys. This is the only desktop-side change, and it is
  standard ssh administration, not a den change.
- Reachability: the desktop is already reached through the user's VPN.
  Phase 1 assumes the same route carries ssh to the desktop's sshd. Add a
  Termux-side ssh config entry (Host alias, User, HostName, IdentityFile,
  RequestTTY yes or `ssh -t`, ControlMaster/ControlPersist per zmx
  docs/posts/ssh.md) so the dock command is short.
- No new ports, no new credentials store, no daemon on either side - the
  same security posture den itself declares (den README.md "Security and
  trust": "your ssh config, never weakened").

### 6.2 Host-key verification

- First connect: ssh shows the desktop's host-key fingerprint; the user
  verifies it out of band (against the desktop itself) and accepts. Termux
  then pins it in its own known_hosts. This is the same
  trust-on-first-use-with-eyes-open posture as `den host add` (den
  README.md "Security and trust": scan, confirm one fingerprint, pin).
- Later connects: a changed host key is a hard failure (ssh default). The
  dock script must treat host-key failures as non-retryable - the same rule
  den's Reconnect uses for links that never connected
  (den crates/cli/src/attach.rs:128-160).
- Never use StrictHostKeyChecking no or UserKnownHostsFile /dev/null, in
  line with den's own rule.

### 6.3 Keys and agent

- One dedicated keypair per Android device, generated in Termux
  (ssh-keygen, ed25519). Per-device keys allow revoking one device without
  touching others.
- Scope decision before daily use: as specified, this key grants a full desktop
  user shell, not only session attach. Either accept that explicitly for a
  personal device or restrict the authorized_keys entry with `restrict` and a
  forced command limited to the dock wrapper; the restricted form needs its own
  acceptance test.
- Passphrase: preferred, entered once per Termux session via ssh-agent
  (Termux packages provide ssh-agent). If the device has a hardware-backed
  keystore story (open question Q-12), prefer it; otherwise a passphrase plus
  device lock is the baseline.
- No agent forwarding onto the desktop by default. The dock needs only
  client authentication, not a forwarded agent. Forwarding would add a trust
  edge den does not have today.
- BatchMode-style behavior for any non-interactive dock step, mirroring
  den's daemon-initiated calls (den README.md "Security and trust").

### 6.4 Session selection

- Sessions keep their existing den/zmx names (<hash>-<dir>, den README.md
  "Concepts"); every den session is a zmx session of the same name, so the
  dock addresses exactly what `den list` shows on the desktop.
- Discovery: the dock script lists sessions over ssh (`ssh desktop zmx list`
  or `ssh desktop den list`) and offers a picker. Minimal version: a numbered
  menu in Termux; nicer version: fzf in Termux (available as a package).
- Polished-dock option: one home-screen shortcut per frequent workspace via
  Termux:Widget or Termux shortcuts, each running the dock script with a
  pinned session name (open questions Q-5 and Q-11).
- Session selection happens on the Android side; no new den op, no new
  protocol.

### 6.5 Attach, detach, reconnect

- Attach: the script first lists and verifies that the exact session exists.
  It prefers `ssh -t desktop den attach-session <session>` when dend answers,
  with `ssh -t desktop zmx attach <session>` as the visible fallback. Raw zmx
  attach is an upsert, and den attach-session can create tab, ssh and
  new-workspace targets, so a missing name is an error and no attach call is
  made. A missing plain workspace is also refused by the daemon. This guard
  prevents a dock tap from creating a duplicate session.
- Detach: zmx's detach key is ctrl+\\ (zmx docs/posts/getting-started.md).
  On a touch keyboard this is awkward; the Termux extra-keys row can carry
  it (section 6.8). ZMX_NO_DETACH_KEY exists if ctrl+\\ is needed inside
  Neovim (:terminal). Closing the Termux session also detaches; the PTY
  survives either way - that is zmx's core promise.
- Reconnect: re-running the dock command reattaches. zmx restores terminal
  state and output on re-attach (zmx README.md features), so the dock needs
  no scrollback machinery of its own.

### 6.6 Network loss

- ssh dies on network loss; the zmx session on the desktop does not. This is
  the same durability den relies on for its own remote tabs.
- The dock script wraps ssh in a reconnect loop that mirrors den's Reconnect
  policy (den crates/cli/src/attach.rs:123-160): retry only on ssh exit 255;
  exponential backoff 1<<n seconds capped; give up after a bounded number of
  quick failures; never retry a link that never connected once (wrong key,
  changed host key) - surface the error instead. autossh (zmx
  docs/posts/ssh.md) is an alternative if available in Termux packages
  (open question Q-15); the script policy is the fallback and the reference
  behavior either way.
- On reconnect, zmx re-attach restores state; the user lands back in the
  same Neovim, same cursor, same scrollback.

### 6.7 Terminal resize

- zmx supports multiple clients per session with a leader: the leader
  controls terminal state and size (zmx src/loop.zig:649, :921-922), and
  leadership follows user input (zmx src/loop.zig:977). Resize travels as an
  IPC Resize message; only the leader resizes the PTY via TIOCSWINSZ, and
  SIGWINCH is delivered on re-attach (zmx src/loop.zig:1043-1110; zmx
  src/ipc.zig:56).
- Consequence for docking: when the user types on Android, Android becomes
  leader and the session resizes to the Android terminal; when the user
  types on the desktop Ghostty, the desktop leads again. Last-input-wins.
- Rotation and keyboard open/close in Termux change the terminal size; ssh
  forwards the window size on the channel, zmx applies it when Android is
  leader.
- Risk to verify on device: a large desktop terminal (e.g. 220x60) versus a
  small phone terminal (e.g. 80x24) means the desktop view reflows whenever
  Android leads. If that proves annoying, mitigations are: attach to a
  dedicated tab session sized for mobile, or accept desktop-side reflow.
  Recorded as open question Q-7/Q-8.

### 6.8 Keyboard and special keys

- Hardware keyboard: Termux supports external keyboards natively (Termux
  wiki, Hardware Keyboard; accessed 2026-12-22). If the user's Glove80
  (ZMK, standard BLE HID) pairs with the Android device, Ctrl/Esc/Alt/arrows
  are real keys and most friction disappears (open question Q-4).
- Touch keyboard: Termux extra-keys via ~/.termux/termux.properties
  (extra-keys rows with ESC, TAB, CTRL, arrows, PGUP/PGDN; apply with
  termux-reload-settings). The dock's recommended row includes ESC, TAB,
  CTRL, the arrow keys, and ctrl+\\ for detach.
- Neovim-critical keys: Esc (extra-keys row or hardware), Ctrl (extra-keys
  row latches or hardware), arrows. Verify in the vertical slice.
- Termux Ctrl+Alt shortcuts (e.g. Ctrl+Alt+Q quits Termux) must be known so
  they are not hit by accident mid-session (Termux wiki, Key Shortcuts).

### 6.9 Clipboard

- Phone to desktop system clipboard: run `termux-clipboard-get` on Android and
  pipe it over SSH to `wl-copy` in the desktop's Wayland session environment.
  Terminal paste alone sends keystrokes into the session; it does not write the
  desktop system clipboard.
- Desktop to phone system clipboard: run `ssh desktop wl-paste --no-newline`
  and pipe the result to `termux-clipboard-set` on Android, again using the
  desktop's Wayland session environment. This is an on-demand bridge, not an
  always-on daemon.
- OSC 52 remains an optional convenience for small in-session copies. Termux
  truncates large OSC 52 payloads and does not provide a reliable OSC 52 read
  path, so OSC 52 is not the system-clipboard acceptance mechanism.
- Images: out of scope. den's image bridge needs wl-clipboard and Wayland on
  both sides (den docs/howto.md "Copied images across machines"); Android
  has neither. Non-goal (section 9).

### 6.10 Editor integration

- None needed on Android. Neovim runs on the desktop as the workspace
  launcher (den.toml [launcher], den README.md "Your programs, not mine"),
  inside the zmx session the dock attaches to. The user gets the same
  Neovim instance, the same buffers, the same den.nvim socket
  (integrations/nvim/nvim-open pattern, den integrations/README.md).
- Tools that open files in the workspace's Neovim (yazi, lazygit, scooter
  via nvim-open) keep working unchanged, because they talk to the desktop's
  Neovim socket, not to anything on Android.
- Editing text on Android happens through the terminal: the dock shows
  Neovim's TUI. No editor app on Android, no file sync, no mount mode
  (den's mount mode is for the opposite direction - remote files on a local
  screen, den docs/howto.md "Mount mode").

### 6.11 Notifications (if relevant)

- Today notifications from tabs (OSC 9 / OSC 777, den docs/howto.md "Status
  badges for your tabs") become toasts on the screen that draws the session
  - the desktop. When docked, the user is looking at Android, so desktop
  toasts are missed.
- Optional phase-1 extra, only if wanted (open question Q-9): a small
  Termux-side script tails `ssh desktop den events` (the event stream, den
  docs/protocol.md "Events") and raises termux-notification (Termux:API) on
  `notification` and `status-changed` events. This reuses the existing
  event stream; it adds no den op. If Termux:API is not installed, phase 1
  ships without Android notifications and the desktop remains the
  notification surface.
- Den's status sequences (OSC 7501 building, OSC 9;4 progress) are visible
  in the terminal itself when docked, so the minimal path loses little.

### 6.12 Security

- Trust model: identical to den's - plain ssh, keys only, no new ports, no
  new credential store, host keys pinned (section 6.2), BatchMode-style
  non-interactive steps (section 6.3). den README.md "Security and trust".
- New trust edge introduced by docking: the Android device itself. With the
  unrestricted key in section 6.3, anyone holding the unlocked device gets a
  full desktop user shell: they can read and change the user's files and run
  commands, not merely attach to sessions. Before daily use, either accept
  that risk explicitly or use the restricted forced-command form and test it.
  Mitigations either way: device lock, Termux app protection where available,
  per-device revocable key, and a passphrase on the key. No hardware-key
  attestation assumed (open question Q-12).
- The dock script runs only ssh and zmx/den list commands over the
  authenticated channel; it sends no secrets as process arguments (den warns
  about `den send` doing exactly that, den README.md "Security and trust" -
  the dock avoids the pattern).
- No clipboard image bridge means no image exfiltration path from desktop to
  device beyond what the terminal shows.
- Session names and directory names are visible in the picker by design;
  they are the same names `den list` shows on the desktop.

### 6.13 Logging

- Android side: the dock script logs each attach/detach/reconnect with
  timestamp, session name, ssh exit code, and reconnect attempt number to a
  file under Termux's home (and to the terminal). ssh -v available for
  diagnosis. No persistent always-on logger; the script logs per run.
- Desktop side: unchanged. sshd logs the connections; zmx logs attaches
  (zmx src/loop.zig logs leader changes, e.g. :921); dend's journal and
  `den events` continue to record session state. The dock adds no desktop
  logging requirement.
- Acceptance tests use these logs as observable evidence (section 8).

## 7. Thin vertical slice

One slice, end to end, on the real Android device. Each step is small and
reversible; the slice is done when AT-1 through AT-6 pass (section 8).

1. Install Termux (F-Droid) on the device; install the openssh package.
2. Generate a dedicated ed25519 keypair on the device; append the public key
   to the desktop's authorized_keys (manual, one time).
3. First ssh from Termux to the desktop; verify the host-key fingerprint
   against the desktop console; accept (pins known_hosts).
4. Confirm the desktop is reachable through the existing VPN route from the
   device.
5. From Termux, list sessions (`ssh desktop zmx list` or `ssh desktop den
   list`) and attach to one existing workspace session:
   `ssh -t desktop zmx attach <session>`.
6. Land in the same Neovim that is running on the desktop. Type on Android;
   watch it appear on the desktop Ghostty and vice versa (multi-client).
7. Detach (ctrl+\\ from the extra-keys row, or close the Termux session).
   Re-run the attach command; land back in the same session with state
   intact.
8. Toggle airplane mode on the device for 30 seconds; restore; re-run the
   dock command (or let the reconnect wrapper bring it back); confirm the
   session survived and reattaches.
9. Write down every rough edge observed (keys, resize, clipboard, reconnect)
   as input to the questions file and to phase-1 polish.

The dock script (picker plus reconnect wrapper) is written only after steps
1-8 work by hand; the script automates what the slice proves manually. This
keeps new code minimal and grounded.

## 8. Acceptance tests on a real Android device

All tests are observable on the device and the desktop; no builds, no
den-repo changes. AT = acceptance test.

- AT-1 Connect: from Termux, `ssh desktop` authenticates by key only, no
  password prompt, host key verified and pinned. Pass: a shell on the
  desktop opens.
- AT-2 Attach: `ssh -t desktop zmx attach <session>` lands in the existing
  workspace session; the same Neovim is visible on the desktop Ghostty at
  the same time. Pass: both screens show the same session content.
- AT-3 Two-way input: typing on Android appears on the desktop within a
  second; typing on the desktop appears on Android. Pass: both directions
  work while both are attached.
- AT-4 Detach and reattach: detach from Android (ctrl+\\ or close);
  reattach. Pass: same session, cursor and scrollback intact; session never
  died (check `den list` STATE on the desktop throughout).
- AT-5 Network loss: airplane mode 30 s, restore. Pass: session alive on the
  desktop the whole time; dock reconnects (manually or via wrapper) and
  reattaches without user re-authentication.
- AT-6 Special keys: Esc, Ctrl+C, Ctrl+\\, arrows, Tab all reach Neovim on
  the desktop from the Android keyboard setup (hardware and/or extra-keys
  row). Pass: normal Neovim editing is possible without a desktop.
- AT-7 Resize: rotate the device / open-close the keyboard while attached.
  Pass: the session reflows to the Android size when Android leads; typing
  on the desktop hands leadership back without corruption.
- AT-8 Clipboard text: copy text on Android, run the phone-to-desktop bridge,
  and compare the desktop `wl-paste` content hash. Copy text with `wl-copy` on
  the desktop, run the desktop-to-phone bridge, and compare Android's
  `termux-clipboard-get` hash. Pass: both system clipboards match in both
  directions. Terminal paste into the session is tested separately and does
  not count as a desktop system-clipboard write. Optional small-payload OSC 52
  behavior is recorded separately, not used as this gate.
- AT-9 Host-key change: (on a scratch host or with a temporary known_hosts
  entry) present a wrong host key. Pass: ssh refuses; the dock script does
  not retry-loop on it.
- AT-10 Wrong key: revoke the device key on the desktop. Pass: dock fails
  cleanly with an auth error, no retry storm, session untouched.
- AT-11 den visibility: while docked, `den list` on the desktop shows the
  session as attached. Record whether any client name appears (expected: no
  `viewed_from`, since remote-driven mode is bypassed). Pass: attached state
  is visible; the absence of a client name is documented, not surprising.
- AT-12 Reconnect policy: kill the ssh process mid-session repeatedly.
  Pass: wrapper backs off (1, 2, 4, ... s), gives up after the bounded
  quick-failure count, and never retries a link that never connected.
- AT-13 (optional, if notifications in scope): a tab on the desktop prints
  OSC 9; the device raises a notification via the events tail. Pass: toast
  on Android within a few seconds.

## 9. Non-goals (phase 1)

- No port of den, dend or zmx to Android (section 3.2).
- No new Android app; Termux plus one small script only.
- No new daemon on either side; no new protocol; no new den socket ops.
- No graphical desktop streaming (section 3.3).
- No headscale/Tailscale changes in phase 1; the existing VPN route is used
  as-is (section 10).
- No image clipboard bridge (needs Wayland/wl-clipboard on both sides).
- No den remote-driven mode from Android (needs the den CLI locally);
  consequently no `viewed_from`, no remote status relay, no notify routing
  to the device beyond the optional events tail (section 6.11).
- No mount mode / sshfs on Android.
- No changes to the den repository; no builds or tests run against it.
- No always-on background ssh on the device; docking is user-initiated.

## 10. Phase 2 outlook (not planned here)

- Headscale: the official Tailscale Android client supports a custom
  coordination server (headscale docs, "Android"; tailscale/tailscale-android
  PR #45; accessed 2026-12-22). If phase 1 shows the VPN route is the rough
  edge, phase 2 can put device and desktop on a headscale tailnet and leave
  the dock itself unchanged - the dock only needs an ssh route.
- Graphical streaming, only if a real need for non-terminal apps on Android
  appears (section 3.3).
- Android notifications beyond the optional events tail, if Q-9 answers yes.

## 11. References (all accessed 2026-12-22)

- den repository, origin/main v0.10.8-1-geda0579 (eda0579): README.md; docs/howto.md;
  docs/protocol.md; docs/vocabulary.md; crates/cli/src/attach.rs,
  args.rs, main.rs, pick.rs; crates/zmx/src/lib.rs; integrations/README.md,
  integrations/nvim/nvim-open.
- den.nvim README.md (OSC 52 clipboard inside den sessions).
- zmx repository (local clone): README.md; docs/posts/getting-started.md;
  docs/posts/ssh.md; src/loop.zig; src/ipc.zig.
- Termux project: Google Play deprecation announcement (termux/termux-app
  discussion #4000); Termux wiki (Hardware Keyboard, Touch Keyboard, Key
  Shortcuts); termux.properties extra-keys; Termux:API termux-clipboard.
- zmx.sh documentation mirrors in the zmx repo docs/posts/.
- headscale documentation, "Android"; tailscale/tailscale-android PR #45
  (custom coordination server).
- Open questions and assumptions: questions/ssh-questions.md.
