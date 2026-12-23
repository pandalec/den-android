# Headscale as a later transport option for the Android den dock

Status: planning and research paper only. Not a deployment, not an
implementation; no repository is changed by this document. Written
2026-12-22.

Baseline: /home/panda/Git/github.com/den at origin/main
(v0.10.8-1-geda0579, commit eda05793fa46, dated 2026-12-22), inspected
read-only with `git show origin/main:path`. Another agent edits that
working tree; nothing here depends on uncommitted edits and nothing here
modifies that repository.

Companion documents in this directory: ssh-docking.md (the phase-1 SSH
docking plan) and questions/ssh-questions.md (its open questions). This
paper is the later-phase transport option paper. This paper and its questions
file use the prefixes TR- (triggers), MT- (migration acceptance tests) and HQ-
(questions); the phase-1 plan uses AT- and Q-. Other documents reuse Q IDs for
different questions, so cite the filename and ID together rather than treating
Q IDs as globally unique.

Scope: one Android device docking to one desktop that runs den, zmx,
Neovim and Vibe. Phase 1 docks the phone over SSH through the VPN the user
already has (see ssh-docking.md). This paper explains what headscale is
and is not, compares three transport options for the dock, defines the
evidence that would justify migrating, and the acceptance tests a
migration would have to pass. Headscale stays out of phase 1 unless that
evidence exists. Every question this paper cannot answer is recorded in
questions/headscale-questions.md with its assumption and why the answer
matters; none of them block this paper, and none were put to the main
agent.

## 1. Baseline: what the dock already reuses

From the den baseline (origin/main, read 2026-12-22) and the local zmx
clone (/home/panda/Git/github.com/zmx, commit d1741f3, 2026-12-13, read
read-only):

- Remote access is plain ssh/scp. README.md (Security and trust): "den
  invents no crypto and opens no ports: remote channels are plain
  `ssh`/`scp` calls". No telemetry, no second credential store.
- Host roles (README.md, Remote hosts): key-based ssh alone gives mounts;
  plus `zmx` and the `xterm-ghostty` terminfo entry gives `den ssh`,
  `den open host:path`, `den focus`, `den list --host`; plus `den` and
  `dend` gives the workspace picker and tabs drawn on the asking screen.
- `den host add` pins the host key you confirm and installs zmx, the
  terminfo entry, checksum-pinned den/dend binaries and a systemd user
  unit with linger; `den host remove` takes back exactly what add
  installed, using the record in `~/.local/state/den/host-add` on the host
  (docs/howto.md, Remote hosts).
