# den-android

Native Android client for existing den workspaces over LAN. The host keeps ownership
of den, dend, zmx, PTYs, editors, and desktop windows. Android is a thin SSH and
terminal client, not a compositor.

Current status, 2026-12-23: architecture and acceptance contract are defined. The
app scaffold and thirty-four pure core tests pass, and repeated GitHub scaffold APK builds
pass. Den pid listing and attach-existing/detach-viewer operations are implemented on
`feat/android-attach-existing`; the live-viewed routed Restore guard has focused VM
coverage. Host CLI is implemented with the accepted den-only race; no zmx
changes are planned. Android runtime spikes, app implementation, and device tests
remain pending. SDK download is approved inside a new sustainable test VM requested
for the right niri desktop.

Read [FIRST-RELEASE.md](FIRST-RELEASE.md) first. It is the authoritative scope for the
first emulator-tested release: existing workspaces and real tabs only, tab switching,
routed whole-workspace takeover, explicit attach/detach/reconnect, two-VM integration
tests, and host/GitHub APK builds.

## Current scaffold

- `core` is pure Kotlin and contains wire-type den list and zmx name parsing, capability
  negotiation, attach planning, local real-tab filtering, session identity, workspace
  grouping, hardened shell quoting, and fail-closed
  query/claim/attach-existing/detach-viewer command construction.
- `app` is a minimal Compose activity. SSH, attach, takeover, and terminal rendering
  are not implemented yet.
- `.github/workflows/build.yml` runs core tests, app unit tests, lint, and a debug
  APK build using the GitHub-hosted Android SDK.

Verified on the host:

```sh
gradle --init-script ci/maven-central-mirror.init.gradle \
  :core:test --configure-on-demand --rerun-tasks
```

Result: 34 tests, 0 failures. GitHub run 51351549050 passed the full command below for
commit `511500d` and uploaded `den-android-debug` (12,691,476 bytes). `:core:test`
executed; `:app:testDebugUnitTest` currently reports NO-SOURCE because app tests do not
exist yet. A local full build will run inside the new test VM, not on the workstation:

```sh
gradle --init-script ci/maven-central-mirror.init.gradle \
  :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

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
