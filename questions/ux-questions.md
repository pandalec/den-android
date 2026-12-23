# UX questions - docking an Android device onto den

Document ID: DEN-AND-Q-001
Date: 2026-12-22
Status: open questions, recorded here instead of asked (task instruction: do not
block or ask the main agent). Each entry states the question, the assumption
that ux-acceptance.md (DEN-AND-UX-001) made so the plan stays executable, why
the answer matters, and the criteria that depend on it. When an answer arrives,
update the dependent criteria in the same change.
Baseline: den v0.10.8-1-geda0579 at origin/main, inspected read-only. Plan only; nothing
here was executed, built or tested.
Citation quality note: web sources were accessed 2026-12-22 and are listed in
DEN-AND-UX-001 section 15. Items marked "secondary" there are unverified
articles; where such a fact drives an acceptance criterion, the assumption is
stated in the matching question below.

## Q-01 Which Android device, Android version and ROM will be docked?
- Question: what exact device(s), Android version and ROM will the acceptance
  tests run on?
- Assumption in the plan: one personal phone, Android 15 or 16, near-stock ROM;
  terminal app installed from F-Droid or GitHub releases.
- Why the answer matters: external-display and desktop-mode support (DRK-07,
  P1-12), doze and background-kill behavior (DRK-04, NMR-01, NMR-02) and
  hardware-keyboard handling all vary by device and ROM. Some ROMs kill
  background apps aggressively and would fail NMR-01/NMR-02 for reasons outside
  this plan's control; that must be recorded as a device defect, not absorbed
  silently (non-goal N-6). Android 16 desktop-mode rollout claims are secondary
  sources and must be verified on the actual device.
- Depends on: DRK-04, DRK-07, NMR-01, NMR-02, P1-12, L-8, section 12 budgets.

## Q-02 Which terminal app on the phone is acceptable?
- Question: Termux (full Linux userland, Termux:Widget, Termux:API) or a pure
  SSH client (ConnectBot, Termius)?
- Assumption in the plan: Termux, because one-tap docking (Termux:Widget
  `~/.shortcuts`), wake lock (`termux-wake-lock`) and clipboard tooling
  (`termux-clipboard-get/set`) all exist there; the Play Store build is reported
  outdated (secondary source - verify install source).
- Why the answer matters: rungs 1-2 of the reuse ladder (section 5), the
  one-tap dock (DRK-01), reconnect behavior (DRK-04) and the clipboard bridge
  (DRK-09) all depend on app capabilities. A pure SSH client changes the script
  plan and possibly the non-goal N-2 discussion. JuiceSSH being unmaintained is
  a secondary-source claim - verify before excluding it.
- Depends on: section 5, DRK-01, DRK-04, DRK-09, N-2, L-7.

## Q-03 Shared view or takeover when the desktop screen already shows the session?
- Question: when the desktop's own screen shows the dock target and the phone
  docks, may both be attached and typing (zmx multi-client attach), or must the
  phone take over (den remote-driven mode is last-opener-owns)?
- Assumption in the plan: phase 1 permits simultaneous attach (the zmx README
  states multiple clients can attach to one session - verify against the pinned
  zmx version) with a visible indicator of where else the session is attached;
  explicit one-writer enforcement and takeover UX is later polish (L-9).
- Why the answer matters: it defines what "no duplicate session" (P1-3) means
  under concurrency, whether two writers can interleave keystrokes into one PTY
  (a real hazard for NMR-04), and whether den's takeover semantics
  (docs/research/agent-substrate.md) should apply to the phone at all. The den
  research note docs/research/phone-access.md states "a phone is a viewer...
  typing into a session needs an explicit flag and a takeover" - that rule was
  written for a future listener, and whether it should also govern ssh attach is
  exactly this question.
- Depends on: DRK-02, DRK-03, P1-3, NMR-04, L-9, PR-2.

## Q-04 Which session is the dock target, concretely?
- Question: what is the exact zmx session name of "the same zmx/editor session"
  (the one attached to the Vibe session on the desktop), and is it stable across
  reboots?
- Assumption in the plan: the dock target is the workspace session running the
  editor/Vibe TUI on the desktop; the dock script takes the session name as its
  single configuration value; den session names are `<hash>-<dir>` and stable
  per machine and path (README.md, "Concepts").
- Why the answer matters: "immediate visibility of the same session" (P1-2) and
  the no-duplicate tests (DRK-02, DRK-03) are meaningless without a named
  target; if the user actually means several sessions (workspace plus tabs), the
  dock script and DRK-02/03 change shape.
