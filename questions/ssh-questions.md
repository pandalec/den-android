# SSH docking - open questions

- Date: 2026-12-22
- Companion to ssh-docking.md (phase 1 plan, Android docking onto den over
  SSH). Baseline: den v0.10.8-1-geda0579 origin/main (eda0579).
- Rule: every question here is one this plan could not answer from the
  repositories or from public documentation. Each entry states the
  assumption the plan makes in the meantime and why the answer matters.
  None of these block the plan; several are resolved by the vertical slice
  or by acceptance tests (AT-n refers to ssh-docking.md section 8).
- ASCII only.

## Device and app questions

### Q-1 Which Android device and Android version will be docked?
- Assumption: a current device on Android 13 or newer, with the usual
  battery optimizations that can kill background processes.
- Why it matters: Termux reliability, background ssh survival, and
  battery behavior all depend on the Android version and vendor
  (Samsung/Xiaomi/etc. kill background apps aggressively). It also decides
  whether Termux:Widget and Bluetooth keyboards behave as expected.

### Q-2 Is Termux the accepted terminal app, or is another client required?
- Assumption: Termux (F-Droid stable or GitHub releases) with the openssh
  package. Alternatives surveyed 2026-12-22: Termius (polished, closed
  source, freemium), ConnectBot (FOSS, minimal, no local scripting),
  JuiceSSH (removed from Google Play in December 2025, unmaintained).
- Why it matters: the dock script needs a local shell, ssh, and a way to
  run a reconnect loop. Only Termux gives all three without a new app.
  If Termux is not acceptable, the whole thin-terminal path needs a
  different client that can still run `ssh -t host zmx attach <session>`
  and a reconnect story.

