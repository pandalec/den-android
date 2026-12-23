# UX acceptance criteria - docking an Android device onto den

Document ID: DEN-AND-UX-001
Version: 0.1 (draft for review)
Date: 2026-12-22
Status: PLAN ONLY. No implementation, no builds, no tests, no git state changes,
no access to real den peers, no credentials or host keys copied. The den
repository was inspected read-only at origin/main (v0.10.8-1-geda0579) via
`git show origin/main:path`; no uncommitted edits were used or relied on.
Baseline: den v0.10.8-1-geda0579, origin/main, /home/panda/Git/github.com/den
Companion document: questions/ux-questions.md (all open questions, with
assumptions and why each answer matters)
Write scope of this task: this file and questions/ux-questions.md only.

## 1. Purpose

Specify, in measurable form, what "dock an Android device onto den over SSH"
must feel like, and how we will know it does. The request asks for an
experience "as simple and polished as a well-designed desktop dock", in the
style associated with Apple keynote demos. Hype is not a specification, so
section 4 turns that request into eight observable product principles, each
bound to numbered acceptance scenarios in section 10. Nothing in this document
is implemented yet; every scenario is marked "defined, not executed".

Current workflow (user context, 2026-12-22): the desktop is reached through a
VPN; Vibe runs on the desktop; a zmx session is attached to the Vibe session.
It works but feels rough. Desired outcome: dock an Android device onto den over
SSH now (the current VPN path), possibly over headscale later, with the same
zmx session and the same editor, and an experience as simple and polished as a
well-designed desktop dock. Existing SSH, den, zmx, Neovim and terminal/display
tools are reused before any new daemon, protocol or Android app is proposed
(section 5).

## 2. What exists today (den v0.10.8-1-geda0579, origin/main) - the reuse base

All facts in this section were read from the baseline, not from memory:

- den is a stateless CLI (`den`) plus one user daemon (`dend`). zmx keeps the
  PTYs; Ghostty renders; niri manages screens. den replaces none of them
  (README.md, "What it is").
- Every session is a zmx session. Sessions survive screen close, daemon restart
  and compositor restart (README.md, "Concepts").
- Remote channels are plain `ssh`/`scp` over the user's own ssh config. den
  "invents no crypto and opens no ports" (README.md, "Security and trust").
  Daemon-initiated ssh uses `BatchMode=yes`, so a host that wants a password
  shows up as unreachable instead of hanging.
- `den host add user@host` provisions a host (zmx, terminfo, den/dend, a
  systemd user unit, linger) and pins a host key the user confirms (TOFU with
  eyes open). Three host roles exist; a session host needs no compositor
  (README.md, "Remote hosts"; docs/howto.md, "Remote hosts").
- `den ssh <host>` gives a durable shell in the host's zmx; on a den host it
  offers the workspace picker and remote-driven mode, where the client terminal
  becomes the screen and the host reaches it through an `ssh -R` forwarded
  socket. Ownership rule there: "the last opener owns it" (docs/howto.md,
  "Use a den host from here").
- `den host attach <host> <session>` keeps one tab of a remote workspace
  attached and reconnects when ssh drops (crates/cli/src/args.rs). The
  reconnect policy lives in crates/cli/src/attach.rs: ssh exit 255 after at
  least 7 s connected counts as a drop; backoff 1, 2, 4, 8, 16 s; at most 12
  quick failures before giving up.
- `den attach-session <session>` returns an existing session or creates only
  target types that allow creation by name (tab-shaped, `ssh-*` and
  `ssh-newworkspace-*`); a missing plain workspace is refused. The dock still
  pre-checks every target because raw `zmx attach` is an upsert (docs/protocol.md;
  crates/cli/src/attach.rs; crates/daemon/src/server/remote_driven.rs).
  `den attach <session>` reattaches a session on a new screen; `open` with
  `attach: true` hands the client an argv to run `zmx attach` itself.
- `den list -j`, `den capture <session> [--visible]` and `den events` (NDJSON,
  seq/since, 1024-event ring) give listings, scrollback dumps and a state
  stream - the evidence and state-indicator base for the phone
  (docs/protocol.md; docs/research/agent-substrate.md).
- Clipboard across machines today: images only, both directions, only while a
  remote-driven tab is open, only `image/*` up to 16 MiB, needs wl-clipboard
  and a Wayland session on BOTH machines, off by default
  (`[remote] clipboard = true`). Text "already travels with the terminal's own
  selection" (README.md, "Limits"; docs/howto.md, "Copied images across
  machines").