- Depends on: DRK-01, DRK-02, DRK-03, P1-2, P1-3, section 5 rung 2(a).

## Q-05 What is the time-to-visible budget?
- Question: how fast must the first frame of the dock target appear after a tap,
  on the VPN over WiFi and on mobile data?
- Assumption in the plan: <= 5 s over the current VPN on WiFi, <= 15 s on mobile
  data (marked (A) in section 12).
- Why the answer matters: this is the measurable form of "one-tap docking feels
  instant" (PR-1); every time-to-visible criterion in DRK-01/03/14 derives from
  it. Too tight a budget forces rung-3 components; too loose a budget makes the
  "polished dock" claim untestable.
- Depends on: DRK-01, DRK-03, DRK-14, section 12, PR-1.

## Q-06 Reconnect model after sleep and network changes: automatic or one tap?
- Question: must the phone reconnect automatically after sleep/handover, or is
  one-tap re-dock acceptable? What happens to keystrokes typed during a dead gap?
- Assumption in the plan: bounded auto-reconnect while the app is foregrounded
  (mirroring den's own backoff in crates/cli/src/attach.rs: exit 255 after
  >= 7 s connected, 1/2/4/8/16 s, 12 quick failures), one-tap re-dock after the
  app was killed or gave up; input typed during a dead gap is discarded with a
  visible notice, never silently applied elsewhere.
- Why the answer matters: it sets the phase-1 scope of P1-4, the battery cost
  (Q-14), whether a roaming transport like mosh (a new protocol, non-goal N-3 in
  phase 1) is even needed (L-2), and the pass criteria of DRK-04/05 and
  NMR-03/04.
- Depends on: DRK-04, DRK-05, NMR-03, NMR-04, NMR-10, P1-4, L-2, section 12.

## Q-07 What is the clipboard scope?
- Question: text only in phase 1, or also images? Which mechanism?
- Assumption in the plan: phase 1 = text both directions, bridged on demand
  with Termux:API (`termux-clipboard-get/set`) and wl-clipboard
  (`wl-paste`/`wl-copy`) over the same ssh channel. Phone-to-desktop system
  clipboard requires that bridge; terminal paste alone reaches only the
  session. OSC 52 is optional for small in-session copies, not the acceptance
  mechanism; images are deferred (L-4) because den's image bridge needs
  wl-clipboard AND a Wayland session on both machines (README.md "Limits";
  docs/howto.md "Copied images across machines") and the phone has no Wayland
  session.
- Why the answer matters: DRK-09's pass criteria and P1-7 depend on it; den's
  existing `[remote] clipboard` bridge cannot be reused as-is for the phone, so
  assuming otherwise would silently expand scope into a new mechanism.
- Depends on: DRK-09, P1-7, L-4, section 5 rung 2(c).

## Q-08 Is an external display part of "dock" in phase 1?
- Question: must phase 1 support docking to a monitor (USB-C DisplayPort/HDMI,
  DeX, Android desktop mode), or is the phone's built-in display plus a
  Bluetooth keyboard enough for phase 1?
- Assumption in the plan: external display is conditional, not a universal
  phase-1 gate. If Q-08 answers yes, P1-12 and DRK-07 require visible output
  without clipping, >= 80x24 cells and working keyboard input; otherwise it is
  later polish (L-8). Device support is recorded, not assumed (Q-01).
- Why the answer matters: a "desktop dock" metaphor implies a monitor; if the
  user's dock is phone-only, DRK-07 and L-8 shrink and the keyboard criteria
  (DRK-06) carry the whole "device gets out of the way" principle (PR-5).
- Depends on: DRK-07, P1-12, L-8, PR-5, Q-01.

## Q-09 What triggers headscale, and when?
- Question: is the current VPN path sufficient for phase 1, and what event makes
  headscale necessary later (CGNAT, laptop mobility, mobile-data reachability)?
- Assumption in the plan: phase 1 runs over the current VPN; headscale is later
  polish (L-1) that only swaps the ssh target string to a MagicDNS name -
  docs/research/phone-access.md (checked 2026-12-17) states "nothing in the code
  changes" for den in that case; DRK-14 re-validates phase 1 over the overlay.
  Costs named there: one more host to run, port 443, single point of failure for
  new enrolments.
- Why the answer matters: it decides whether phase-1 acceptance must also run
  over an overlay and whether mobile-data reachability is a phase-1 requirement
  or a later one; it also bounds scope so the plan does not quietly become an
  overlay project.
