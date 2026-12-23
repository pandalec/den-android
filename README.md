# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: architecture and acceptance contract are being finalized.
The app scaffold and ten pure core tests exist. No APK, Android SDK installation,
den change, zmx change, or device test has completed.

Read [FIRST-RELEASE.md](FIRST-RELEASE.md) first. It is the authoritative scope for the
first emulator-tested release: existing workspaces and real tabs only, tab switching,
routed whole-workspace takeover, explicit attach/detach/reconnect, two-VM integration
tests, and host/GitHub APK builds.

## Current scaffold

- `core` is pure Kotlin and contains real-tab filtering, session identity, workspace
  grouping, and hardened shell quoting.
- `app` is a minimal Compose activity. SSH, attach, takeover, and terminal rendering
  are not implemented yet.
- `.github/workflows/build.yml` runs core tests, app unit tests, lint, and a debug
  APK build using the GitHub-hosted Android SDK.

Verified on the host:

```sh
gradle :core:test --configure-on-demand
```

Result: 10 tests, 0 failures. The full APK command below still needs an Android SDK
and has not run on the host:

```sh
gradle :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

## Historical plans

The remaining Markdown files are preserved research and earlier proposals. They are
not the current implementation contract. In particular, the Termux/VPN-first plan and
the earlier app plan predate the decisions to use a native app, LAN only, existing
sessions only, and routed whole-workspace takeover.

- [software-development-plan.md](software-development-plan.md)
- [ssh-docking.md](ssh-docking.md)
- [lan-client-app-plan.md](lan-client-app-plan.md)
- [ux-acceptance.md](ux-acceptance.md)
- [research/existing-tools.md](research/existing-tools.md)
- [headscale-later.md](headscale-later.md)

Headscale and physical-phone work remain later decisions.
