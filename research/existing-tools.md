# Existing tools and building blocks - docking an Android device onto den

- Date: 2026-12-22. Every web source below was accessed on 2026-12-22.
- Status: research input for the den-android development plan. Plan only: no
  implementation, no builds, no tests run, no git state changed, no real den
  peers contacted, no credentials or host keys copied.
- den baseline: /home/panda/Git/github.com/den at origin/main
  (v0.10.8-1-geda0579). Read-only inspection via `git show origin/main:<path>`
  and `git grep origin/main`. The working tree was not modified, and its
  uncommitted edits were not read or relied on.
- Scope: what already exists (den seams, Android building blocks, graphical
  streaming options) and how the options compare on complexity, reuse,
  security, reconnect behavior and likely user experience.

Evidence labels used throughout:

- [den]        read directly from den origin/main on 2026-12-22
- [web]        fetched and read from the cited URL on 2026-12-22
- [snippet]    seen only in web-search snippets on 2026-12-22, not fetched;
               treat as unverified until the URL is opened
- [assumption] not verified anywhere; carried in
               questions/research-questions.md

## 1. den seams to reuse (origin/main)

### 1.1 Transport and trust model

- den adds nothing to ssh: no credentials, no ports [den docs/howto.md,
  "Remote hosts"]. Nothing den runs is reachable over a network; a client
  reaches den by sshing in and running the CLI there [den
  docs/research/phone-access.md].
- The daemon socket is `$XDG_RUNTIME_DIR/den.sock`, mode 0600; dend checks the
  peer uid of every connection and drops all others; 128 concurrent
  connections [den docs/protocol.md, Transport]. README security notes: root on
  the host can use the socket; `den send` passes text as a process argument
  (visible in the process list); in remote-driven mode the host's den reaches
  your screen through an `ssh -R` forwarded socket, and anything running as you
  on the host (and root) can ask your den to open a tab or workspace - it names
  sessions, never a command line, and your den builds the command from its own
  config [den README.md].

### 1.2 Socket protocol ops that matter for a phone

From the Requests table [den docs/protocol.md]:

- `list` (merged local + remote session table), `status`, `capture` (scrollback
  or visible; format `vt` or `html`), `send` (type text into a session),
  `events` (one-way stream; ring buffer of 1024 events, `since` seq, `gap`
  event on overflow; metadata only, no session output),
- `ping` (protocol range `protocol_min`..`protocol_version`, capabilities
  bitfield, arch, compositor flag) - how `den ssh` detects a den host,
- `open` with `"attach": true`, `attach-session` (`session`, `route?`,
  `client?`), `remote-argv`, `open-remote-project`, `routed`, `claim`,
- `port` (forward a host port to 127.0.0.1 here through the shared ssh
  connection), `mount` (sshfs), `clipboard` (mime + base64 data),
- `host-add` / `host-status` / `host-remove`, `ssh` (`host`, `args?`, `plain?`,
  `attach?`).
- Error codes carry exit codes: `unreachable-host` exit 2, `ambiguous` exit 3
  (lists matches), `taken-over` exit 1, `not-found` exit 1 [den
  docs/protocol.md].

### 1.3 zmx: where the sessions live

- Every den session is a zmx session; zmx keeps the PTYs and den polls zmx
  [den README.md, Concepts].
- den's zmx crate [den crates/zmx/src/lib.rs]: socket dir is `$ZMX_DIR` or
  `$XDG_RUNTIME_DIR/zmx`; one unix socket per session at `<dir>/<session>`;
  8-byte frame header `[tag, version=1, 0,0,0,0, payload-len u32 LE]`; tags
  OUTPUT=1, INFO=6, TAIL=23; session names are validated to a single path
  component. `scripts/e2e_remote.py` shows dend tailing a session socket with
  tag 0x17 (23 = TAIL) frames [den].
- Upstream zmx (github.com/neurosnap/zmx) latest release v1.0.2 publishes
  `zmx-1.0.2-linux-aarch64.tar.gz`, `linux-x86_64`, `macos-aarch64`,
  `macos-x86_64` plus `.sha256` files [web: releases page fetched]. den pins
  the zmx release checksum per version+arch in
  `~/.cache/den/zmx/<version>/<arch>.sha256`, and `scripts/docker/den-c.sh`
  downloads `zmx-1.0.2-linux-$(uname -m).tar.gz` [den docs/howto.md,
  scripts/docker/den-c.sh].

### 1.4 Attach flow: a terminal client can host a session itself (key seam)

[den docs/protocol.md, "The attach object"; den crates/cli/src/attach.rs]

- `open` with `"attach": true` means "the client is a terminal and hosts the
  session itself". dend does not start a screen; it returns
  `{"session", "existing", "attach": {"session", "dir", "labels", "argv",
  "title"(deprecated), "env"?}}`.
- The client then runs `zmx attach [--labels <labels>] <session> den gate --
  <argv>` in `dir`, in its own terminal. `crates/cli/src/attach.rs`
  (`run_attach`) does exactly this: resolves zmx on PATH or `~/.local/bin`,
  execs `zmx attach`, applies `attach.env` (so the session learns `DEN_SESSION`
  and friends), and removes `ZMX_SESSION` and `DEN_ROUTE` from the environment.