- Depends on: DRK-14, L-1, N-3, section 5 (headscale paragraph).

## Q-10 What may the plan add on the phone side?
- Question: may phase 1 ship small phone-side scripts and config (dock script,
  reconnect loop, clipboard scripts, widget shortcut), or must everything be
  pure existing commands with zero new files?
- Assumption in the plan: rungs 1-2 only - config plus small scripts, no
  daemons, no app, no root (section 5); the scripts live in this repository
  (den-android), not in the den repository (non-goal N-4).
- Why the answer matters: it draws the concrete line of "reuse existing SSH,
  den, zmx, Neovim and terminal/display tools before proposing new daemons,
  protocols or an Android app"; the acceptance scenarios execute exactly these
  artifacts, so the line defines what DRK-01..13 test.
- Depends on: section 5, all DRK scenarios, N-2, N-3, N-4, N-6.

## Q-11 What evidence would justify graphical streaming or any rung-3 component?
- Question: what measured result would make the plan propose a streaming daemon
  on the desktop (Sunshine/wayvnc/RustDesk), a roaming transport (mosh), or a
  den-side listener?
- Assumption in the plan: the section 13 rule - only if thin attachment fails a
  must-have that matters (legibility < 4/5 sustained on the real device, or
  measured GUI-app need >= 2 h/week over two weeks) AND the alternative passes
  the same DRK scenarios including the NMR matrix AND a decision record is
  written; latency and text-clarity claims about streaming are secondary sources
  and must be measured, not quoted.
- Why the answer matters: it is the anti-hype clause (PR-7). Without a numeric
  threshold, "polished like a keynote" could justify any daemon; with it,
  sections 9 and 13 stay a decision procedure instead of a preference. It also
  honors the den research note's own decision style ("measure the first row for
  a week before writing any listener").
- Depends on: section 9, section 13, DRK-15, L-2, L-3, L-10, N-1, N-3, N-8.

## Q-12 How are keys and host keys provisioned on the phone?
- Question: does the phone get its own ssh keypair (generated on the phone,
  authorized on the desktop), and how is the first-dock host key confirmation
  presented?
- Assumption in the plan: the phone gets its own keypair; the first dock shows
  the desktop host key fingerprint for explicit confirmation (TOFU like
  `den host add`); no-prompt behavior afterwards (BatchMode-style); this plan
  copies no credentials or host keys itself (non-goal N-9).
- Why the answer matters: the trust model must stay "your ssh config, never
  weakened" (README.md "Security and trust"); DRK-12 and NMR-07 pass criteria
  and P1-11 depend on it; a shared or copied key would blur which device is
  docking in the desktop's sshd log (which DRK-01 uses as evidence).
- Depends on: DRK-01, DRK-12, NMR-07, P1-11, N-9.

## Q-13 How is an unreachable desktop presented?
- Question: what exactly does the phone show when the desktop cannot be reached,
  and may stale content ever be shown?
