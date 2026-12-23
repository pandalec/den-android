# Research questions - docking an Android device onto den

- Date: 2026-12-22. Companion to research/existing-tools.md (evidence labels
  there: [den] = den origin/main, [web] = fetched URL, [snippet] = search
  snippet only, [assumption] = unverified).
- Status: open questions this research could not answer. Per the task
  instruction they are recorded here with the assumption the plan should use
  until each is answered, and why each answer matters. They do not block the
  main agent, and none of them requires asking the user mid-plan.
- ASCII only.

Format per question: Question / Why the answer matters / Assumption to plan
with / What would settle it.

## Q1. Device, Android version and keyboard

- Question: Which Android device(s) and Android version will be docked, and is
  a hardware keyboard (Bluetooth/USB) available?
- Why it matters: determines how much the soft-keyboard extra-keys row must
  carry (Esc/Ctrl/Alt/arrows), screen-size UX choices, and whether
  Termux:Float or a desktop-mode setup matters. Keyboard friction is the main
  "rough" factor of a terminal dock [existing-tools.md 2.3].
- Assumption to plan with: a current Android phone (Android 10+), soft keyboard
  primary, optional BT keyboard; the plan ships a termux.properties extra-keys
  layout either way.
- What would settle it: user answer; on-device check during phase 1.

## Q2. Is the desktop SSH-reachable from the phone today?

- Question: Over the current VPN, can the phone reach the desktop's sshd right
  now (address/hostname, port 22, auth method: key or password)?
- Why it matters: "dock over SSH now" means zero network change. If the desktop
  is not reachable, phase 1 needs a network step before any dock work, and the
  headscale question (Q11) moves earlier. den itself only needs "an address
  that reaches that machine" [den docs/research/phone-access.md].
- Assumption to plan with: yes - the user already reaches the desktop through a
  VPN, and sshd accepts pubkey auth.
- What would settle it: one ssh attempt from Termux on the device.

## Q3. Key material on the phone

- Question: May the plan generate a new, dedicated SSH keypair on the phone
  (inside Termux) and have the user append the pubkey to the desktop's
  authorized_keys, or must an existing key/agent be reused? The task forbids
  copying credentials or host keys.
- Why it matters: sets the onboarding flow and the security posture (per-device
  revocable key vs shared key), and the host-key verification approach
  (fingerprint confirmation, mirroring the pin pattern of `den host add` [den
  docs/howto.md]).
- Assumption to plan with: a new per-device keypair generated on the phone; the
  desktop host key verified by fingerprint out-of-band on first connect.
- What would settle it: user decision plus a phase-1 onboarding test.

## Q4. Typing from the phone vs the in-repo "viewer" rule

- Question: docs/research/phone-access.md [den] says "a phone is a viewer,
  never a second drawing screen. Typing into a session needs an explicit flag
  and a takeover, so the desktop stops typing first." The desired outcome here
  (same zmx session, same editor, docked) implies typing from the phone. Is
  typing in scope, and what should happen when the desktop and the phone are
  attached to the same zmx session at the same time (zmx allows multiple
  clients per session [web zmx.sh]; concurrent-input behavior is unverified)?
- Why it matters: this is the central UX and security decision of the dock, and
  it potentially conflicts with a rule already written in the den repo. The
  plan must state which rule wins and how takeover works (last attach wins,
  explicit `den claim`, read-only phone mode, ...).
- Assumption to plan with: typing is in scope (user context: same session, same
  editor); the phone attaches as a plain terminal client via ssh + `zmx attach`,
  which sits outside den's screen model, so the phone-access.md listener rules
  do not directly apply; takeover semantics still need an explicit written
  decision.
- What would settle it: user decision; a desktop test with two `zmx attach`
  clients typing into one session.

## Q5. Does the phone run any den binary at all?

- Question: Should the phone run the den CLI, or only ssh plus remote commands
  (`zmx attach`, `den attach-session`, `den list` executed on the desktop over
  ssh)? den publishes linux arm64 release tarballs (den host add fetches
  `den-v<version>-linux-<arch>.tar.gz`, aarch64 as arm64 [den docs/howto.md]),
  but whether they run under Termux/bionic is unverified.
- Why it matters: reuse vs complexity. Running no den binary on the phone keeps
  it a dumb terminal and matches "reuse existing tools before new ones";
  running den on the phone would enable local `den list`/`den capture` but adds
  an unverified binary compatibility question.
- Assumption to plan with: no den binary on the phone (option a).
- What would settle it: plan decision; if option b is ever wanted, test the
  arm64 tarball under Termux first. Also verify what `den host attach` does
  with no surface id beyond the allowed first attach [den docs/protocol.md].

## Q6. zmx on the phone

- Question: Confirm zmx never runs on Android in this design.
- Why it matters: prevents scope creep toward "install the stack on Android".
  `zmx attach` runs on the desktop over the ssh channel; zmx session sockets
  are unix sockets on the host [den crates/zmx/src/lib.rs]; no Android zmx
  build is published [web github.com/neurosnap/zmx/releases].
- Assumption to plan with: zmx stays desktop-only. The released linux-aarch64
  binary under Termux (bionic libc vs glibc) is unverified and not needed.
- What would settle it: a plan statement; no test needed unless Q5 option b.

## Q7. Clipboard scope

- Question: What must cross the phone-desktop boundary - text both ways,
  images/screenshots, files?