- `attach-session` always sends the env array. A first attach without a surface
  id remains allowed; a second request with no surface id is refused rather
  than duplicated [den docs/protocol.md, Remote-driven mode].
- Missing-name behavior is target-shaped: a plain workspace name is refused
  with `no-session`, while tab-shaped, `ssh-*` and `ssh-newworkspace-*` targets
  can be created (`crates/daemon/src/server/remote_driven.rs:616-619` and the
  following match). The dock's existence pre-check is therefore still required.
  The protocol.md error table's claim that `no-session` is only reserved is
  stale relative to that code path.
- Consequence: a terminal that is not a den "screen" (no niri, no Ghostty) can
  still host a session through this designed seam. This is the reuse point for
  a phone terminal.

### 1.5 Remote-driven mode (`den ssh <host>`)

[den docs/protocol.md "Remote-driven mode"; den docs/howto.md "Use a den host
from here"]

- `den ssh <host>` asks the host `ping`; if protocol ranges overlap it returns
  `"mode": "den"` plus the workspace list; the client picks and sends
  `open-remote-project`; the CLI runs `den host attach <host> <session>` in the
  terminal, which asks `remote-argv` for the env-wrapped ssh argv on every
  (re)connect, registers its screen (`GHOSTTY_SURFACE_ID`) and pid, and
  reconnects after a dropped link (ssh exit 255; never for a link that never
  connected once).
- The tab's ssh runs `den attach-session <name>` on the host; only the name
  crosses - the host's own dend builds the command from its own config. `ssh -R`
  forwards a fresh socket `<host runtime dir>/den-client-<nonce>.sock` to the
  client machine's per-host client socket
  (`$XDG_RUNTIME_DIR/client-<hash of host>.sock`) and sets `DEN_ROUTE`;
  `DEN_CLIENT` names the screen in listings; `viewed_from` makes `den list`
  print `on <client>`.
- Taking a workspace back on the host ends the client's `zmx attach` processes;
  later reconnects get `taken-over` (exit 1) until the client opens the
  workspace afresh (`claim`).
- Reconnect behavior in the user-facing words [den docs/howto.md]: "If the
  connection drops, each tab shows 'reconnecting' and retries. A link that
  never connected (wrong key, changed host key) is not retried."
- Caveat for a phone: this mode registers a Ghostty surface id, so it is shaped
  for a den desktop driving a den host, not for an Android terminal. The simpler
  path for a phone is 1.4 (`zmx attach` / `den attach-session` over plain ssh).
  [assumption: what `den host attach` does without any surface id beyond the
  allowed first attach - verify before relying on it from Termux; Q5]

### 1.6 Host provisioning (`den host add`)

[den docs/howto.md, "Remote hosts"]

1. Resolves the host the way ssh will (`ssh -G`) and scans its host keys.
2. Shows fingerprints and asks you to confirm one (non-interactive:
   `--fingerprint SHA256:...`), then pins it in `known_hosts`.
3. Turns `loginctl enable-linger` on so the user manager (and dend) survives
   logout.
4. Installs zmx: the host downloads the upstream release matching your
   `zmx version` for its architecture and checks the release checksum (den
   remembers it and checks later hosts against the same bytes); without egress
   den copies the local binary if the architecture matches; `--zmx PATH`
   copies a given binary. Also pushes the `xterm-ghostty` terminfo entry.
5. Installs `den`/`dend` from den's own release tarball
   (`den-v<version>-linux-<arch>.tar.gz`, x86_64 as amd64, aarch64 as arm64),
   checked against `checksums.txt` first and a remembered hash after; installs
   `~/.config/systemd/user/den.service` (`Restart=on-failure`) and starts it on
   hosts without a compositor.
- A registered host needs only zmx + terminfo for `den open host:path`,
  `den focus host/session`, `den list --host` (they run zmx on the host over
  ssh); den does not install itself there unless you want remote-driven mode.
- Daemon-side ssh uses `BatchMode=yes`; a host that needs a password prompt
  shows up as unreachable instead of hanging.

### 1.7 Port forwards and mount mode

[den docs/howto.md, "Port forwards" and "Mount mode"]

- `[port.<name>]` with `host` + `remote` forwards `host:port` to 127.0.0.1 on
  this machine through the ssh connection den already keeps; sessions get
  `DEN_PORT_<NAME>=127.0.0.1:<port>`; the forward is created with the first
  session, re-created when the ssh connection drops, released when the last
  session ends; only 127.0.0.1 is ever bound. `den port host:port` is the
  one-off form: prints the local endpoint, dies with the connection's idle
  timeout.
- Mount mode uses sshfs; the host needs only an ssh account and the sftp
  subsystem; unregistered hosts are read-only by policy, registered hosts
  default to ssh mode.
- Seam for graphical options: a VNC server bound to 127.0.0.1 on the desktop
  can be reached from the phone through `den port` / `ssh -L` without opening
  any new listener.

### 1.8 Clipboard bridge and its limits

[den docs/howto.md, "Copied images across machines"]

- ssh has no clipboard channel. den bridges copied images between machines only
  while a remote-driven tab is open: both machines need `wl-clipboard` and a
  Wayland session; only `image/*`, only up to 16 MiB, never sent back where it
  came from; off by default (`[remote] clipboard = true`); mirrors on copy, not
  on connect; text already travels with the terminal's own selection.
- Consequence: this bridge cannot terminate on Android (no Wayland, no
  wl-clipboard), so phone clipboard must be solved at the terminal layer
  (section 2.4). [den + assumption]

### 1.9 Config and environment seams

[den docs/howto.md "den.toml reference"; den docs/vocabulary.md]

- `[screen] backend`: `auto` (default), `niri`, `none`; read once at daemon
  startup. `[terminal] backend`: `ghostty` is the only implementation; a
  terminal must be able to open a tab in an existing screen.
- `[launcher] command` (default `nvim`), `[[workspace.autostart]]` entries with
  `{runtime}`/`{hash}` placeholders, `[tab_title] mode`, `[remote] clipboard`
  (false), `[port.*]`, `[host] mode` (`auto`/`ssh`/`mount`).
- Session environment: `DEN_SESSION`, `DEN_KIND`, `DEN_WORKSPACE` (legacy
  `DEN_PROJECT` still read as fallback), `DEN_LAUNCH` (per-launch marker
  binding a launch to its screen).
- A daemon on backend `none` is a session host: it never draws, serves
  `attach-session` / `remote-argv` / listings to screens that ask, and `den
  list` there shows SCREEN `no` with `window_alive` absent.
- Minor: the home-directory scan for workspaces skips `.android` among other
  excludes [den crates/daemon/src/server/support.rs].

### 1.10 Integrations pattern (editor socket)

[den integrations/README.md; den integrations/nvim/nvim-open]

- den exports `DEN_WORKSPACE` / `DEN_SESSION` / `DEN_KIND` into every tool it
  starts. The editor listens on a socket derived from the workspace hash via an
  autostart entry: `nvim --listen {runtime}/nvim/{hash}.sock`.
- Tools call `nvim-open`, which resolves `$NVIM` first, then
  `$XDG_RUNTIME_DIR/nvim/<hash>.sock`, and calls `require("den").edit(...)`
  through `nvim --server <sock> --remote-expr` (needs the separately published
  den.nvim plugin). The pattern keeps working when dend is down.
- Consequence: the editor integration is env + socket based, independent of
  which terminal displays the session. Attaching the same zmx session from a
  phone keeps the same Neovim instance and the same socket serving yazi /
  lazygit / scooter tabs. [den]

### 1.11 Test seams (scripts/)

[den scripts/]

- `scripts/den_test/run.py` + `policy.py` implement the DEN-STD case plan
  (ENV/SES/PRJ/TOOL/STA/EVT/CFG/... cases; `policy.py` marks which cases run
  headless) - a harness pattern reusable for acceptance tests.
- `scripts/e2e_remote.py` drives a fake zmx session socket (8-byte header
  frames, tag 0x17 TAIL) and a fake route socket over unix sockets, and asks
  dend over its socket - it shows how to test remote attach with no real peers.
- `scripts/docker/den-c.sh` builds a container with sshd published on
  127.0.0.1:2225 and test keys under `images/vm/` (those key files must not be
  copied anywhere - task constraint) and downloads the zmx v1.0.2 release
  tarball.
- Consequence: a "phone" can be emulated in tests as just another ssh client;
  no Android emulator is needed for protocol-level tests. [den + assumption:
  Q13]

### 1.12 The in-repo phone research note

[den docs/research/phone-access.md, written 2026-12-17, tracked in issue #34;
also referenced by docs/research/agent-substrate.md:80]

- Question there: see a workspace from a phone without first building a VPN
  into the network den runs on.
- Options table: (1) ssh app plus `den capture`, `zmx attach`, ntfy for
  notifications - no code, reaches a phone on mobile data only if the machine
  is reachable, no risk for den; (2) `den serve`: read-only HTTP (list,
  capture, events) on an overlay address, device tokens, PWA - medium code, a
  new listener in dend; (3) a den-built tunnel/relay/rendezvous - large,
  rejected (conflicts with "invents no crypto, opens no ports"); (4) an
  external overlay, optionally plus `den serve`.
- Recorded decision: "measure the first row for a week before writing any
  listener."
- Rules if a listener ever exists: bind a named interface, never `0.0.0.0`;
  read-only endpoints first (list, capture of one session, the event stream);
  transport identity is the overlay's, authorization is den's (a device token
  from `den serve --pair`, scoped per workspace or host, revocable); "a phone
  is a viewer, never a second drawing screen. Typing into a session needs an
  explicit flag and a takeover, so the desktop stops typing first"; no
  overlay-specific API (Netbird, Nebula or plain ssh through a WireGuard hub
  must work the same way).
- Non-goals: den runs no control plane, no relay, no rendezvous and no TLS
  termination; if a user has no overlay, den says so in one line and names
  three that work.
- Open questions listed there: what a viewer shows when the daemon is
  unreachable (timestamp + explicit "unreachable" state); whether a token names
  one workspace or all; which parts of the phone keyboard and scrollback a
  captured screen cannot replace.
- Tension to record: the desired outcome here (same zmx session, same editor,
  typing from the phone) collides with the note's "viewer, never a second
  drawing screen" rule. That rule was written for a future HTTP listener, not
  for ssh + `zmx attach`; whether typing from the phone is in scope and how
  takeover behaves is Q4 in questions/research-questions.md.

## 2. Android building blocks (as of 2026-12-22)

### 2.1 Termux

- Termux (package `com.termux`) is the standard open-source terminal emulator
  with a Linux package environment for Android. Install from F-Droid
  (https://f-droid.org/packages/com.termux/) or GitHub releases
  (https://github.com/termux/termux-app/releases). The Google Play listing is
  deprecated/unmaintained and the project directs users to F-Droid or GitHub
  [snippet: project docs and community sources; the Play deprecation is
  widely reported but was not re-fetched from the Play listing itself].
  Latest GitHub release seen: v0.118.3, with APK variants for Android 5/6 and
  Android 7+ [snippet].
- All Termux apps and add-ons must come from the same installation source:
  signature keys differ between F-Droid/GitHub/Play builds, and add-ons must be
  signed with the same key as the main app [web: termux/termux-api README,
  fetched].
- Packages relevant here exist in the official repository
  (https://packages.termux.dev/): `openssh` (client and sshd), `autossh`,
  `mosh`, `tmux`, `neovim`, `termux-api` [snippet: package registry and
  termux-packages repo]. `fzf` presence assumed, verify [assumption].
- Termux can also run an sshd (the openssh package includes it) - relevant only
  if the phone ever becomes a host; not needed for docking [web/snippet].

### 2.2 SSH clients on Android

- Termux `openssh`: a full OpenSSH client - keys, `~/.ssh/config`,
  ControlMaster/ControlPersist, ProxyJump, `-L`/`-R` forwards, BatchMode. Most
  flexible option and the one the zmx SSH workflow (2.7) assumes [web:
  packages.termux.dev snippet; OpenSSH features are standard].
- ConnectBot (`org.connectbot`): open-source SSH client on F-Droid
  (https://f-droid.org/packages/org.connectbot/) and Google Play; pubkey auth,
  saved host profiles, port forwarding, terminal customization, Mosh support,
  post-quantum hybrid key exchange [snippet: connectbot.org,
  github.com/connectbot/connectbot].
- Proprietary clients (Termius, JuiceSSH) exist but were not researched in
  depth; out of scope for an open-tools plan [assumption].

### 2.3 Keyboard input

- Soft keyboards lack Ctrl/Esc/Alt/arrows. Termux mitigations [snippet:
  https://wiki.termux.com/wiki/Touch_Keyboard - direct fetch of the wiki was
  blocked by bot protection on 2026-12-22]:
  - Volume Down acts as the Ctrl modifier (Volume Down + L sends Ctrl+L).
  - Volume Up shortcuts toggle the extra-keys row (Volume Up + Q show,
    Volume Up + K hide).
  - The extra-keys row is configured in `~/.termux/termux.properties`, e.g.
    `extra-keys = [['ESC','TAB','CTRL','ALT','UP','DOWN','LEFT','RIGHT']]`,
    reloaded with `termux-reload-settings`.
  - Hardware (Bluetooth/USB) keyboards are supported and send real
    Esc/Ctrl/Alt/arrows.
- Implication: a polished dock ships a `termux.properties` extra-keys layout
  (config, not code) and may recommend a BT keyboard [assumption: exact layout
  is a UX decision - Q1].

### 2.4 Clipboard

- Termux:API add-on (package `com.termux.api`, GPLv3, latest v0.54.1 per its
  README [web: github.com/termux/termux-api README fetched]) plus the
  `termux-api` package exposes Android APIs to the shell: `termux-clipboard-get`,
  `termux-clipboard-set` (text via args or stdin), `termux-notification`,
  `termux-share` and others [web for the app; command list from wiki snippets:
  https://wiki.termux.com/wiki/Termux:API - fetch blocked]. The add-on must be
  installed from the same source as Termux [web].
- OSC 52: Termux supports OSC 52 write (a remote application copies text to the
  Android clipboard) but truncates payloads at roughly 8 KB (open feature
  request termux/termux-app#5324) and does not support OSC 52 read (pasting
  from the clipboard via OSC 52 does not work; termux/termux-app#2373)
  [snippet: GitHub issues].
- Practical shape [assumption assembled from the above]: system clipboard uses
  on-demand Termux:API/wl-clipboard bridges in both directions:
  `termux-clipboard-get` to desktop `wl-copy`, and desktop `wl-paste` to
  `termux-clipboard-set`, using the desktop's Wayland session environment.
  Terminal paste reaches only the remote session, not the desktop system
  clipboard. OSC 52 write is optional for small desktop-session-to-Android
  copies; it is not the system-clipboard gate and no OSC 52 read is needed.
- den's own image clipboard bridge (1.8) cannot terminate on Android [den +
  assumption].
- Android 10+ restricts clipboard reads to the foreground app / IME; whether
  `termux-clipboard-get` works while Termux is backgrounded is unverified on
  this device [assumption - Q14].

### 2.5 Reconnect behavior

- SSH level: `autossh` (Termux package [snippet]) reconnects on drop;
  ControlMaster/ControlPersist multiplexes connections and keeps the master
  alive after the last session closes; ServerAliveInterval/ServerAliveCountMax
  detect dead peers (standard OpenSSH). zmx's own documented SSH workflow uses
  exactly ControlMaster + autossh (2.7) [web: zmx.sh fetched].
- mosh (https://mosh.org/): UDP-based, survives IP changes (WiFi to mobile
  roaming) and intermittent connectivity, with intelligent local echo;
  limitations: no port forwarding, needs UDP ports 60001-61000 open, no
  scrollback of its own [web/snippet: mosh.org and repo]. Available as a Termux
  package [snippet]; ConnectBot also speaks mosh [snippet]. Whether UDP passes
  through the user's current VPN is unknown [assumption - Q8].
- Android process life: Termux keeps running while its foreground-service
  notification is shown, but Android may still kill backgrounded apps under
  memory pressure; behavior on the user's device is unverified [assumption -
  Q14]. The zmx session on the desktop survives regardless - that is zmx's
  purpose [web: zmx.sh].

### 2.6 One-tap dock UX pieces

- Termux:Widget (https://github.com/termux/termux-widget): home-screen widget
  buttons that run scripts from `~/.shortcuts/` - a one-tap "dock" icon can run
  the attach command [snippet].
- Termux:Boot (https://github.com/termux/termux-boot): runs scripts from
  `~/.termux/boot/` at device boot (e.g. start autossh) [snippet].
- Termux:Float (https://github.com/termux/termux-float): floating terminal
  window over other apps [snippet].
- All are add-on apps that must share Termux's install source/signature [web:
  termux-api README pattern].

### 2.7 zmx availability, and whether zmx and the editor can stay on the desktop

- zmx (https://github.com/neurosnap/zmx) is a session attach/detach tool for
  the terminal: persist shell sessions, native terminal scrollback restored on
  re-attach via libghostty-vt, multiple clients can attach to the same session,
  and it deliberately provides no windows/tabs/splits of its own [web: zmx.sh
  and README fetched].
- Commands seen on zmx.sh [web]: `zmx attach <session>` (create or attach),
  detach via `zmx detach` or `ctrl+\`, `zmx run <session> -d <cmd>` (send without
  attaching), `zmx wait`, `zmx history`, `zmx tail`. Install: `brew install
  neurosnap/tap/zmx`, `mise use zmx`, `nix run nixpkgs#zmx`; "Available on Linux
  and macOS" [web: zmx.sh]. Latest release v1.0.2 with linux-aarch64,
  linux-x86_64, macos-aarch64, macos-x86_64 tarballs plus sha256 files [web:
  releases page fetched]. den pins zmx v1.0.2 [den scripts/docker/den-c.sh].
- Documented SSH workflow [web: zmx.sh, fetched]: in `~/.ssh/config`,
  `Host d.*` with `RemoteCommand zmx attach %k`, `RequestTTY yes`,
  `ControlPath ~/.ssh/cm-%r@%h:%p`, `ControlMaster auto`, `ControlPersist 10m`;
  then "open a native terminal window per remote session with `ssh d.term` or
  `autossh`". Upstream zmx already documents exactly the thin-terminal-over-SSH
  pattern this plan wants.
- Does zmx run on Android? No Android build is published; the linux-aarch64
  tarball targets glibc Linux while Termux uses Android's bionic libc, so
  running the released binary under Termux is unlikely without a static/musl
  build [assumption, unverified]. It does not matter for the recommended
  design: `zmx attach` runs ON THE DESKTOP over the ssh channel (zmx session
  sockets are unix sockets on the host [den crates/zmx/src/lib.rs]); the phone
  needs only a terminal and an ssh client. zmx and Neovim stay on the desktop;
  the phone is a viewport and keyboard onto the same session [Q5, Q6].
- Same editor: den's launcher default is `nvim` running inside the workspace's
  zmx session on the desktop [den docs/howto.md "Pick the editor"], and the
  editor-socket pattern (1.10) is env + socket based, so the same Neovim
  instance keeps serving the workspace's tabs no matter which terminal displays
  the session [den]. Running a second Neovim inside Termux (Termux has a neovim
  package [snippet]) would be a different instance and is out of scope [Q15].

## 3. Graphical desktop streaming options (comparison)

### 3.1 wayvnc on the niri desktop

- wayvnc (https://github.com/any1/wayvnc) is a VNC server for Wayland: it
  attaches to a running Wayland session, creates virtual input devices and
  exposes the display over RFB; it can also run headless [web: README fetched
  from raw.githubusercontent.com/any1/wayvnc/master/README.md]. The README still
  describes it as "a VNC server for wlroots-based Wayland compositors (Gnome,
  KDE and Weston are not supported)" [web].
- Since v0.9.0 wayvnc captures via ext-image-copy-capture-v1 (release notes for
  v0.9.0 / v0.10.0 [snippet]), with wlr-screencopy as fallback. The niri wiki
  (Screencasting, edited 2026-11-15 [web: fetched]) states that niri's primary
  screencast interface is portals + pipewire (needs a D-Bus session, pipewire,
  `xdg-desktop-portal-gnome`, and niri running as a session) and that "tools
  that rely on the `ext-image-copy-capture` protocol, or the older
  `wlr-screencopy`, both of which niri also supports" work; niri PR #4554
  implemented ext-image-copy-capture for outputs and cursors and was tested
  with wayvnc, grim, wl-mirror and wl-screenrec [snippet].
- User reports of wayvnc on niri are mixed: capture works in some setups, with
  issues around rotated outputs (any1/wayvnc#469 [snippet]) and at least one
  report of input actions being refused on niri (trycua/cua#3735, another
  project's tracker [snippet]). Conclusion: wayvnc-on-niri is plausible but not
  confirmed by wayvnc's own documentation; it must be verified on the actual
  desktop (niri version, output rotation, input injection) before being planned
  [assumption - Q10].
- Auth and transport options in the wayvnc README [web]: `enable_auth` with
  username/password (PAM), TLS via neatvnc, RSA-AES (`rsa_private_key_file`,
  TOFU like ssh), DES auth added 2026-04; `address=` can bind 127.0.0.1.
  Binding to localhost and reaching it through an ssh forward (`den port` /
  `ssh -L`, section 1.7) avoids any new listener [den seam + assumption].
- Headless mode exists, but the FAQ recipe is sway-specific
  (`WLR_BACKENDS=headless`) [web: FAQ.md fetched] and does not apply to an
  already-running niri session.

### 3.2 VNC clients on Android

- bVNC (https://github.com/iiordanov/remote-desktop-clients [web: README
  fetched]): open-source VNC client for Android; free version on Google Play
  (`com.iiordanov.freebVNC`) and on IzzyOnDroid (an F-Droid-compatible repo)
  [web]; the same repo also contains aRDP (RDP), aSPICE (SPICE) and Opaque
  (oVirt/RHEV/Proxmox). Feature set per project docs [snippet]: SSH tunneling
  (VNC over an ssh connection), AnonTLS, VeNCrypt with x509 certificates,
  multi-touch, dynamic resolution. SSH tunneling matches the "ride the existing
  SSH transport" requirement.
- RealVNC Viewer (proprietary) is the other common choice [snippet: vnc.com];
  not open, out of scope for an open-tools plan. aVNC is the older predecessor
  line; bVNC is the maintained one [assumption].

### 3.3 Sunshine + Moonlight

- Sunshine (https://github.com/LizardByte/Sunshine, docs at
  https://docs.lizardbyte.dev/projects/sunshine/) is a self-hosted low-latency
  stream host. Linux capture methods per its docs [snippet]: KMS/DRM, X11,
  NVFBC, wlroots (wlr-screencopy + dmabuf), and XDG desktop portal (with
  on-screen approval and a saved restore token). niri-related work is in
  flight: damage-based wlr capture PRs (#5748, #5883), a frame-pacing issue
  delivering about 2/3 of the requested frame rate (#5751), an Intel stride
  mismatch (#5571), an AMD dmabuf regression (#5671), and a niri virtual-output
  PR (niri-wm/niri#3800) [snippet]. Conclusion: Sunshine on niri is actively
  worked on but not settled; verify before planning [assumption - Q10].
- Moonlight Android (https://github.com/moonlight-stream/moonlight-android) is
  the open-source (GPLv3) client, on Google Play; an F-Droid listing exists
  under the legacy package `com.limelight` [snippet - verify before relying on
  it].
- Security shape: Sunshine opens several TCP/UDP ports plus a web UI on the
  desktop and pairs clients with a PIN [assumption: exact ports per Sunshine
  docs - verify]. That is a new listener on the desktop, which den's
  phone-access.md rules treat as opt-in and read-only-first [den].

### 3.4 RustDesk

- RustDesk (https://github.com/rustdesk/rustdesk) is open source with an
  Android client (https://rustdesk.com/docs/en/client/android/ [snippet]). On a
  Linux Wayland host it is experimental: capture goes through pipewire /
  xdg-desktop-portal (black screen at a login screen or without an active user
  session), input via uinput or the RemoteDesktop portal, with reported
  keyboard-layout (scancode vs keysym) problems from Android clients
  (rustdesk/rustdesk discussion #15812) [snippet]. Roughest fit for a niri
  desktop today [assumption based on snippets - Q10].

### 3.5 Comparison table

| axis | thin terminal (Termux + ssh + zmx attach) | wayvnc + bVNC over ssh forward | Sunshine + Moonlight | RustDesk |
| --- | --- | --- | --- | --- |
| new code | dock script + termux.properties only | wayvnc config on desktop; no phone code | Sunshine install/config on desktop | RustDesk install on both sides |
| new daemons/listeners on desktop | none (sshd already there) | none if bound to 127.0.0.1 and reached via ssh -L / den port | yes: several ports plus web UI | yes: RustDesk service, relay or direct ports |
| reuses den seams | zmx attach / den attach-session (1.3, 1.4); den list/capture/send/events for tooling (1.2) | den port forward (1.7) | none directly | none directly |
| reuses zmx/editor identity | yes: same session, same Neovim, same sockets (1.3, 1.10) | no: streams pixels of the whole screen | no | no |
| security | existing ssh trust model; host-key pinning pattern exists in den host add (1.6) | VNC auth (TLS/VeNCrypt/RSA-AES) plus ssh tunnel; wayvnc-on-niri unverified (3.1) | PIN pairing plus new listeners; captures everything on screen | new service; Wayland capture/input rough (3.4) |
| reconnect | ssh drop -> autossh/ControlMaster retry; zmx session survives; mosh optional for roaming (2.5) | VNC session drops with the tunnel; reconnect is a new connection | stream drops; Moonlight reconnects to Sunshine | connection drops; RustDesk reconnects |
| UX on a phone | terminal UI; special-key friction mitigated by extra keys (2.3); text only, low bandwidth and battery | full desktop pixels; tiny text on a phone screen; touch-as-mouse friction | low-latency video; designed for games/gamepads, not terminals | full desktop; rough on Wayland |
| fits "same zmx session, same editor" | yes, literally | only if the desktop screen already shows that session | only if the desktop screen shows it | only if the desktop screen shows it |

Reading: the thin terminal path is the only option that reuses the
session/editor identity den and zmx already provide, adds no listener, and
keeps the existing ssh trust model. Graphical options trade that away for pixel
streaming and are worth it only if GUI apps must be used from the phone (Q10).

## 4. Headscale (deferred; not chosen)

- den's own note [den docs/research/phone-access.md, headscale checked
  2026-12-17]: headscale (github.com/juanfont/headscale) is a self-hosted
  implementation of the Tailscale control server, BSD-3, one Go binary, sqlite
  by default. It is a control plane only: the data plane is the official
  Tailscale clients (WireGuard) with DERP relays for symmetric NAT. The official
  mobile apps accept a custom coordination server (Android: account icon, Log
  in, options menu, "Use custom coordination server"); a running headscale
  serves the instructions itself at `/apple` and `/android`. Implemented:
  MagicDNS, subnet routes, exit nodes. Not implemented: Taildrop, Funnel,
  Tailscale SSH. Costs: one more host to run, it listens on 443, and it is a
  single point of failure for new enrolments (established tunnels usually
  survive an outage; key refreshes do not). "What this means for den: nothing
  in the code changes... den only needs 'an address that reaches that machine'.
  The overlay earns its keep for the machine that is not reachable over ssh -
  typically the laptop behind CGNAT... A machine with a public ssh endpoint
  needs no overlay at all."
- Current state [web, fetched 2026-12-22]: https://headscale.net/stable/
  describes headscale as "an open source, self-hosted implementation of the
  Tailscale control server", maintained by Kristoffer Dalby and Juan Font; the
  official releases page listed v0.29.8 as the latest stable release on
  2026-12-22 (https://github.com/juanfont/headscale/releases). Pin and recheck
  the version at migration time rather than making phase 1 depend on it.
  Android enrollment is
  documented in the repo at docs/usage/connect/android.md and at
  http://headscale.net/0.29.4/usage/connect/android/ [snippet for those two
  docs pages].
- Position for the plan: do not choose headscale now (task instruction). SSH
  over the user's current VPN already reaches the desktop (user context);
  headscale remains a later option whose decision criteria are recorded in Q11.
  Any design must keep working over "plain ssh through a WireGuard hub" per
  phone-access.md's no-overlay-specific-API rule [den].

## 5. What this means for the plan (reuse-first sketch)

1. Phase 0 (measure, per the decision recorded in phone-access.md [den]): use
   an ssh app plus `den capture` / `zmx attach` from the phone for a week; log
   what feels rough. No listener, no new code.
2. Phase 1 (thin terminal dock): Termux (F-Droid or GitHub; one source for all
   Termux apps) + openssh + autossh; a small dock script on the phone that
   lists and verifies the exact session (via `den list` or `zmx ls` executed on
   the desktop over ssh) before running `ssh -t desktop den attach-session
   <session>` or the visible raw `ssh -t desktop zmx attach <session>` fallback;
   Termux:Widget one-tap icon; a shipped termux.properties extra-keys layout;
   system clipboard via on-demand Termux:API/wl-clipboard bridges in both
   directions, with OSC 52 optional for small in-session copies; reconnect via
   autossh + ControlPersist (zmx's documented SSH workflow, 2.7). zmx, dend,
   Neovim, niri/Ghostty all stay on the desktop. No new daemon, no new
   protocol, no Android app.
3. Phase 2 (polish, optional): ntfy notifications from den events
   (phone-access.md row 1 [den]); a mosh experiment if UDP passes the VPN
   (2.5); Termux:Boot autostart.
4. Phase 3 (only if Q10 says GUI apps are needed): verify wayvnc on the actual
   niri desktop first (3.1); bind wayvnc to 127.0.0.1 and reach it through
   `den port` / ssh -L (1.7) with bVNC's SSH tunnel (3.2). Re-check
   Sunshine/Moonlight and RustDesk niri/Wayland rough edges (3.3, 3.4) before
   considering them.
5. Headscale: deferred decision (section 4, Q11); nothing in phases 1-3 may
   depend on it.

Open questions that could change this sketch are in
questions/research-questions.md (Q1-Q15).

## 6. Sources (all accessed 2026-12-22)

den origin/main (read via `git show` / `git grep` at
/home/panda/Git/github.com/den, origin/main = v0.10.8-1-geda0579):

- README.md; docs/howto.md; docs/protocol.md; docs/vocabulary.md
- docs/research/phone-access.md; docs/research/agent-substrate.md
- integrations/README.md; integrations/nvim/nvim-open
- scripts/e2e_remote.py; scripts/den_test/run.py; scripts/den_test/policy.py;
  scripts/docker/den-c.sh
- crates/zmx/src/lib.rs; crates/cli/src/attach.rs;
  crates/daemon/src/server/support.rs

Web (label in text: [web] = fetched, [snippet] = search snippet only):

- Termux: https://github.com/termux/termux-app ;
  https://github.com/termux/termux-app/releases ;
  https://f-droid.org/packages/com.termux/ ; https://packages.termux.dev/
- Termux:API: https://github.com/termux/termux-api (README fetched, v0.54.1) ;
  https://f-droid.org/packages/com.termux.api/ ;
  https://wiki.termux.com/wiki/Termux:API (snippet; direct fetch blocked) ;
  https://wiki.termux.com/wiki/Termux-clipboard-get ;
  https://wiki.termux.com/wiki/Termux-clipboard-set (snippets)
- Termux keyboard: https://wiki.termux.com/wiki/Touch_Keyboard (snippet;
  direct fetch blocked)
- Termux add-ons: https://github.com/termux/termux-boot ;
  https://github.com/termux/termux-widget ;
  https://github.com/termux/termux-float (snippets)
- OSC 52 in Termux: https://github.com/termux/termux-app/issues/2373 ;
  https://github.com/termux/termux-app/issues/5324 (snippets)
- Neovim OSC 52: https://github.com/ojroques/nvim-osc52 (snippet; Neovim 0.10
  native osc52 provider per release-note snippets)
- ConnectBot: https://github.com/connectbot/connectbot ; https://connectbot.org/ ;
  https://f-droid.org/packages/org.connectbot/ (snippets)
- mosh: https://mosh.org/ ; https://github.com/mobile-shell/mosh (snippets)
- zmx: https://github.com/neurosnap/zmx ;
  https://github.com/neurosnap/zmx/releases (v1.0.2 assets fetched) ;
  https://zmx.sh (fetched)
- wayvnc: https://github.com/any1/wayvnc ;
  https://raw.githubusercontent.com/any1/wayvnc/master/README.md (fetched) ;
  https://raw.githubusercontent.com/any1/wayvnc/master/FAQ.md (fetched) ;
  https://github.com/any1/wayvnc/releases/tag/v0.9.0 ;
  https://github.com/any1/wayvnc/releases/tag/v0.10.0 (snippets) ;
  https://github.com/any1/wayvnc/issues/469 (snippet)
- niri: https://github.com/niri-wm/niri/wiki/Screencasting (fetched, edited
  2026-11-15) ; https://github.com/niri-wm/niri/pull/4554 (snippet) ;
  https://github.com/niri-wm/niri/pull/3800 (snippet)
- bVNC: https://github.com/iiordanov/remote-desktop-clients (README fetched) ;
  https://apt.izzysoft.de/fdroid/index/apk/com.iiordanov.freebVNC (snippet) ;
  https://play.google.com/store/apps/details?id=com.iiordanov.freebVNC
  (snippet)
- Sunshine: https://github.com/LizardByte/Sunshine ;
  https://docs.lizardbyte.dev/projects/sunshine/master/md_docs_2configuration.html
  (snippets) ; LizardByte/Sunshine PRs/issues #5748, #5883, #5751, #5571,
  #5671 (snippets)
- Moonlight: https://github.com/moonlight-stream/moonlight-android (snippet) ;
  https://f-droid.org/packages/com.limelight/ (snippet)
- RustDesk: https://github.com/rustdesk/rustdesk ;
  https://rustdesk.com/docs/en/client/android/ ;
  https://github.com/rustdesk/rustdesk/discussions/15812 (snippets)
- headscale: https://headscale.net/stable/ (fetched) ;
  https://github.com/juanfont/headscale ;
  https://github.com/juanfont/headscale/releases (v0.29.8 latest stable when
  checked 2026-12-22) ;
  https://github.com/juanfont/headscale/blob/main/docs/usage/connect/android.md
  (snippet) ; http://headscale.net/0.29.4/usage/connect/android/ (snippet)