- Assumption in the plan: required in phase 1 (P1-9, DRK-11): an explicit
  "unreachable since <timestamp>" state and no stale content presented as live -
  docs/research/phone-access.md lists this as an open question ("stale state is
  worse than none, so it needs a timestamp and an explicit unreachable state").
- Why the answer matters: it is the difference between a dock that fails loud
  (PR-8) and one that silently shows a frozen screen as if live, which would
  fail NMR-06 and mislead the user about whether their input is landing.
- Depends on: DRK-11, NMR-06, P1-9, PR-4, PR-8.

## Q-14 What is the battery budget while docked?
- Question: how much battery may an hour of docking cost, and may a wake lock be
  held while docked?
- Assumption in the plan: wake lock held only while actively docked and
  foregrounded; target <= 10 %/hour over VPN WiFi (marked (A) in section 12),
  measured in the section 13 week, not assumed; auto-reconnect pauses when the
  app is backgrounded.
- Why the answer matters: it decides between auto-reconnect and one-tap re-dock
  (Q-06), constrains L-7 auto-dock triggers, and a dock that drains the phone is
  not "polished" however fast it is (PR-1/PR-5). Android doze behavior behind
  this is secondary-source knowledge - verify on the actual device (Q-01).
- Depends on: DRK-04, Q-06, L-7, section 12, section 13, N-10.

## Q-15 den-mediated attach or raw zmx attach?
- Question: should the dock script attach via `den attach-session <session>` on
  the desktop (when dend answers) or via raw `zmx attach`?
- Assumption in the plan: prefer `den attach-session` when dend answers, so the
  attach stays inside den's registry, labels, environment and `den list`
  visibility; fall back to raw `zmx attach` with a visible note when dend is
  down, because zmx sessions live independently of dend (README.md "Concepts").
  Note: raw zmx attach is an upsert, and den attach-session can create tab,
  ssh and new-workspace targets; a missing plain workspace is refused by the
  daemon. The dock script must therefore verify the exact target exists before
  either call to keep P1-3.
- Why the answer matters: it determines whether the phone dock appears in den
  listings and status, whether den's remote colors (OSC 11, L-5) and event
  stream can drive the phone's state indicator (section 5 rung 2(d)), and what
  evidence DRK-02 can collect; it also decides behavior during a dend restart
  (NMR-05).
- Depends on: DRK-02, DRK-11, NMR-05, NMR-08, L-5, P1-3, section 5 rung 2(a/d).

## Q-16 Could or should the phone run den itself (Termux/proot)?
- Question: is running den/dend on the phone under Termux (proot or similar) in
  scope, now or later?
- Assumption in the plan: no for phase 1. den release binaries target glibc
  Linux while Termux is bionic-based (verify), and a phone dend would add
  nothing for docking because the phone draws no den screen - remote-driven mode
  needs Ghostty + niri + Wayland on the client (README.md "Limits"), which
  Android does not have (non-goal N-5).
- Why the answer matters: it confirms the phase-1 architecture (thin terminal
  attachment to the desktop's zmx session, den entirely on the desktop) and
  prevents scope creep into porting den to Android, which would need its own
  plan and acceptance criteria.
- Depends on: N-5, section 2 (architectural constraint), section 5, Q-10.

## Q-17 May two devices dock at the same time (phone + desktop, or two phones)?
- Question: is simultaneous docking allowed, and if so under what writer rules?
- Assumption in the plan: allowed by zmx multi-client attach (verify, Q-03);
  the desktop screen plus one phone is the tested case (DRK-02/03 already compare
  both); one-writer visibility per Q-03; two phones simultaneously is untested
  and out of phase-1 scope.
- Why the answer matters: it scopes "no duplicate session" (P1-3) and the
  conflict UX (L-9); if simultaneous docking must be forbidden, the dock script
  needs a lock/takeover mechanism, which is a different (larger) phase 1.
- Depends on: DRK-02, DRK-03, Q-03, L-9, P1-3, N-7.

## Q-18 What is the defined detach gesture?
- Question: which gesture undocks - `ctrl+\`, `zmx detach`, closing the app, a
  widget toggle - and must all of them be safe?
- Assumption in the plan: all of `ctrl+\` / `zmx detach` (per the zmx README) and
  closing the app must be safe (the session survives on the host); the widget
  toggles dock/undock; DRK-10 tests the defined gesture plus app-close.
- Why the answer matters: "predictable detach" (P1-8, PR-6) is only testable
  against a named gesture; on Android the back button and app-swipe are also
  de-facto detaches and must not kill the session (NMR-01).
- Depends on: DRK-10, NMR-01, P1-8, PR-6.

## Q-19 Are notifications while undocked in scope?
- Question: should the phone receive session status notifications (working /
  blocked / ended) while not docked (ntfy or similar)?
- Assumption in the plan: later polish (L-6), not phase 1; docs/research/
  phone-access.md lists ntfy in the measure-first row, so it is a candidate, not
  a commitment.
- Why the answer matters: scope control for phase 1; if the user considers
  notifications part of "polished", L-6 moves into phase 1 and gains acceptance
  scenarios.
- Depends on: L-6, section 6 scope, section 13 metrics.

## Q-20 What exactly counts as "manual recovery" (the permitted exception)?
- Question: is the section 11 definition complete - may any row require a
  desktop-side command, and is host-key re-confirmation really the only permitted
  manual step?
- Assumption in the plan: manual recovery = typing shell commands on the
  desktop, killing processes, editing configs, or re-confirming trust; every NMR
  row must recover with <= 1 tap on the phone and 0 commands on the desktop; the
  single exception is NMR-07 (changed host key), which is a security decision
  and must be an explicit, informed prompt - never a silent accept, never a loop.
- Why the answer matters: "what must never require manual recovery" is only
  testable against a written definition; if the user accepts other exceptions
  (e.g., re-pairing a keyboard, re-enabling a wake lock in system settings),
  they must be listed here and in section 11 or the matrix is unfalsifiable.
- Depends on: section 3 (terms), section 11, DRK-13, NMR-07, PR-3.
