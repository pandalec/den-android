# den-android

Native Android client for [den](https://github.com/pandalec/den). Connect to a
den host over your LAN and use your workspaces, tabs, and tools from your
phone.

## What it is

den-android is a thin SSH and terminal client. The host keeps ownership of
den, dend, zmx, PTYs, editors, and desktop windows. Android is just a screen
and keyboard into that world.

This is part of my personal workflow: den manages persistent sessions on my
machines, den.nvim opens tools from Neovim, and den-android lets me reach the
same sessions from my phone. All three are the continued development of how I
work.

## What you can do

- Connect to a den host over SSH (private key or password)
- See existing workspaces and take them over
- Switch between tabs in a workspace from the tab overview, which shows a
  preview of each tab and lists the other workspaces for direct switching
- Open configured tools (lazygit, yazi, etc.) as new tabs
- Share text and image clipboard with the host
- Full terminal emulation with touch input, extra keys, and mouse support
- Reconnect automatically after app switching or lock/unlock, with a
  reconnecting notice while the session loads
- Light, dark, and system themes with customizable terminal colors and fonts

## Terminal keys

The extra keys row sits above the keyboard and is configurable in Settings.
Besides ESC, TAB, arrows, and modifiers it offers:

- SEL: start a text selection at the cursor, or clear the active selection
- Arrow keys: extend the selection while one is active
- COPY: copy the selection to the Android clipboard
- ESC: cancel the active selection
- PASTE: paste the Android clipboard into the terminal. Images are written to
  a file on the host and their path is typed as `@/tmp/den-paste-...`; press
  Enter in vibe to attach the image

With an image in the Android clipboard, ctrl-v (HeliBoard: CTRL then v) first
pushes the image to the host clipboard and then forwards the keystroke, so
vibe attaches the image directly. When the host clipboard bridge is
unavailable (no Wayland or wl-clipboard on the host, or `remote.clipboard`
off in den.toml), ctrl-v falls back to the PASTE behavior: the image is
written to a file and its `@/tmp/den-paste-...` path is typed. With no image
in the clipboard, ctrl-v passes through to the terminal unchanged.

Long-press and drag on the terminal also selects text. Connecting with a key
to a new host shows the host key fingerprint for acceptance (trust on first
use).

### HeliBoard toolbar

HeliBoard can fill its empty suggestion bar with terminal keys. This works in
any app, not just den-android.

1. HeliBoard Settings -> Toolbar -> set the mode to "Toolbar keys"
2. Enable the buttons you want. Arrows, page up/down, home/end (full left and
   right), and ctrl+arrows (word left and right) need no setup.
3. For ESC, TAB, and modifiers: Settings -> Toolbar -> "Customize toolbar key
   codes", pick a button, and enter its code. Use these negative internal
   codes; a positive number would type a character instead:

   | Key | Code |
   | --- | --- |
   | ESC | -10017 |
   | TAB | -10014 |
   | CTRL (sticky) | -1 |
   | CTRL left/right | -10044 / -10045 |
   | ALT | -3 |
   | SHIFT | -11 |
   | Insert | -10018 |
   | F1-F12 | -10028 to -10039 |

   If the number keyboard has no minus key, copy the code and paste it into
   the field.

CTRL is a sticky one-shot modifier: tap CTRL, then a letter (CTRL then c
sends ctrl+c). Tap CTRL again to turn it off. A customized button keeps its
original icon. A different code can be set for long-press.

## Requirements

- Android 12 (API 31) or newer
- A den host on your LAN running den/dend 0.10.15 or newer
- SSH access to that host (key-based or password)

den/dend 0.10.15 is the minimum because it introduced `SessionInfo.remote`.
The current compatibility test target is den/dend 0.11.0 with protocol 2.

## Local and remote session rows

Only a row with `"remote": true` is a remote-table row. A row with
`"remote": false` or an absent `remote` field is local, even when `host` is
present. `host` remains identity metadata, and `viewed_from` does not make a
local row remote.

Remote-table rows are excluded from attach candidates, workspace pickers,
reconnect validation, and tool working-directory selection. Local rows,
including local host-identity and viewed-from rows, remain eligible and use
their bare session names.

## Build

```
gradle :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`.

## Test

The GitHub Actions `build` workflow runs fresh JVM, unit, property, lint, and
assembly tasks, deliberate parser and route mutations, real-SSH tests against
den/dend 0.11.0 and the 0.10.15 minimum, and every API 37 emulator and IME
suite. The reusable lane scripts are in `scripts/ci-*.sh`; their evidence is
scanned for credential material before upload.

## License

GPL-3.0-or-later. See the den repository for the broader ecosystem.
