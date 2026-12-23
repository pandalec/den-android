# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: architecture and acceptance contract are defined. The
app scaffold and 38 pure core tests pass, and repeated GitHub scaffold APK builds
pass. Den pid listing and attach-existing/detach-viewer operations are implemented on
`feat/android-attach-existing`; the live-viewed routed Restore guard has focused VM
coverage. Host CLI is implemented with the accepted den-only race; no zmx
changes are planned. The headless den-d VM runs host builds and verifies the APK
label `Den`. Android runtime spikes, app transport/controller/UI, and emulator/device
tests remain pending. SDK provisioning is approved inside den-d; emulator system
images and acceptance still need an explicit memory target.

Read [FIRST-RELEASE.md](FIRST-RELEASE.md) first. It is the authoritative scope for the
first emulator-tested release: existing workspaces and real tabs only, tab switching,
routed whole-workspace takeover, explicit attach/detach/reconnect, two-VM integration
tests, and host/GitHub APK builds.

## Current scaffold

- `core` is pure Kotlin and contains wire-type den list and zmx name parsing, capability
  negotiation, attach planning, local real-tab filtering, session identity, root-only
  and tab-only workspace enumeration, viewer route validation, hardened shell quoting,
  and fail-closed query/claim/attach-existing/detach-viewer command construction with
  exact `DEN_ROUTE` and `DEN_CLIENT` context.
- `app` is a minimal Compose activity. SSH, attach, takeover, and terminal rendering
  are not implemented yet.
- `.github/workflows/build.yml` runs core tests, app unit tests, lint, and a debug
  APK build using the GitHub-hosted Android SDK.

Verified inside den-d, not on the workstation, in evidence `run.PWcOLl`:

```sh
gradle --init-script ci/maven-central-mirror.init.gradle \
  :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Result: 38 tests, 0 failures, 0 errors, 0 skipped; lint and `assembleDebug` passed.
The APK is 13,201,302 bytes with SHA-256
`dad34b55f0fc0cbb97f3d87ab67a0f10d832c0c1fe9bcf2b409a09ab70a8e35a`.
`aapt2 dump badging` verifies package `de.pandale.den.android` and
`application-label:'Den'`. `:app:testDebugUnitTest` reports NO-SOURCE because app tests
do not exist yet. GitHub run 51356769974 also passed the full build for the previous
clean commit `cbf55e3`; its APK was 13,181,338 bytes with SHA-256
`5e8876b9119e50ac1446540f0082cab6ecda08873a70365c32e629d1e16d203f`.

## Library spikes

- cbssh: selected host-JVM tests pass in run 51346841435; 112 tests also passed in the
  earlier local spike. This is not Android runtime proof.
- termlib: run 51346841435 built the host JNI library and executed
  `:lib:testDebugUnitTest` filtered to `PipelineThreadingTest` successfully using the
  Google Maven Central mirror. Emulator ABI/JNI, resize, keys, paste, and scrollback
  remain unverified.
- `ci/maven-central-mirror.init.gradle` avoids the Maven Central HTTP 429 seen in run
  51345461677.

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