- `[remote.colors]` paints a host's tabs with an OSC 11 background color - a
  ready-made "you are docked to <host>" signal (docs/howto.md, den.toml
  reference).
- den implements exactly one compositor (niri) and one terminal (Ghostty),
  each behind a small trait; a host without a compositor runs backend `none`
  and draws nothing (README.md, "Limits").
- Research note docs/research/phone-access.md (written 2026-12-17, issue #34)
  already frames phone access: measure the ssh-app row for a week before
  writing any listener; a den-built tunnel/relay/rendezvous is rejected; headscale
  checked 2026-12-17 (control plane only; the official mobile apps accept a
  custom coordination server; MagicDNS implemented; no Taildrop, Funnel or
  Tailscale SSH); "nothing in the code changes" for den when the ssh target is
  a MagicDNS name; rules if a listener ever exists (bind a named interface,
  read-only endpoints first, a phone is a viewer, typing needs an explicit flag
  and a takeover); non-goals: no control plane, relay, rendezvous or TLS
  termination in den.
- Research note docs/research/agent-substrate.md (written 2026-12-21, issue
  #31) documents attach, the event stream and takeover semantics (attaching
  hands the terminal to the human).
- Test style to mirror: DEN-STP-001 and DEN-STD-001 (MIL-STD-498 structure,
  stable case-group IDs, a marker per pass, every case states how it is run and
  what evidence it writes).

Architectural constraint that follows, stated explicitly: the phone cannot be
a den "screen" in remote-driven mode, because that mode needs Ghostty + niri +
Wayland on the client and Android has none of them (README.md, "Limits").
Phase 1 therefore docks the phone as a plain ssh terminal that attaches to the
desktop's existing zmx session - thin terminal attachment - and den stays
entirely on the desktop. Whether the phone could run den itself under Termux is
recorded as question Q-16 (assumed no for phase 1).

## 3. Terms

The frozen den vocabulary is used unchanged (docs/vocabulary.md): workspace,
session, tab, screen, host. This plan adds four dock terms:

- dock: the phone attaches, over ssh, to one existing session on the desktop
  host and shows it. Docking never creates a session.
- undock (detach): the phone stops showing the session. The session keeps
  running on the host.
- dock target: the one configured session name the dock attaches to
  (question Q-04).
- manual recovery: any action that requires typing shell commands on the
  desktop, killing processes, editing configs, or re-confirming trust, to get a
  working dock back. Section 11 defines what must never need it. The single
  permitted exception is re-confirming a changed host key, which is a security
  decision, not recovery (question Q-20).

## 4. Product principles - the "keynote" request made observable

Each principle is stated as a measurable criterion, not an adjective. Scenario
IDs refer to section 10; NMR IDs to section 11.

| ID | principle in plain words | observable criterion | scenarios |
| --- | --- | --- | --- |
| PR-1 | One tap, and it is there | dock costs <= 1 tap from the home screen or 1 typed command, 0 typed credentials, 0 host-key prompts after the first confirmed dock; first frame of the dock target visible within the time-to-visible budget (section 12) | DRK-01, DRK-12 |
| PR-2 | It is the same session, not a copy | the session set on the desktop is identical before, during and after docking; exactly one editor process exists; the phone shows the same scrollback tail and cursor position as the desktop screen | DRK-02, DRK-03 |
| PR-3 | Work is never lost and never needs rescuing | every failure in the section 11 matrix recovers with <= 1 tap on the phone and 0 commands on the desktop; session content, editor process, running tabs and scrollback intact | DRK-13, NMR-01..10 |
| PR-4 | You always know where you are | the phone shows exactly one of docked / reconnecting (with attempt count) / detached / unreachable (with timestamp) at all times; stale content is never presented as live | DRK-11, NMR-06 |
| PR-5 | The device gets out of the way | 100 % of a defined key set reaches the session from a hardware keyboard; 80x24 cells readable without pinch-zoom on the built-in display; text clipboard crosses both ways in <= 2 actions; external display shows the session without clipping | DRK-06..09 |
| PR-6 | Detach is as deliberate as dock | one defined gesture undocks; within 2 s the phone shows a local detached state; the host session is untouched; re-docking resumes at the same position | DRK-10 |
| PR-7 | Simple earns its place | the reuse-first ladder of section 5 is followed in order; any new daemon, protocol or app requires the measured evidence of section 13 before it enters the plan; den's "invents no crypto, opens no ports" stays true | section 5, section 13, N-1..N-3 |
| PR-8 | Fail loud, fail safe | missing session, unreachable host, changed host key, dead clipboard helper each produce a visible, specific, one-line error with a next action; never silent, never a hang, never an infinite retry | DRK-02 (negative), DRK-11, NMR-07, NMR-09, NMR-10 |

## 5. Reuse-first ladder

In order, cheapest first. Phase 1 uses rungs 0-2 only. A rung-3 item needs the
section 13 evidence and its own decision record before it is planned.

- Rung 0 - exists today, zero new code: any Android ssh client reaches the
  desktop over the current VPN; on the desktop, `zmx attach <session>` attaches
  to the existing session (zmx keeps the PTY alive independent of any client;
  the zmx README states multiple clients can attach to one session
  simultaneously - verify against the pinned zmx version, question Q-03); den on
  the desktop already lists, captures and streams events for that session
  (`den list -j`, `den capture`, `den events`).
- Rung 1 - configuration only, no scripts: phone ssh config (its own keypair,
  no-prompt behavior, `ServerAliveInterval`/`ServerAliveCountMax` keepalives),
  terminal font size and hardware-keyboard setup, a home-screen one-tap
  shortcut (Termux:Widget `~/.shortcuts` entry, if Termux is the chosen app -
  Q-02), wake lock held only while actively docked (Q-14).
- Rung 2 - small phone-side scripts, no daemons, no app:
  (a) dock script: list and verify the exact target session before any attach;
  prefer `den attach-session <session>` on the desktop when dend answers, so the
  attach stays inside den's registry, labels and listings; fall back to raw
  `zmx attach` with a visible note when dend is down and the session still
  exists (Q-15). Raw zmx attach is an upsert and den attach-session can create
  tab, ssh and new-workspace targets, so the script prints a one-line error and
  makes no attach call when the target is missing.
  (b) reconnect loop mirroring den's own policy in crates/cli/src/attach.rs
  (drop = ssh exit 255 after >= 7 s connected; backoff 1, 2, 4, 8, 16 s; give
  up visibly after 12 quick failures).
  (c) system clipboard scripts: `termux-clipboard-get` piped to desktop
  `wl-copy`, and desktop `wl-paste` piped to `termux-clipboard-set`, using the
  desktop's Wayland session environment (Q-07). Terminal paste reaches only
  the session, not the desktop system clipboard. OSC 52 is optional for small
  in-session copies, not the system-clipboard gate.
  (d) state indicator fed by `ssh desktop den events` plus local ssh status,
  rendering the four states of PR-4.
- Rung 3 - only on measured evidence (section 13): a roaming transport such as
  mosh (new protocol - conflicts with the plain-ssh reuse rule, needs an
  explicit decision, Q-06/Q-11); a graphical streaming daemon on the desktop
  (Sunshine, wayvnc, RustDesk - section 9); a den-side listener (`den serve` -
  explicitly deferred by docs/research/phone-access.md: "measure the first row
  for a week before writing any listener"); an Android app written by this
  project (non-goal N-2).

Headscale later (polish L-1): per docs/research/phone-access.md (checked
2026-12-17), headscale is a control plane only, the official Tailscale Android
app accepts a custom coordination server, MagicDNS is implemented, and "nothing
in the code changes" for den when the ssh target is a MagicDNS name. For the
dock this means the ssh target string swaps from the current VPN address to a
MagicDNS name and nothing else changes; scenario DRK-14 re-runs the phase-1
scenarios over the overlay. Costs named by the research note: one more host to
run, it listens on 443, and it is a single point of failure for new
enrolments.

## 6. Phase 1 must-haves

Each must-have is measurable and maps to scenarios. "Phase 1" means: docking
over the current VPN path, thin terminal attachment, rungs 0-2 only.

- P1-1 One-tap or one-command dock over the existing VPN path. (DRK-01)
- P1-2 Immediate visibility of the same zmx session - the dock target, the
  session the editor/Vibe TUI runs in - within the time-to-visible budget.
  (DRK-01, DRK-03)
- P1-3 No duplicate session: attach-only semantics; identical session set
  before/during/after; visible error and zero creation when the target is
  missing. (DRK-02)
- P1-4 Reconnect after sleep and network changes: bounded auto-reconnect while
  foregrounded, one-tap re-dock otherwise, visible reconnecting state with
  attempt count, visible give-up after the bounded backoff. (DRK-04, DRK-05,
  NMR-03, NMR-04, NMR-10)
- P1-5 Hardware keyboard: 100 % of the defined key set reaches the session,
  modifiers included. (DRK-06)
- P1-6 Readable text: 80x24 cells fully visible without pinch-zoom or
  horizontal scrolling on the built-in display; no mid-token wraps of
  80-column lines; recorded legibility rating >= 4/5. (DRK-08)
- P1-7 Text clipboard both directions in <= 2 user actions and <= 5 s, using
  existing tools only. (DRK-09)
- P1-8 Predictable detach: one defined gesture; visible detached state within
  2 s; host session untouched; clean re-dock at the same position. (DRK-10)
- P1-9 Visible state model at all times: docked / reconnecting / detached /
  unreachable-with-timestamp; no stale-as-live. (DRK-11)
- P1-10 The never-manual-recovery matrix (section 11) passes in full. (DRK-13)
- P1-11 No credential or host-key prompts after the first confirmed dock; the
  first dock shows the host key fingerprint for explicit confirmation.
  (DRK-12, NMR-07)
- P1-12 External display behavior is conditional on Q-08: if external display
  is required, test that the session is visible without clipping, >= 80x24
  cells and keyboard input works (DRK-07); otherwise it is later polish, not a
  phase-1 gate. Device-dependent support is recorded, not assumed (Q-01).

## 7. Later polish (not phase 1)

- L-1 Headscale overlay path; the ssh target becomes a MagicDNS name; DRK-14
  re-validates phase 1 over the overlay. (Q-09)
- L-2 Roaming transport (mosh or similar) - only if measured reconnect failures
  justify a new protocol. (Q-06, Q-11)
- L-3 Graphical docking mode (section 9) - only on section 13 evidence. (Q-11)
- L-4 Image clipboard across the dock - den's image bridge needs Wayland on
  both sides and the phone has none, so this needs a different mechanism and
  its own criteria. (Q-07)
- L-5 OSC 11 host background color on the phone terminal, reusing den's
  `[remote.colors]` pattern, so "docked to desktop" is visible at a glance.
- L-6 Status notifications while undocked (ntfy or similar; listed in the
  measure-first row of docs/research/phone-access.md). (Q-19)
- L-7 Auto-dock triggers (Termux:Tasker on a known WiFi, charging, keyboard
  connect). (Q-14)
- L-8 Android desktop mode / DeX windowing polish on external displays
  (Android 16 desktop mode is reported as rolling out during 2026 -
  device-dependent, verify; Q-01, Q-08).
- L-9 One-writer enforcement and explicit takeover UX when the desktop screen
  also shows the session (depends on Q-03; den's remote-driven mode is
  last-opener-owns, a raw zmx attach is shared).
- L-10 `den serve` read-only viewer - deferred per the den research note
  decision; docking needs typing, so a read-only viewer would not satisfy this
  plan anyway.

## 8. Explicit non-goals

- N-1 No new listener, daemon or open port on the desktop in phase 1. den's
  trust model ("invents no crypto, opens no ports", README.md "Security and
  trust") and the non-goals of docs/research/phone-access.md (no control plane,
  relay, rendezvous or TLS termination in den) stay intact.
- N-2 No Android app written by this project. Existing apps (Termux, ConnectBot,
  Termius, ...) are reused; the choice among them is Q-02.
- N-3 No new protocol in phase 1: no mosh, no WireGuard implementation, no
  QUIC, no custom tunnel.
- N-4 No changes to the den repository under this plan. den stays at the
  v0.10.8-1-geda0579 baseline; any future den change is a separate proposal with its own
  acceptance criteria. (This document was produced with read-only inspection
  only.)
- N-5 The phone as a den screen in remote-driven mode (`den ssh` workspace
  picker, tabs drawn on the client): needs Ghostty + niri + Wayland on the
  client, not available on Android; out of scope. (Q-16)
- N-6 No root, no bootloader unlock, no developer-option hacks required for
  phase 1 acceptance; if a specific ROM needs one, that is recorded as a defect
  against P1-12/Q-01, not silently accepted.
- N-7 No multi-user sharing, no collaboration features, no session migration
  between machines.
- N-8 No graphical desktop streaming in phase 1 (evidence-gated, sections 9
  and 13).
- N-9 No copying of credentials or host keys as part of executing this plan;
  key provisioning on the phone is specified as a question (Q-12), not performed
  here.
- N-10 No promise of live viewing while the phone screen is off. The session
  must survive screen-off; viewing requires the screen on. Wake-lock policy is
  measured, not assumed (Q-14).

## 9. Thin terminal attachment vs graphical desktop streaming

Two candidate meanings of "dock". Phase 1 is the first; the second is
evidence-gated.

| dimension | thin terminal attachment (ssh + zmx attach in a terminal app) | graphical desktop streaming (desktop screen video to the phone: Sunshine+Moonlight, wayvnc+VNC, RustDesk) |
| --- | --- | --- |
| what you see | the exact PTY of the dock target session | whatever the desktop's niri screen draws; the session only if a desktop screen shows it |
| same-session guarantee | by construction: one zmx session, multiple attaching clients (zmx README; verify, Q-03) | indirect: depends on desktop screen ownership; den remote-driven ownership is last-opener-owns, so the physical desktop and the stream can fight over the screen |
| bandwidth | keystrokes + screen updates; usable on mobile data | video stream; heavy on mobile data |
| latency | one RTT | reported sub-10-15 ms on LAN for Sunshine+Moonlight (secondary source; verify in section 13), plus encode/decode |
| text legibility | terminal-rendered at device DPI; crisp at any size | video compression; chroma subsampling reported to soften text (secondary; verify on the real device) |
| input | keyboard-first; touch rough; full key set testable (DRK-06) | full keyboard/mouse/touch, but Wayland/niri input issues are reported for VNC paths and KMS capture bypasses Wayland (niri discussion #680; verify) |
| reconnect | re-attach; state preserved by zmx on the host; mirrors den's own backoff | stream reconnect; but screen ownership may have moved while disconnected |
| new components on the desktop | none (phone-side scripts only, rung 2) | a streaming daemon on the desktop - violates reuse-first unless section 13 evidence demands it |
| battery on the phone | low | high (video decode); measure |
| GUI apps on the phone | no | yes |
| scrollback/search | terminal scrollback + `den capture` | whatever the stream shows |
| external display | the terminal app on the external display (DRK-07) | the phone mirrors the stream |
| security surface | existing ssh only | a new listening service on the desktop |

What user evidence is needed to choose (section 13 gives the procedure): the
user's workflow is TUI-centric (Vibe + zmx + editor on the desktop), which
favors thin attachment; the decision must nevertheless be made on measurements,
not on that argument. The evidence required before any rung-3 graphical
component enters the plan: (a) the section 13 measurement week on the real
phone and real networks; (b) a demonstrated must-have that thin attachment
fails (legibility rating < 4/5 sustained on the actual device, or measured
GUI-app need >= 2 h/week over two weeks); (c) the graphical option passing the
same DRK scenarios with its extra desktop daemon, including the
never-manual-recovery matrix; (d) an explicit decision record. Absent (b),
thin attachment stands and graphical streaming stays a non-goal (N-8).

## 10. Acceptance scenarios on real Android hardware

Style mirrors DEN-STD-001: stable IDs, and every case states how it is run and
what evidence it writes. Marker `device` = executed by hand on real Android
hardware; no automated runner exists yet. ALL scenarios below are DEFINED, NOT
EXECUTED - this task ran no builds and no tests.

AT-1..AT-13 in `ssh-docking.md` is the normative acceptance list. These DRK and
NMR scenarios are detailed implementations and evidence templates for the same
behaviors, not additional independent gates; the mapping is in
`software-development-plan.md` section 5. If wording diverges, the top-level
plan and AT list win and this document must be corrected.

Common preconditions (recorded in each run's report): real Android device with
model, Android version and ROM recorded; terminal app and version recorded
(installed from F-Droid or GitHub releases, not the Play Store build, if Termux
- Q-02); Bluetooth/USB keyboard paired; the current VPN path to the desktop up;
desktop at den v0.10.8-1-geda0579 origin/main with dend running; the dock target session
running on the desktop with the editor/Vibe TUI inside it; screen recording
with visible timestamps plus desktop-side command outputs captured as evidence.

- DRK-01 One-tap dock (P1-1, P1-2). Steps: from the home screen, tap the dock
  shortcut (or type the one dock command). Pass: first frame of the dock target
  visible within the time-to-visible budget (section 12); zero typed input;
  zero credential prompts. Evidence: screen recording with timestamps; desktop
  sshd auth log showing publickey auth.
- DRK-02 Same session, no duplicate (P1-3). Steps: capture `den list -j` and
  the zmx session list on the desktop before dock, during dock, and after
  undock; dock; also attempt a dock while the target session does not exist.
  Pass: session sets and names identical across all three captures; exactly one
  editor process before and during (pgrep count unchanged); the phone-visible
  scrollback tail matches `den capture <session>` output; negative case: a
  visible one-line error within 5 s and the session count unchanged (nothing
  created). Evidence: the command outputs, the recording, the capture diff.
- DRK-03 Same editor state, immediately (P1-2). Steps: on the desktop, leave
  the editor on a known buffer and cursor line; dock. Pass: the phone shows the
  same buffer and cursor line within the time-to-visible budget; the editor
  process count on the desktop is unchanged (no second editor spawned).
  Evidence: recording; `den capture --visible` before and after.
- DRK-04 Reconnect after sleep (P1-4). Steps: dock; lock the phone screen for
  10 min (doze); unlock; return to the app. Pass: the session is visible again
  within 10 s with no tap if auto-reconnect is in scope (Q-06), otherwise
  <= 1 tap plus <= 5 s; the zmx session start time on the desktop is unchanged
  (the session never ended); a marker typed before sleep is still present in
  scrollback; no input typed during the gap is silently applied elsewhere
  (Q-06). Evidence: recording; desktop session start times; sshd log.
- DRK-05 Reconnect after network change (P1-4). Steps: dock on WiFi; switch to
  mobile data; switch back; toggle airplane mode for 30 s. Pass: as DRK-04;
  during each gap the phone shows "reconnecting" with an attempt count; after
  the bounded backoff it shows a visible give-up message with the last error,
  never an infinite spinner. Evidence: recording; network state log.
- DRK-06 Keyboard coverage (P1-5). Steps: in the docked session, run a
  key-echo probe on the desktop; from the phone's hardware keyboard send the
  defined key set: Esc, Tab, Backspace, Delete, arrows, Home, End, PageUp,
  PageDown, the Ctrl+letter combinations the editor uses, Alt+key, F1-F12 where
  the keyboard has them. Pass: 100 % of sent keys received with correct
  modifiers. Evidence: probe log on the desktop vs the sent list.
- DRK-07 External display (P1-12, only when Q-08 answers required). Steps:
  connect the phone to an external
  display (USB-C DisplayPort/HDMI; DeX or Android desktop mode where the device
  supports it); dock. Pass: the dock target is visible on the external display
  without clipping; >= 80x24 cells; keyboard input reaches the session; the
  phone-screen behavior (mirror or blank) is recorded. Device support is
  recorded, not assumed (Q-01, Q-08). Evidence: photo or recording of the
  external display; probe log.
- DRK-08 Readable text (P1-6). Steps: open an 80-column source file in the
  editor inside the dock target; view on the built-in display (portrait and
  landscape) and on the external display if in scope. Pass: all 80 columns
  visible without horizontal scrolling or pinch-zoom; no mid-token line wraps;
  legibility rating >= 4/5 recorded by the user. Evidence: recording; rating
  sheet.
- DRK-09 Text clipboard both ways (P1-7). Steps: copy a known string on the
  phone, run `termux-clipboard-get` through the SSH bridge to desktop `wl-copy`,
  and compare the desktop `wl-paste` SHA-256. Copy a known string with
  `wl-copy` on the desktop, run desktop `wl-paste` through the bridge to
  `termux-clipboard-set`, and compare Android's `termux-clipboard-get` SHA-256.
  Pass: both system clipboards match in <= 2 user actions and <= 5 s per
  direction. Terminal paste into the editor is a separate input test, not a
  desktop system-clipboard write. Images are out of phase-1 scope (Q-07).
  Evidence: hash outputs; recording.
- DRK-10 Predictable detach (P1-8). Steps: dock; undock via the defined gesture
  (Q-18: `ctrl+\` or `zmx detach`, or closing the app - all must be safe);
  re-dock. Pass: within 2 s the phone shows a local detached state; the desktop
  session start time and `den list` state are unchanged; re-dock resumes at the
  same cursor position and scrollback. Evidence: recording; `den list -j`
  before/after.
- DRK-11 State visibility (P1-9). Steps: induce each state - docked, dropped
  link, undocked, unreachable desktop (VPN off). Pass: exactly one of the four
  states is shown at all times; unreachable shows a timestamp and no stale
  content presented as live; a session ended on the desktop while docked shows
  "session ended" within 5 s and creates nothing (feeds NMR-08). Evidence:
  recording of each state.
- DRK-12 No credential prompts (P1-11). Steps: after the first confirmed dock,
  dock five more times, including once after a phone reboot. Pass: zero
  password, passphrase or host-key prompts; the first-ever dock showed the host
  key fingerprint for explicit confirmation. Evidence: recording; sshd log
  showing publickey lines only.
- DRK-13 Never-manual-recovery matrix (P1-10). Steps: execute NMR-01..NMR-10
  (section 11). Pass: every row recovers with <= 1 tap on the phone and
  0 commands on the desktop, session intact, except the single permitted
  security decision in NMR-07 (Q-20). Evidence: per-row recording plus desktop
  session start times.
- DRK-14 Headscale path (L-1, later phase). Steps: repeat DRK-01..DRK-05 with
  the ssh target as a MagicDNS name over headscale. Pass: the same budgets as
  phase 1. Evidence: the same artifacts plus the headscale node list. (Q-09)
- DRK-15 Terminal-vs-graphical evidence run (section 13, later phase). Steps:
  execute the measurement week. Pass: a decision record exists with the metrics
  table and the choose/don't-choose conclusion. Evidence: metrics table;
  decision memo. (Q-11)

## 11. Never-manual-recovery matrix

Definition (section 3): manual recovery = typing shell commands on the desktop,
killing processes, editing configs, or re-confirming trust to get a working
dock back. Required outcome for every row: recovery costs <= 1 tap on the phone
and 0 commands on the desktop, and the session (content, editor process,
running tabs, scrollback) is intact. The only permitted manual step in the
entire matrix is NMR-07's host-key re-confirmation, which is a security
decision and must be explicit and informed (Q-20).

| ID | failure injected while docked | required outcome |
| --- | --- | --- |
| NMR-01 | phone app swiped away / killed | session alive on the desktop; re-dock <= 1 tap; no desktop action |
| NMR-02 | phone rebooted | as NMR-01 |
| NMR-03 | ssh process killed on the phone | auto-reconnect or <= 1 tap; session intact; visible reconnecting state during the gap |
| NMR-04 | WiFi to mobile handover mid-typing | visible reconnecting; no keystroke silently applied to the wrong window; input during the dead gap is discarded with a visible notice or buffered visibly (Q-06); session intact |
| NMR-05 | dend restarted on the desktop | zmx sessions survive (den design); the phone attach survives or re-attaches <= 1 tap; `den list` coherent afterwards |
| NMR-06 | desktop sshd restarted / VPN dropped | unreachable state with timestamp; bounded auto-retry; after the path returns, recovery <= 1 tap; 0 desktop commands |
| NMR-07 | desktop host key changed | visible error naming the mismatch; no silent accept; no prompt loop; after the user explicitly re-confirms the new fingerprint, re-dock <= 1 tap (the one permitted manual step, Q-20) |
| NMR-08 | the dock target session ended on the desktop | phone shows "session ended" within 5 s; creates nothing; offers only existing sessions or a visible error (no duplicate, P1-3) |
| NMR-09 | clipboard helper missing on the desktop (wl-clipboard absent) | the clipboard action fails visibly with a one-line reason; docking and typing unaffected; no hang |
| NMR-10 | reconnect attempts exhausted | after the bounded backoff (mirror den: 12 quick failures) the phone stops and shows "gave up - tap to retry" with the last error; never an infinite spinner, never a frozen UI |

## 12. Measurable budgets (summary)

Values marked (A) are assumptions pending answers in questions/ux-questions.md;
they are the numbers the acceptance scenarios test against until changed.

| metric | budget | scenarios |
| --- | --- | --- |
| time-to-visible, VPN over WiFi | <= 5 s (A, Q-05) | DRK-01, DRK-03, DRK-14 |
| time-to-visible, mobile data | <= 15 s (A, Q-05) | DRK-01, DRK-14 |
| dock action cost | <= 1 tap or 1 command; 0 typed credentials | DRK-01, DRK-12 |
| re-dock after sleep/handover | <= 10 s automatic while foregrounded, else <= 1 tap + <= 5 s (A, Q-06) | DRK-04, DRK-05 |
| session integrity | session set, names, start times, editor process count identical before/during/after | DRK-02, DRK-10, all NMR |
| keyboard coverage | 100 % of the defined key set with modifiers | DRK-06 |
| readable text | 80x24 visible without zoom/scroll; no mid-token wraps; rating >= 4/5 | DRK-07, DRK-08 |
| text clipboard | <= 2 actions and <= 5 s each direction; hash match | DRK-09 |
| detach | visible detached state <= 2 s; host session untouched | DRK-10 |
| state model | one of four states always visible; unreachable timestamped | DRK-11 |
| recovery cost | <= 1 tap on the phone, 0 commands on the desktop, every NMR row | DRK-13 |
| reconnect give-up | bounded (mirror den: 12 quick failures), visible message | DRK-05, NMR-10 |
| battery while docked | <= 10 %/hour over VPN WiFi (A, Q-14), measured not assumed | DRK-04, section 13 |

## 13. Evidence plan for the terminal-vs-graphical choice

Mirrors the decision style of docs/research/phone-access.md ("measure the first
row for a week before writing any listener"). One week, real phone, real
networks (VPN WiFi and mobile data), thin attachment only:

- Metrics per day: time-to-visible (median, p95); reconnect success rate across
  sleep/wake and handover cycles; legibility rating (1-5) for 80-column code on
  the built-in display; battery %/hour while docked; bandwidth MB/hour; count of
  moments a GUI (non-TUI) app was actually needed on the phone; count of
  manual-recovery events (must be 0).
- Decision rule: graphical streaming (rung 3) enters the plan only if thin
  attachment fails a must-have that matters - legibility < 4/5 sustained, or
  GUI-app need >= 2 h/week over two weeks - AND the graphical option then passes
  the same DRK scenarios including the NMR matrix with its extra desktop daemon,
  AND a decision record is written. Otherwise thin attachment stands (N-8
  stays).
- The measurement artifacts live in this repository's research/ area (outside
  this task's write scope); this document only defines what must be measured and
  the rule that consumes it.

## 14. Open questions

All questions this plan could not answer are recorded in
questions/ux-questions.md, each with the assumption this plan made and why the
answer matters. Nothing there blocks this plan; the dependent scenario IDs are
listed per question so an answer updates the criteria in the same change.

## 15. References

Baseline (read-only, origin/main, v0.10.8-1-geda0579, inspected 2026-12-22 via
`git show origin/main:path`):

- README.md - concepts, commands, remote hosts, security and trust, limits
- docs/howto.md - remote hosts, "Use a den host from here", "Copied images
  across machines", the den.toml reference (`[remote.colors]`,
  `[remote] clipboard`)
- docs/protocol.md - socket transport, ops (`attach-session`, `ssh` with
  attach, `open` with attach, `events`), error codes
- docs/vocabulary.md - frozen words: workspace, session, tab, screen, host
- docs/research/phone-access.md - 2026-12-17, issue #34: phone options table,
  headscale check, listener rules, non-goals, "measure the first row for a week"
- docs/research/agent-substrate.md - 2026-12-21, issue #31: attach, event
  stream, takeover semantics
- docs/software-test-plan.md (DEN-STP-001 v2.0) and
  docs/software-test-description.md (DEN-STD-001 v3.0) - test document style
  mirrored in section 10
- crates/cli/src/attach.rs - the Reconnect policy (exit 255, 7 s connected
  threshold, backoff 1/2/4/8/16 s, 12 quick failures) and run_remote_attach
- crates/cli/src/args.rs - `den host attach`, `den attach-session`,
  `den attach`

Web sources (accessed 2026-12-22; primary = project repo/docs, secondary =
articles, not verified against primary unless noted; every web-derived fact
that drives an acceptance criterion is also flagged as an assumption in
questions/ux-questions.md):

- zmx, https://github.com/neurosnap/zmx (primary): persistent sessions,
  `zmx attach`, detach via `ctrl+\` or closing the terminal, multiple clients
  per session (verify against the pinned version, Q-03)
- Termux, https://github.com/termux/termux-app and F-Droid (primary): Android
  terminal with Linux packages including openssh; the Play Store build is
  reported outdated (secondary - verify); Termux:Widget (`~/.shortcuts`
  one-tap scripts) and Termux:API (`termux-wake-lock`,
  `termux-clipboard-get/set`) (primary repos)
- Android 16 desktop mode / DeX on external displays (secondary: Engadget,
  "Android 16 includes a desktop interface Google built from Samsung DeX";
  rollout reports - verify on the actual device, Q-01/Q-08)
- headscale, https://github.com/juanfont/headscale (primary) and the Tailscale
  Android custom coordination server (primary docs); also checked inside den at
  docs/research/phone-access.md on 2026-12-17
- Sunshine + Moonlight and niri KMS capture,
  https://github.com/niri-wm/niri/discussions/680 (primary discussion); wayvnc
  (primary); RustDesk (primary); latency and text-clarity claims are secondary -
  verify in section 13
- Android SSH clients: Termux, ConnectBot, Termius (primary repos/sites);
  JuiceSSH reported unmaintained and removed from Play in Dec 2025 (secondary -
  verify, Q-02)
- Android doze/background restrictions and SSH keepalives
  (`ServerAliveInterval`, wake locks, foreground services) (secondary - verify
  on the actual device/ROM, Q-01)