- Why it matters: sets the clipboard design. den's image bridge needs
  wl-clipboard + Wayland on both ends and cannot terminate on Android [den
  docs/howto.md "Copied images across machines"]. Phone-to-desktop system
  clipboard requires a Termux:API-to-wl-copy bridge; terminal paste alone only
  reaches the session. OSC 52 write is optional for small in-session copies
  (Termux truncates around 8 KB, termux/termux-app#5324 [snippet]) and is not
  a reliable read path (termux/termux-app#2373).
- Assumption to plan with: text system clipboard in both directions through
  on-demand Termux:API/wl-clipboard bridges; OSC 52 only as an optional small
  in-session convenience; images and files out of scope for phase 1.
- What would settle it: user answer plus an on-device clipboard test.

## Q8. Reconnect and roaming expectations

- Question: Which network changes must the dock survive (WiFi to mobile
  handoff, phone sleep, VPN reconnect), and is UDP allowed through the current
  VPN (mosh needs UDP 60001-61000 [web mosh.org])?
- Why it matters: reconnect behavior is a core comparison axis
  [existing-tools.md 3.5]. ssh + autossh + ControlPersist (zmx's documented SSH
  workflow [web zmx.sh]) retries TCP connections; mosh survives IP changes but
  needs UDP and provides no port forwarding.
- Assumption to plan with: autossh + ControlMaster/ControlPersist +
  ServerAliveInterval as the baseline; mosh only as a later experiment if UDP
  passes the VPN.
- What would settle it: an on-device handoff test in phase 1; a VPN config
  check.

## Q9. Notifications on the phone

- Question: Should den events (status-changed, OSC 9/777 notifications [den
  docs/protocol.md]) reach the phone as push notifications (ntfy, as the first
  row of phone-access.md suggests [den])? Self-hosted ntfy or ntfy.sh?
- Why it matters: a "polished dock" includes knowing a build finished without
  opening the terminal; it also affects battery (persistent connection vs
  push).
- Assumption to plan with: optional phase 2; if wanted, a self-hosted ntfy
  reachable over the same VPN.
- What would settle it: user decision.

## Q10. Is graphical streaming ever needed?

- Question: Are GUI applications on the desktop ever needed from the phone, or
  is terminal-only acceptable?
- Why it matters: decides whether a graphical phase exists at all and which
  option to verify. wayvnc-on-niri and Sunshine-on-niri are both unverified on
  this desktop [existing-tools.md 3.1, 3.3; snippets and assumptions]; RustDesk
  on Wayland is rough [3.4].
- Assumption to plan with: terminal-only for now; graphical deferred.
- What would settle it: user answer; if yes, an on-desktop verification of
  wayvnc (niri version, ext-image-copy-capture-v1 support, input injection,
  output rotation) before any planning.

## Q11. Headscale later: decision criteria

- Question: Who would operate a headscale server, is the desktop reachable by
  SSH only via the current VPN (CGNAT?), and is the current VPN already
  WireGuard/Tailscale?
- Why it matters: headscale is explicitly not chosen now, but the plan must not
  preclude it. den needs only "an address that reaches that machine", and
  phone-access.md says the overlay earns its keep for machines not reachable
  over ssh [den docs/research/phone-access.md]. Current state: the official
  releases page listed v0.29.8 as latest stable on 2026-12-22 [web]; recheck
  and pin the version only at migration time.
- Assumption to plan with: defer; record the criteria (desktop not ssh-reachable
  without the VPN; someone to run the control server on 443; enrolment single
  point of failure accepted).
- What would settle it: user decision after phase 1.

## Q12. Termux install source on this device

- Question: Will Termux and its add-ons be installed from F-Droid or from
  GitHub releases on this device (the Play Store Termux is deprecated
  [snippet])? All Termux apps must share one signature source [web
  termux/termux-api README].
- Why it matters: sets the onboarding steps and whether Termux:API / Widget /
  Boot can be installed at all on a given device (work profile, store policy).
- Assumption to plan with: F-Droid or GitHub, one source for all Termux apps.
- What would settle it: user/device check.

## Q13. Verification strategy without a device in this environment

- Question: No builds or tests may run in this environment and no Android
  emulator is assumed. How will the plan validate? Can the den_test harness and
  the scripts/docker/den-c.sh pattern (sshd on 127.0.0.1:2225, fake zmx and
  route sockets in scripts/e2e_remote.py [den scripts/]) emulate "a second ssh
  client" for protocol-level tests, without touching real peers and without
  copying the test keys under images/vm/ (forbidden)?
- Why it matters: sets the acceptance-test strategy - manual on-device
  checklist vs automatable protocol tests.
- Assumption to plan with: protocol-level tests reuse den_test / e2e_remote
  patterns with a fake ssh client; UX validation is a manual on-device
  checklist in phase 1.
- What would settle it: main agent decides the test strategy; device
  availability from the user.

## Q14. Android background and clipboard limits on this device

- Question: On this device and Android version, does Termux keep running when
  backgrounded (foreground-service notification), and does
  `termux-clipboard-get` work while Termux is backgrounded (Android 10+
  clipboard restrictions)?
- Why it matters: reconnect reliability and the clipboard design depend on both;
  each is unverified [assumption].
- Assumption to plan with: the design tolerates failure - reconnect loop on
  resume, explicit paste key, no dependence on background clipboard reads.
- What would settle it: on-device tests in phase 1.

## Q15. Editor scope ("same editor")

- Question: Confirm the editor stays on the desktop - the same Neovim instance
  inside the workspace's zmx session (den launcher default `nvim` [den
  docs/howto.md]; editor socket pattern in integrations/ [den]) - and that
  running a second Neovim inside Termux (Termux has a neovim package [snippet])
  is out of scope.
- Why it matters: prevents scope creep and keeps "same editor" literally true;
  a second editor instance would fork the workspace socket pattern
  [existing-tools.md 1.10].
- Assumption to plan with: editor desktop-only; the phone is viewport plus
  keyboard.
- What would settle it: user confirmation.