- The zmx-over-ssh pattern already exists and is documented on both sides:
  den's docs/howto.md notes the zmx docs suggest `RemoteCommand zmx attach
  %k` in `~/.ssh/config` (with `RequestTTY yes`, ControlMaster and
  ControlPersist), and den passes `RemoteCommand=none` for its own calls so
  they keep working. The zmx docs (docs/posts/ssh.md in the local clone,
  mirrored at https://zmx.sh/ssh) document `ssh -t host zmx attach
  <session>`, describe attach as an upsert (create or attach), and
  recommend autossh for auto-reconnect. The phase-1 dock script must verify the
  exact session exists before either attach call so this upsert cannot create a
  duplicate.
- zmx itself: MIT license (LICENSE in the local clone, "Copyright (c)
  2025 Eric Bower"); its README lists "Multiple clients can connect to the
  same session" and "Re-attaching to a session restores previous terminal
  state and output" among its features. zmx keeps the PTYs alive; den
  builds on exactly that (README.md).
- den-to-den mode forwards a per-host socket back over `ssh -R`; that
  socket speaks only workspace and tab names, never a command line
  (README.md; docs/howto.md, "Use a den host from here").
- The daemon socket is `$XDG_RUNTIME_DIR/den.sock`, mode 0600; dend drops
  peers whose uid is not yours (README.md).
- docs/research/phone-access.md (written 2026-12-17, issue #34) already
  frames phone access: an ssh app plus `zmx attach` / `den capture` needs
  no den code; a den-built tunnel, relay or rendezvous is rejected because
  it conflicts with "invents no crypto, opens no ports"; an external
  overlay is allowed and changes no den code, because den only needs "an
  address that reaches that machine". Its rules include: a phone is a
  viewer, never a second drawing screen; no overlay-specific API.

User context: the desktop is reached through a VPN today, Vibe runs on the
desktop, and zmx is attached to the Vibe session from a terminal. It works
but feels rough. The wanted dock: an Android device attaches to the same
zmx session with the same editor, as simply as a well-designed desktop
dock.

Consequence: every transport option below only has to deliver one
property - ssh reaches the desktop. den, zmx, Neovim and the editor setup
do not change under any option.

## 2. What headscale is and is not

Three things are easy to conflate. WireGuard is a VPN protocol and its
implementations. Tailscale is a product: open-source clients, a proprietary
hosted control plane, and an operated relay network. headscale is an
open-source, self-hosted reimplementation of that control plane.

| piece | what it is | licensing and provenance (as of 2026-12-22) |
| --- | --- | --- |
| WireGuard | VPN protocol; Linux kernel module plus userspace implementations; no control plane, no relay, no DNS, no ACLs | kernel module and wireguard-tools GPLv2 (wireguard.com/repositories); wireguard-go (userspace) permissively licensed, listed as MIT on pkg.go.dev - re-verify the LICENSE file before citing (HQ-7); wireguard-android app Apache-2.0 (COPYING in repo) |
| Tailscale | commercial overlay: open-source clients; hosted coordination server and DERP relay network operated by Tailscale Inc., proprietary; data plane is WireGuard (userspace wireguard-go through Android VpnService on phones) | clients BSD-3-Clause (tailscale.com/opensource); control plane closed source; a free Personal tier exists, limits change - tailscale.com/pricing (HQ-8) |
| headscale | self-hosted open-source implementation of the Tailscale control server (github.com/juanfont/headscale); one Go binary; sqlite by default, PostgreSQL legacy/maintenance; drives the official Tailscale clients, which keep speaking WireGuard | BSD-3-Clause (LICENSE in repo); independent project, not affiliated with Tailscale Inc.; one active maintainer is a Tailscale Inc. employee permitted to contribute during work hours, contributions reviewed by the other maintainers (repo README) - provenance to know, not a legal dependency |

What headscale is not:

- Not a VPN protocol and not a client. The data plane remains the official
  Tailscale clients. On Android that is the official Tailscale app pointed
  at a custom coordination server; a running headscale serves the
  instructions itself at `/android` and `/apple`
  (headscale.net/stable/usage/connect/android/).
- Not a relay network by default. Out of the box headscale fetches the
  default DERP map from `controlplane.tailscale.com/derpmap/default`, so
  Tailscale-operated relays and STUN stay in the path unless `derp.urls`
  is emptied and your own DERP runs (headscale has an embedded DERP server
  option) (config-example.yaml; headscale.net docs). See HQ-19.
- Not a replacement for ssh, den or zmx. It adds reachability and identity
  at the network layer; den still runs plain ssh over it, exactly as over
  today's VPN (phone-access.md: "nothing in the code changes").
- Not feature-frozen relative to Tailscale's hosted service. As of
  2026-12-22 the official features page lists MagicDNS, ACLs and grants
  (huJSON policy), OIDC, tags, autoApprovers, subnet routes, exit nodes,
  ephemeral nodes, dual stack, an embedded DERP option, and also Taildrop
  and Tailscale SSH; Funnel and Serve are listed as unsupported, and OIDC
  groups cannot be used in ACLs (headscale.net/stable/about/features/).
  Discrepancy to note: den's phone-access.md (checked 2026-12-17) listed
  Taildrop, Funnel and Tailscale SSH as not implemented. Treat the
  features page as the newer source and re-verify against the pinned
  release before any migration (HQ-5).
- Not a fixed version. As of 2026-12-22 the releases page shows a stable
  v0.29.x line (v0.29.7 a security release, v0.29.8 the current stable)
  and a v0.30.0-alpha.1 pre-release dated 2026-12-19
  (github.com/juanfont/headscale/releases and CHANGELOG.md). Pin the exact
  version, and the Tailscale client version it expects, at migration time
  (HQ-6).

Caveat on 2026 specifics: version numbers, the feature matrix, license
details and plan limits above were gathered by web search on 2026-12-22
and synthesized from the cited pages; the URLs in section 9 are the primary
sources and must be re-checked when a migration is actually proposed.

## 3. Three transport options for one phone docking to one desktop

"Current VPN" means the VPN the user already uses to reach the desktop;
which product it is, is unknown (HQ-1, HQ-2).

### Comparison table

| dimension | A: current VPN + SSH | B: direct WireGuard | C: headscale + official Tailscale app |
| --- | --- | --- | --- |
| reuse | maximal: ssh, den, zmx and the terminal app all unchanged; the VPN is already operated | high: ssh/den/zmx unchanged, but a new wg interface and keys on the desktop, and possibly a hub host | high: ssh/den/zmx unchanged; official Tailscale Android app pointed at the custom server; one new control-plane host |
| NAT/firewall | solved by the existing VPN (mechanism unknown - HQ-1/HQ-2); sshd already reachable inside it | no rendezvous: needs a public endpoint or router port forward for the desktop, or a VPS hub; PersistentKeepalive from the NATed side | strongest: client endpoint discovery plus DERP relay fallback; only the headscale host needs inbound 443 (TLS reverse proxy in front of the process, which binds a local port such as 8080); clients need outbound only |
| identity/keys | existing ssh keys; the phone gets its own keypair in `authorized_keys`; host-key pinning as today | WireGuard keypairs exchanged out of band (QR code); ssh keys still separate inside the tunnel | node keys registered with headscale (pre-auth key, OIDC, or CLI); rotation via the control plane; ssh keys still used inside the tunnel |
| ACLs | sshd and `authorized_keys` only, plus whatever the VPN enforces | cryptokey routing only (`AllowedIPs`); no per-service ACLs | huJSON policy: ACLs/grants, tags, autoApprovers; can restrict the phone to tcp/22 to the desktop; OIDC groups not usable in ACLs |
| DNS | whatever the VPN provides; an ssh `Host` alias on the phone | none built in; IPs or your own DNS | MagicDNS stable names under the configured base domain; split DNS via nameservers; `den host add` accepts a MagicDNS name unchanged (phone-access.md) |
| server operations | nothing new server-side | a `wg-quick` unit on the desktop; if a hub is needed, operate that VPS (keys, updates, monitoring) | one more host: headscale binary, sqlite file, TLS certificate, reverse proxy on 443; backups; upgrades including security releases; single point of failure for new enrolments and key refreshes - established tunnels usually survive an outage (phone-access.md) |
| battery/reconnect | whatever the current VPN client costs on Android (unknown - HQ-12); ssh reconnect is manual unless wrapped; the zmx session survives drops | WireGuard is silent when idle; PersistentKeepalive (commonly 25 s) wakes the radio periodically at small cost; roams Wi-Fi/cell natively; reported lower drain than always-on Tailscale | the Tailscale Android app is always-on by design (userspace wireguard-go plus netstack); user reports and tailscale/tailscale#18281 indicate higher drain than plain WireGuard, worst on cellular - reported, not measured; roaming handled by client plus DERP |
| rollback | remove the phone's key or Termux profile; the desktop is untouched | delete the tunnel config on both sides; decommission the hub if one was added | `headscale nodes delete` for the phone; clear the app's server config; remove the headscale host; ssh config reverts to the VPN address; den's hosts.toml untouched if a `Host` alias was used |
| complexity | lowest marginal complexity; the roughness is UX, not transport | medium: key ceremony, endpoint reachability, manual rotation, no control plane | highest: control-plane host, TLS, policy file, enrolment flow - but the least NAT pain and the best identity, ACL and DNS story |

### Option A - current VPN + SSH (this is phase 1)

The phone runs a terminal app with an ssh client and attaches to the same
zmx session over the VPN the desktop already uses: `ssh -t panda@desktop
zmx attach <session>`, or the `RemoteCommand zmx attach %k` ssh-config
pattern both the zmx docs and den's docs/howto.md document. Termux is the
assumed app (HQ-3): install it from F-Droid or GitHub releases - the
Google Play version is a deprecated fork (termux/termux-app discussion
#4000) - with the OpenSSH package; Termux and Termux:Boot are GPL-3.0,
OpenSSH is BSD. No new daemon, no new protocol, no Android app of ours, no
den code change. den on the desktop can still be queried over the same ssh
(`den list`, `den capture`) for status. Reconnect after a drop is manual
unless wrapped (ControlPersist, autossh as the zmx docs recommend, a
reconnect loop, Termux:Boot). Weaknesses: reachability is exactly as good
as the current VPN on the phone's networks (unknown, HQ-1/HQ-2); the
"rough" feeling is mostly UX (keyboard, app switching, reconnect), which
transport alone will not fix.

### Option B - direct WireGuard

The official WireGuard Android app (Apache-2.0) talks WireGuard to a peer
configured on the desktop (`wg-quick`) or on a hub. ssh, den and zmx run
over the tunnel unchanged. WireGuard has no control plane: public keys are
exchanged out of band (the desktop shows a QR code, the phone scans it),
endpoints are configured by hand, and there is no rendezvous or relay - so
if the desktop sits behind CGNAT or a NAT without a port forward, the
phone cannot reach it directly and a hub (a VPS you operate) becomes
mandatory. Identity is the keypair; ACLs are only `AllowedIPs`; DNS is
yours. Battery: silent when idle, small keepalive cost, native roaming.
Rollback is clean. This option fits when the only problem is reachability
and a public endpoint or an existing always-on host is available (HQ-2,
HQ-13).

### Option C - headscale

One host runs headscale (BSD-3-Clause, one Go binary, sqlite); the desktop
and the phone both enrol as nodes with the official Tailscale clients (the
phone app pointed at the custom coordination server). ssh, den and zmx run
over the tailnet unchanged; den needs only "an address that reaches that
machine", so a MagicDNS name works in `den host add` exactly like a VPN
address (phone-access.md). Gains over A and B: NAT traversal without port
forwards (endpoint discovery plus DERP fallback), per-device identity with
rotation, a real policy file (ACLs/grants, tags, autoApprovers) that can
limit the phone to ssh only, and MagicDNS names. Costs: one more host to
operate (binary, sqlite, TLS on 443 via reverse proxy, backups, upgrades -
security releases happen, e.g. v0.29.7), a single point of failure for new
enrolments and key refreshes (established tunnels usually survive an
outage), the default DERP map still points at Tailscale-operated
infrastructure unless you run your own DERP (HQ-19), and the Android app's
always-on behavior may cost more battery than plain WireGuard (reported;
measure in MT-3). Note what this option does not give den: Tailscale SSH,
Taildrop and similar are control-plane features den would not adopt anyway
- den's model is plain ssh, and phone-access.md rules out overlay-specific
APIs.

## 4. Thin terminal attachment vs graphical desktop streaming

Where this comparison matters for transport:

- Thin terminal attachment (Termux + ssh + `zmx attach`, same session,
  same editor) needs almost no bandwidth and tolerates high latency and
  relays, so it works over option A, B or C unchanged. The zmx session
  survives transport drops because zmx holds the PTY, and the zmx README
  states multiple clients can connect to the same session; reconnect is an
  ssh concern. Its limits are input (soft-keyboard Ctrl/Esc need Termux
  extra keys or a Bluetooth keyboard - HQ-4) and the concurrent-attach UX
  when the desktop also has the session open (HQ-14), not transport.
- Graphical desktop streaming (stream the niri desktop to the phone)
  exists as Sunshine + Moonlight Android (both GPL-3.0), RustDesk with
  self-hosted hbbs/hbbr (AGPL-3.0), or wayvnc (ISC). wayvnc can capture through
  ext-image-copy-capture-v1, and niri documents screencasting support, so the
  any1/wayvnc path is plausible but remains unverified on this actual desktop
  (HQ-10). Streaming gives
  the whole desktop, not the same session: it is a remote display, needs
  Mbps and low latency, prefers UDP, degrades over DERP relays, costs
  battery in video decode, and exposes whatever is on screen. It would
  make the transport choice matter more (latency, UDP), so it should be
  decided separately and later, with its own measurements.
- Recommendation: decide the transport on the thin-terminal dock
  (sections 3, 6, 7). Per phone-access.md, the phone stays a viewer,
  never a second drawing screen; typing into a session needs an explicit
  flag and a takeover so the desktop stops typing first.

## 5. Recommendation and phase gating

- Phase 1 is option A: current VPN + ssh + zmx attach from the phone (the
  phase-1 plan is ssh-docking.md). No headscale, no WireGuard
  configuration, no new daemon, no den code change, no Android app of
  ours. This matches den's own phone-access.md decision to measure the ssh
  row first.
- Headscale stays out of phase 1. None of the triggers in section 6 is
  known to fire today; adding a control-plane host now would be complexity
  without evidence.
- If a trigger fires, prefer the smallest option that answers it: TR-1
  (reachability) alone, with a public endpoint or an existing always-on
  host, points to option B; TR-1 with CGNAT on both sides, or TR-3
  (identity/ACL/DNS), points to option C. Write the decision and the
  evidence into this repository before any implementation.
- If the current VPN turns out to be Tailscale already (HQ-1), the later
  question is not reachability but whether to self-host the control plane
  (headscale) or keep the hosted one; the triggers below do not apply as
  written.

## 6. Migration triggers (evidence required)

A trigger fires only with a measurement attached. Proposed thresholds are
proposals, not facts (HQ-16). IDs use the TR- prefix to stay distinct from
the phase-1 plan's IDs.

- TR-1 Reachability: MT-1 fails on cellular data for a week of attempts -
  the phone cannot reach the desktop over the current VPN from mobile data
  at all. Evidence: MT-1 log.
- TR-2 Reconnect: MT-2 fails repeatedly (a Wi-Fi/cell roam kills the dock
  more than once a week) and the cause is traced to the transport, not to
  the terminal app. Evidence: MT-2 log plus cause analysis.
- TR-3 Identity/ACL/DNS need: a written requirement appears that ssh keys
  plus the current VPN cannot express - for example the phone may reach
  only ssh, a stable name across networks, or per-device revocation
  without touching sshd. Evidence: the written requirement.
- TR-4 UX attribution: phase-1 acceptance tests pass, the dock still feels
  rough, and measurements attribute the roughness to transport (latency,
  drops) rather than to the terminal app or keyboard. Evidence: MT-8
  numbers plus the user report.
- Non-triggers: "headscale is popular", "Tailscale has a free tier",
  "self-hosting is nice in principle". Interest is not evidence.

## 7. Acceptance tests for a transport migration

Run against the phase-1 baseline first, then against any candidate
transport. IDs use the MT- prefix to stay distinct from the phase-1 plan's
AT-1..AT-13 (ssh-docking.md section 8). Thresholds marked (proposed) need
confirmation (HQ-16).

- MT-1 Reachability on cell data: Wi-Fi off, ssh from the phone to the
  desktop and attach the Vibe zmx session. Pass: attach within 15 s
  (proposed), same session the desktop sees.
- MT-2 Roam: switch Wi-Fi to cell to Wi-Fi mid-session. Pass: the zmx
  session never dies; reattach within 20 s (proposed) without recreating
  the session; no duplicate session.
- MT-3 Idle battery: 8 h with the transport enabled but idle, read from
  Android battery stats. Pass: drain <= 2% (proposed) above the same 8 h
  with the transport off (baseline measured in phase 1, HQ-12).
- MT-4 Control-plane outage (option C only): stop headscale for 30 min.
  Pass: the established tunnel still carries ssh (repeat MT-1); record
  that new enrolment and key refresh fail; restart and confirm recovery.
- MT-5 Rollback drill: remove the candidate transport completely. Pass:
  the phase-1 path works again within 10 min; `den host status` shows no
  drift; hosts.toml unchanged.
- MT-6 ACL scope (option C only): policy allows phone to desktop tcp/22
  only. Pass: ssh works; a connection to another port is refused; the
  policy file is versioned with the plan.
- MT-7 Name stability (option C only): the MagicDNS name resolves on the
  phone; `ssh panda@<name>` and, if registered, `den host add` with that
  name behave as with the VPN address. Pass: only the address changed.
- MT-8 Latency and throughput: ping RTT and iperf3 over the candidate
  transport vs the phase-1 baseline. Pass (proposed): RTT <= 150 ms for a
  usable TUI; throughput recorded, not a gate for thin terminal, but
  required input for any later streaming decision.

## 8. Rollback summary

All three options roll back below the ssh layer, which is why den's "your
ssh config, never weakened" model survives them: A removes a phone key or
app profile; B deletes tunnel configs (and a hub if one was added); C
deletes the node from headscale, clears the app config and removes the
headscale host. MT-5 is the drill that proves it. No option requires
changing den, zmx or the editor setup.

## 9. Sources

All web sources accessed 2026-12-22. Den baseline read via
`git show origin/main:path` on 2026-12-22; the zmx clone at
/home/panda/Git/github.com/zmx (commit d1741f3, 2026-12-13) read
read-only on 2026-12-22.

Den baseline (origin/main, v0.10.8-1-geda0579):

- README.md - transport model, host roles, security and trust, limits
- docs/howto.md - remote hosts, `RemoteCommand zmx attach %k`, port
  forwards, den-to-den mode
- docs/research/phone-access.md - phone access options, headscale check of
  2026-12-17, rules, non-goals (issue #34)

zmx (local clone and docs):

- /home/panda/Git/github.com/zmx: LICENSE (MIT), README.md (features
  incl. multiple clients per session), docs/posts/ssh.md (`ssh -t host
  zmx attach`, RemoteCommand/ControlMaster config, autossh), commit
  d1741f3 dated 2026-12-13
- https://github.com/neurosnap/zmx and https://zmx.sh/ssh (upstream and
  docs mirror)

Companion documents in this directory (read 2026-12-22, not modified):

- ssh-docking.md - phase-1 SSH docking plan (its acceptance tests are
  AT-1..AT-13, its questions Q-1..Q-21 in questions/ssh-questions.md)
- questions/ssh-questions.md - phase-1 open questions

headscale:

- https://github.com/juanfont/headscale (repo, README provenance)
- https://github.com/juanfont/headscale/blob/main/LICENSE (BSD-3-Clause)
- https://github.com/juanfont/headscale/releases (v0.29.x stable line,
  v0.30.0-alpha.1 pre-release)
- https://github.com/juanfont/headscale/blob/main/CHANGELOG.md
- https://github.com/juanfont/headscale/releases/tag/v0.29.7 (security
  release)
- https://headscale.net/stable/about/features/ (feature matrix)
- https://headscale.net/stable/usage/connect/android/ (custom
  coordination server on Android; `/android` and `/apple` endpoints)
- https://headscale.net/stable/ref/policy/ ,
  https://headscale.net/stable/ref/acls/ ,
  https://headscale.net/stable/ref/oidc/ ,
  https://headscale.net/stable/ref/routes/ (policy, ACLs, OIDC, routes)
- https://headscale.net/stable/about/faq/
- https://raw.githubusercontent.com/juanfont/headscale/main/config-example.yaml
  (default DERP map URL, `derp.urls`, sqlite default, listen port)
- https://github.com/juanfont/headscale/blob/main/docs/ref/configuration-options.md

Tailscale:

- https://tailscale.com/opensource (clients BSD-3-Clause; control plane
  proprietary)
- https://tailscale.com/pricing (free Personal tier; limits change)
- https://github.com/tailscale/tailscale (clients)
- https://github.com/tailscale/tailscale/issues/18281 (stateless VPN on
  mobile / battery feature request)

WireGuard:

- https://www.wireguard.com/ and https://www.wireguard.com/quickstart/
- https://www.wireguard.com/repositories/ (kernel module, wireguard-tools:
  GPLv2)
- https://git.zx2c4.com/wireguard-go/about/ and
  https://pkg.go.dev/golang.zx2c4.com/wireguard (wireguard-go license -
  re-verify, HQ-7)
- https://github.com/WireGuard/wireguard-android/blob/master/COPYING
  (Apache-2.0)
- https://github.com/pirate/wireguard-docs (unofficial docs: NAT,
  keepalive, roaming)

Android side:

- https://github.com/termux/termux-app/blob/master/LICENSE.md (GPL-3.0)
- https://github.com/termux/termux-app/discussions/4000 (Google Play
  version deprecated; use F-Droid or GitHub releases)
- https://github.com/termux/termux-boot (GPL-3.0)

Graphical streaming (section 4 only):

- https://github.com/LizardByte/Sunshine (GPL-3.0)
- https://github.com/moonlight-stream/moonlight-android (GPL-3.0)
- https://github.com/rustdesk/rustdesk and
  https://github.com/rustdesk/rustdesk-server (AGPL-3.0)
- https://github.com/any1/wayvnc (ISC; ext-image-copy-capture-v1 support,
  actual niri compatibility still to be tested)

Source-quality caveat: 2026-specific claims (exact versions, feature
matrix entries, license texts, plan limits, battery reports) came from
search synthesis of the pages above on 2026-12-22 and may be imprecise;
re-verify against the primary URLs before citing them in a migration
proposal. Discrepancies found are recorded as questions HQ-5, HQ-7, HQ-8.
HQ-14 was resolved from the local zmx clone (MIT license; multiple clients
per session per the README); only the concurrent-attach UX remains open.

## 10. Open questions

All questions this paper could not answer are recorded in
questions/headscale-questions.md (IDs HQ-1..HQ-19), each with the
assumption used here, why the answer matters, and what would settle it.
None block this paper; none were raised with the main agent.
