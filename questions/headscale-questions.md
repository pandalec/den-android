# Open questions - headscale later-phase transport paper

Status: recorded 2026-12-22. Companion to ../headscale-later.md.

These are the questions the paper could not answer from the den baseline
(/home/panda/Git/github.com/den at origin/main, v0.10.8-1-geda0579, read
read-only via `git show` on 2026-12-22), the local zmx clone
(/home/panda/Git/github.com/zmx, commit d1741f3, read read-only on
2026-12-22), and public sources accessed 2026-12-22. Per the tasking they
are recorded here with assumptions instead of blocking: no question below
was put to the main agent, and none of them blocks the paper or phase 1.

ID namespace: this file uses HQ-1..HQ-19. The phase-1 companion
questions/ssh-questions.md uses Q-1..Q-21; headscale-later.md uses TR-
(triggers) and MT- (migration acceptance tests) against that plan's AT-
ids. HQ/TR/MT prefixes are unique within this paper. Other documents reuse Q
IDs for different questions, so cite the filename and ID together.

Format per entry: the question; why the answer matters; the assumption
headscale-later.md makes in the meantime; what would settle it.

## HQ-1. Which VPN reaches the desktop today, and does it work from the Android device on mobile data?

- Why it matters: option A's viability, the NAT/firewall row of the
  comparison table, and every migration trigger in section 6 depend on it.
  If the current VPN is already Tailscale, "headscale later" means
  self-hosting the control plane - a different decision than adding an
  overlay for reachability.
- Assumption: some VPN (product unknown) gives the desktop reachability
  from the user's machines; the phone cannot necessarily use it today.
- Settles it: the VPN client/config name; a reachability attempt from the
  phone on cell data during phase 1 (the phase-1 plan's acceptance tests,
  ssh-docking.md section 8).

## HQ-2. Is the desktop reachable from the internet at all (public IPv4, CGNAT, router port forward possible)?

- Why it matters: decides whether direct WireGuard (option B) can work
  without a hub, and whether phase-1 ssh works on cell data at all.
- Assumption: the desktop sits behind home NAT, possibly CGNAT; no port
  forward is configured.
- Settles it: a public-IP check from the desktop, the router's WAN
  address, the ISP's answer on CGNAT and port forwards.

## HQ-3. Which Android terminal/SSH app does phase 1 standardize on, and from which install source?

- Why it matters: keyboard and modifier support, background behavior, wake
  locks and the polish of the dock all live in the app; the app's license
  and provenance should be known (Termux is GPL-3.0, OpenSSH is BSD).
- Assumption: Termux with the OpenSSH package, installed from F-Droid or
  GitHub releases - the Google Play version is a deprecated fork
  (https://github.com/termux/termux-app/discussions/4000, accessed
  2026-12-22) - with all Termux plugins from the same source (they must
  share one signing key); Termux:Boot optional; a wake lock held during
  long attaches.
- Settles it: a phase-1 spike on the actual device comparing two or three
  candidate apps (the phase-1 plan's Q-2/Q-3 cover the same ground).

## HQ-4. Does the phone have a hardware or Bluetooth keyboard, and which Android version does it run?

- Why it matters: Neovim/Vibe TUI usability (Ctrl, Esc) and the
  thin-terminal-vs-graphical trade-off in section 4 change completely with
  a real keyboard.
- Assumption: recent Android (13 or later), soft keyboard plus the Termux
  extra-keys row, no hardware keyboard.
- Settles it: the device spec plus a typing test inside Neovim over ssh.

## HQ-5. Feature-matrix discrepancy: which headscale features exist in the release we would pin?

- Question detail: den's docs/research/phone-access.md (checked
  2026-12-17) lists Taildrop, Funnel and Tailscale SSH as not implemented
  in headscale; headscale.net/stable/about/features/ (accessed 2026-12-22)
  lists Taildrop and Tailscale SSH as supported and Funnel/Serve as not.
  Which is true for the pinned release?
- Why it matters: the paper must not over- or under-claim headscale's
  feature set. Even if Tailscale SSH existed, den would not adopt it (den's
  model is plain ssh), but the comparison table's accuracy depends on
  this.
- Assumption: the official features page is the newer source; the den note
  is five days stale.
- Settles it: the CHANGELOG and docs of the exact pinned release (HQ-6).