### Q-3 Which Termux install source is used, and are plugins allowed?
- Assumption: F-Droid (stable) or GitHub releases, and all Termux apps and
  plugins installed from the same source - mixing sources breaks the apps
  because they must share one signing key (termux/termux-app discussion
  #4000). The Google Play version is a deprecated fork and is not used.
- Why it matters: Termux:API (clipboard fallback, notifications) and
  Termux:Widget (home-screen dock icons) are separate apps that must match
  the main app's signature. Choosing the source decides which optional
  pieces phase 1 can use.

### Q-4 Will a hardware keyboard (the Glove80) be paired with the device?
- Assumption: possibly, via Bluetooth (the Glove80 is a ZMK board and
  presents as a standard BLE HID keyboard). If yes, most special-key
  friction disappears.
- Why it matters: it changes the keyboard design (section 6.8 of the plan):
  with hardware keys, the extra-keys row is a fallback; without it, the
  extra-keys row (ESC, TAB, CTRL, arrows, ctrl+\\) is load-bearing for
  Neovim and for zmx detach. It also affects AT-6.

### Q-5 Is Termux:Widget (home-screen dock icons) wanted for the polished-dock feel?
- Assumption: not required for phase 1; the dock script plus a Termux
  shortcut is enough. Widgets are a polish item.
- Why it matters: "as simple and polished as a well-designed desktop dock"
  may mean one tap from the home screen. That needs Termux:Widget (same
  signature source, see Q-3) or Android shortcuts, and shapes the dock
  script's interface (one entry point with a session argument).

## Desktop and session questions

### Q-6 Does the desktop session's TERM (xterm-ghostty) render correctly in Termux?
- Assumption: mostly yes. den installs the xterm-ghostty terminfo entry on
  hosts it provisions (den docs/howto.md "Remote hosts"), so applications
  inside den sessions emit Ghostty-flavored sequences. zmx re-renders
  terminal state to attaching clients (zmx src/loop.zig uses ghostty-vt),
  but leader clients receive raw ANSI payloads (zmx src/loop.zig:971-972).
  xterm-ghostty is xterm-like and Termux handles xterm-256color sequences;
  specific Ghostty extensions may not render.
- Why it matters: if common sequences (colors, cursor shapes, key
  protocols, OSC 52) misbehave in Termux, the dock needs a TERM override
  strategy or a different terminal app. Resolved by AT-2/AT-6/AT-8 on the
  real device; until then this is the largest single technical risk in the
  plan.

### Q-7 Is zmx's last-input-wins leader behavior acceptable when both the desktop and Android are attached?
- Assumption: yes. zmx elects a leader client that controls terminal state
  and resize, and leadership follows user input (zmx src/loop.zig:649,
  :921-922, :977). Typing on Android resizes the session to the Android
  terminal; typing on the desktop hands leadership back.
- Why it matters: with a large desktop terminal and a small phone terminal,
  the desktop view reflows every time Android leads. If that is annoying,
  phase 1 needs a mitigation (dedicated mobile-sized tab session, or
  accepting reflow). Resolved by AT-7 and user feedback in the slice.

### Q-8 Is simultaneous attachment (desktop Ghostty plus Android on the same session) a desired feature or an accident to avoid?
- Assumption: desired - it is the natural "dock" behavior (pick up the
  phone, keep working; sit at the desk, keep working), and zmx supports
  multiple clients per session natively.
- Why it matters: if simultaneous attach is not wanted, the dock script
  should detach other clients or the user must detach on the desktop first,
  which changes sections 6.5 and 6.7 and the acceptance tests.

### Q-9 Are Android notifications in phase-1 scope?
- Assumption: optional. The plan includes an optional events-tail script
  (ssh desktop den events -> termux-notification) only if wanted; otherwise
  notifications stay on the desktop screen.
- Why it matters: den routes tab notifications (OSC 9 / OSC 777) to the
  screen that draws the session (den docs/howto.md "Status badges"), which
  while docked is the Android terminal - but den does not know that,
  because remote-driven mode is bypassed. Without the optional script the
  user misses "blocked"/"build done" toasts while on the phone. The answer
  decides whether Termux:API is required (Q-3) and whether AT-13 exists.

### Q-10 What exactly is the current VPN route, and will it carry ssh from the device to the desktop?
- Assumption: the user's existing VPN provides device-to-desktop
  reachability today (the user already reaches the desktop through it), and
  sshd on the desktop is reachable on that route. Headscale is a possible
  later replacement, not a phase-1 dependency.
- Why it matters: if the current VPN is desktop-only (e.g. the user VPNs
  from a laptop, not from the phone), phase 1 needs a reachability answer
  first (LAN route, or headscale moved earlier). This is the one question
  that could reorder the phases.

### Q-11 How should session selection present itself: picker list, or one shortcut per workspace?
- Assumption: start with a picker (numbered menu or fzf over
  `ssh desktop zmx list` / `den list`); add per-workspace home-screen
  shortcuts later if wanted (Q-5).
- Why it matters: it decides the dock script's interface and how much
  polish phase 1 must deliver. den session names are hash-prefixed
  (<hash>-<dir>, den README.md "Concepts"), so a raw list is unfriendly;
  the picker should show the directory part.

## Security questions

### Q-12 How should the device key be protected at rest?
- Assumption: ed25519 keypair in Termux with a passphrase, held in
  ssh-agent for the Termux session; device lock as the outer boundary. No
  hardware-backed keystore integration assumed.
- Why it matters: the device is a new trust edge - anyone holding the
  unlocked device gets the user's desktop sessions (plan section 6.12).
  A hardware-backed key (if the device and Termux support it) would raise
  the bar; a passphrase plus device lock is the baseline. The answer also
  decides whether AT-1 can avoid a passphrase prompt on every dock.

### Q-13 Is any desktop-side change beyond authorized_keys acceptable?
- Assumption: no. The only desktop-side change is appending the device's
  public key to ~/.ssh/authorized_keys. No den config change, no new
  service, no firewall change (the VPN route already reaches sshd).
- Why it matters: the den working tree is being edited by another agent and
  this plan must not touch that repository; keeping the desktop change to
  standard ssh administration keeps phase 1 independent of den development.
  If more is needed (e.g. a dedicated sshd on another port), that is a new
  question for the main agent.

## Behavior questions to verify on the device

### Q-14 Does dend show a plain zmx attach (from Android) as "attached" in den list?
- Assumption: yes - dend polls zmx (den README.md "What it is"), and zmx
  tracks attached clients, so the session's STATE should read attached.
  But `viewed_from` / `on <client>` is only set by den's remote-driven mode
  (den docs/protocol.md), which the dock bypasses, so no client name is
  expected.
- Why it matters: status badges, the image clipboard bridge, and notify
  routing all key off den's remote-driven view, not off plain zmx attach.
  If even the attached state does not propagate, the desktop UI misleads
  while docked. Resolved by AT-11.

### Q-15 Is autossh available in Termux packages, and who owns the reconnect loop?
- Assumption: the dock script owns the reconnect loop, mirroring den's
  Reconnect policy (den crates/cli/src/attach.rs:123-160: retry only ssh
  exit 255, backoff 1<<n capped, bounded quick failures, never retry a link
  that never connected). autossh (zmx docs/posts/ssh.md) is an alternative
  if the Termux package exists.
- Why it matters: two reconnect owners (script plus autossh) would
  double-retry and fight; one owner keeps the policy auditable and matches
  AT-12. Availability of autossh in Termux was not verified for this plan.

### Q-16 Does optional OSC 52 copying work end to end on the device (Termux version, Android version)?
- Assumption: OSC 52 is only an optional convenience for small in-session
  copies. The system-clipboard gate uses the Termux:API/wl-clipboard bridge in
  both directions regardless of the OSC 52 result, because terminal paste does
  not write the desktop system clipboard and Termux has OSC 52 size/read limits.
- Why it matters: a failed optional OSC 52 test must not be misreported as a
  system-clipboard failure, and a successful small OSC 52 copy must not be
  treated as proof of the bridge. AT-8 tests the system bridge; any OSC 52
  result is recorded separately.

### Q-17 Can ctrl+\\ (the zmx detach key) be typed reliably on the device?
- Assumption: yes via the Termux extra-keys row (a dedicated key) or a
  hardware keyboard; ZMX_NO_DETACH_KEY exists if ctrl+\\ must stay usable
  inside Neovim's :terminal (zmx docs/posts/getting-started.md).
- Why it matters: detach is the core dock interaction. If ctrl+\\ is
  unreachable, detach degenerates to "close the terminal", which works but
  feels rough - exactly what this plan is meant to fix. Resolved by AT-4
  and AT-6.

## Scope questions for the main agent (not blockers)

### Q-18 Should phase 1 produce the dock script as a deliverable, or is phase 1 only the manual slice plus this plan?
- Assumption: this document is the plan; the vertical slice (section 7)
  proves the manual path first, and the dock script is written only after
  the slice works by hand.
- Why it matters: it sets the expectation for what "done" means for phase
  1 and how much new code will exist on the device.

### Q-19 May phase 2 (headscale) reuse the official Tailscale Android client with a custom coordination server?
- Assumption: yes - headscale documents Android support via the official
  client with a custom server URL (headscale docs "Android";
  tailscale/tailscale-android PR #45; accessed 2026-12-22).
- Why it matters: it decides whether phase 2 needs any new Android software
  at all. If the official client cannot be used (policy or preference),
  phase 2 grows a new app requirement.

### Q-20 Is graphical desktop streaming permanently out, or just out of phase 1?
- Assumption: out of phase 1 only; revisit if a real need for
  non-terminal apps on Android appears (plan section 3.3).
- Why it matters: streaming would add an always-on service on the desktop
  and a client app - the kind of new infrastructure this plan is charged
  to avoid. The main agent should confirm the deferral is acceptable.

### Q-21 Should the phone key grant a full desktop shell or only the dock command?
- Assumption: the manual personal-device slice may use a full-shell key only
  after that risk is accepted explicitly. Before daily use, choose either that
  documented acceptance or an authorized_keys `restrict` entry with a forced
  command limited to the dock wrapper; the restricted form needs its own test.
- Why it matters: the unrestricted key can read and change all the desktop
  user's files and run commands, not merely attach to zmx sessions. This
  changes the threat model, onboarding and security acceptance criteria.
