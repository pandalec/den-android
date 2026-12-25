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
- Switch between tabs in a workspace
- Open configured tools (lazygit, yazi, etc.) as new tabs
- Share text and image clipboard with the host
- Full terminal emulation with touch input, extra keys, and mouse support
- Reconnect automatically after app switching or lock/unlock
- Light, dark, and system themes with customizable terminal colors and fonts

## Requirements

- Android 8.0 or newer
- A den host on your LAN running den/dend 0.10.12 or newer
- SSH access to that host (key-based or password)

## Build

```
gradle :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`.

## License

GPL-3.0-or-later. See the den repository for the broader ecosystem.