## HQ-6. Which exact headscale version and Tailscale client version would a migration pin?

- Why it matters: acceptance tests and the operations plan (upgrades,
  security releases) need pinned versions; headscale moves fast (stable
  v0.29.x line, v0.30.0-alpha.1 pre-release as of 2026-12-22) and security
  releases occur (v0.29.7).
- Assumption: the stable v0.29.x line paired with a current Tailscale
  client; exact numbers unverified.
- Settles it: the releases page, CHANGELOG and the release notes'
  client-version recommendations, read at migration time.

## HQ-7. What is wireguard-go's exact license (MIT vs BSD-3-Clause)?

- Why it matters: licensing accuracy in section 2's table. Low practical
  impact (nothing here redistributes wireguard-go), but the paper cites it
  and search results disagreed.
- Assumption: permissive license, listed as MIT on pkg.go.dev.
- Settles it: the LICENSE file at
  https://git.zx2c4.com/wireguard-go/tree/LICENSE read directly.

## HQ-8. What are Tailscale's free Personal tier limits as of 2026-12-22 (users, devices)?

- Why it matters: if hosted Tailscale were ever considered instead of
  headscale, cost and limits matter; it also keeps the provenance
  comparison in section 2 honest.
- Assumption: a free personal tier exists; exact limits unverified (search
  synthesis gave numbers that could not be confirmed against the primary
  page).
- Settles it: https://tailscale.com/pricing read directly.

## HQ-9. Where would headscale run if adopted (the desktop itself, a home server, a VPS)?

- Why it matters: the server-operations row, the single-point-of-failure
  analysis (MT-4) and rollback all depend on it. Running it on the desktop
  avoids a new host but couples the control plane to the very machine being
  docked.
- Assumption: undecided; an always-on home host or VPS is preferred over
  the desktop so the control plane stays independent of the dock target.
- Settles it: the machine inventory (HQ-13) plus an ops/cost discussion.

## HQ-10. Can the niri desktop be captured for graphical streaming at all?

- Question detail: wayvnc can capture through ext-image-copy-capture-v1 and
  niri documents screencasting support, including wlr-screencopy, so the
  any1/wayvnc route is plausible. It is still unverified on the actual niri
  version and seat. Also open: streaming the real seat vs a virtual output
  (privacy), and the older portal/PipeWire route used by other tools.
- Why it matters: section 4's streaming comparison and any later "see the
  desktop" option depend on a working capture path.
- Assumption: unknown until an on-desktop spike; do not reject wayvnc solely
  as wlroots-only and do not assume the niri documentation proves this setup.
- Settles it: a spike testing wayvnc and, if needed, portal capture on the
  actual niri version, plus the Sunshine/RustDesk Wayland support notes.

## HQ-11. What exactly is the phone in den's model: a plain ssh+zmx client, or also a den CLI user over ssh?

- Why it matters: scopes what the transport must carry (ssh only, or more)
  and what the acceptance tests measure. phone-access.md rules say a phone
  is a viewer, never a second drawing screen.
- Assumption: phase 1 = ssh + `zmx attach`, plus optional read-only den
  CLI over the same ssh (`den list`, `den capture`) for status.
- Settles it: the phase-1 plan (ssh-docking.md) and a spike on the device.

## HQ-12. What is the battery baseline: does any VPN client run on the phone today, and can Android battery stats be read for MT-3?

- Why it matters: MT-3 (idle battery) needs a baseline; battery/reconnect
  is a named comparison dimension and the main argument raised against
  always-on overlays.
- Assumption: no VPN client runs on the phone today; battery stats are
  readable via Android settings or `dumpsys batterystats` over adb.
- Settles it: device inspection during phase 1.

## HQ-13. Is there an always-on home server or VPS already operated that could host headscale or a WireGuard hub without new infrastructure?

- Why it matters: the server-operations cost of options B and C hinges on
  this; "one more host" is cheap only if a host already exists.
- Assumption: unknown; den's world today is the desktop plus a notebook.
- Settles it: an inventory of machines and any existing VPS contract.

## HQ-14. zmx license and multi-client attach: what is verified, and what concurrent-attach UX remains open?

- Resolved from the local clone (/home/panda/Git/github.com/zmx, commit
  d1741f3, 2026-12-13, read 2026-12-22): the license is MIT (LICENSE file,
  "Copyright (c) 2025 Eric Bower"); the README lists "Multiple clients can
  connect to the same session"; docs/posts/ssh.md describes attach as an
  upsert and documents `ssh -t host zmx attach <session>` plus the
  RemoteCommand/ControlMaster ssh config and autossh. The phase-1 script guards
  that upsert with an exact-existence pre-check before any attach call.
- Still open: the exact UX when two clients are attached at once (mirrored
  view vs independent state, who owns input, what the desktop user sees
  while the phone is attached) - the README claims multi-client support
  but the paper could not verify the interaction details.
- Why it matters: the dock attaches to the same session the desktop may
  also have open; MT-2 ("no duplicate session") and the takeover rule in
  phone-access.md depend on the answer. The license mattered for the reuse
  claim in section 1 and is now settled (MIT).
- Assumption: multi-client attach works as the README states; concurrent
  input from two clients behaves sanely (last writer wins or similar) -
  unverified.
- Settles it: a two-client attach test on the desktop (one Ghostty tab
  plus one ssh client) observing screen state and input ownership.

## HQ-15. Is self-hosting a requirement, or would hosted Tailscale (free tier) be acceptable for the overlay?

- Why it matters: if hosted Tailscale is acceptable, option C's
  headscale-specific costs (operating a control plane) may be avoidable
  and the comparison changes shape. den's ethos ("invents no crypto,
  opens no ports", no telemetry) suggests self-hosting is preferred.
- Assumption: self-hosting is preferred; headscale is the in-scope
  self-hosted option for this paper.
- Settles it: a user decision recorded in the plan.

## HQ-16. What numeric thresholds count as "as simple and polished as a desktop dock"?

- Why it matters: every migration acceptance test in section 7 (MT-1..MT-8)
  needs a pass/fail number; the paper's numbers are proposals, not
  measurements.
- Assumption: attach <= 15 s, roam reattach <= 20 s, idle drain <= 2% per
  8 h, RTT <= 150 ms for a usable TUI.
- Settles it: user confirmation, or phase-1 baseline measurements that
  recalibrate the proposals.

## HQ-17. May the phone's ssh key get a full shell on the desktop, or should it be restricted?

- Question detail: full shell via key, vs a forced command (`zmx attach`)
  and/or an sshd `Match` block limiting the key's source addresses.
- Why it matters: the identity/keys and ACLs rows of the comparison, and
  the security posture of the dock; den's own rule is "your ssh config,
  never weakened".
- Assumption: decision pending in `questions/ssh-questions.md` Q-21 and the
  top-level plan section 8 item 7; neither full shell nor a restricted form is
  presumed approved. A source-address `Match` block can add defense in depth
  after that choice.
- Settles it: an explicit security decision before daily use, plus the
  restricted forced-command acceptance test if restriction is chosen.

## HQ-18. How do session events reach the phone while detached (notifications), and does that need any always-on connection?

- Why it matters: a "polished dock" includes awareness while not attached;
  if notifications need a permanent channel, the battery dimension
  changes. phone-access.md names ntfy as one option.
- Assumption: out of scope for the transport paper; phase 1 may use
  Termux:API or ntfy later; no always-on channel is assumed.
- Settles it: the phase-1 plan's notification decision (ssh-docking.md
  covers an optional events tail; its Q-9 asks the same).

## HQ-19. Is depending on Tailscale-operated DERP relays (headscale's default DERP map) acceptable, or must a migration run its own DERP?

- Question detail: out of the box headscale fetches the default DERP map
  from controlplane.tailscale.com/derpmap/default; removing that dependency
  means `derp.urls: []` plus an embedded or standalone DERP server you
  operate.
- Why it matters: provenance and sovereignty of the data plane, not just
  the control plane; it also adds another host to operate (HQ-9, HQ-13) and
  affects NAT traversal quality (MT-1, MT-8).
- Assumption: acceptable for a later phase if documented; own DERP
  preferred if HQ-15's answer makes sovereignty a hard requirement.
- Settles it: the HQ-15 decision plus a reachability measurement with and
  without the default DERP map.

## Closing note

No question above was raised with the main agent. Each carries the
assumption headscale-later.md relies on until it is answered, so the paper
remains usable as a plan while the answers are pending. HQ-14 is partially
resolved (zmx license MIT and multi-client support verified from the local
clone); only its concurrent-attach UX detail remains open.
