# Signed releases

`.github/workflows/release.yml` publishes a release when an annotated `vX.Y.Z`
tag is pushed. The tag must match `versionName` in `app/build.gradle.kts` and
point to a commit on `main`. Its annotation becomes the GitHub release notes.

The workflow requires approval for the `release` environment, runs the tests and
lint, assembles the release, signs it with a PKCS#12 keystore, and verifies the
certificate fingerprint, version, local-network permission, and ZIP alignment.
It then publishes and downloads the assets to verify their checksums and APK
signature.

## Compatibility and required evidence

Version 0.4.3 uses versionCode 31, requires Android 12/API 31 or newer, and
requires den/dend 0.10.15 or newer for `SessionInfo.remote`. The current
compatibility target is den/dend 0.11.0 with protocol 2. Only `remote: true`
denotes a remote-table row; absent or false `remote` values remain local even
when `host` is present.

The `build` workflow runs fresh JVM, unit, property, lint, and assembly tasks;
parser and route mutation tests; real-SSH lanes on den/dend 0.11.0 and the
0.10.15 minimum; and every API 37 emulator and IME suite. The emulator fixture
pins den.nvim revision
`88ce580d9484b7ed8ac448d9b5da02c8f65057e254b5d0f889f868a34a548d3d`
and `mistral-vibe` 3.2.9. Record the reported Vibe version and Android system
image revision in the evidence.

Before tagging, publish a report with the exact source revision and mirror
hash, APK hashes, fixture identities, den ping evidence, and fresh results for
JVM unit and property tests, lint, debug and release assembly, parser and route
mutations, real SSH key and password lanes, every emulator suite including IME,
the den/dend 0.11.0 matrix, and the den/dend 0.10.15 minimum-version contract
smoke lane. Any required red, skipped, or unrun lane blocks publication.
Record the den.nvim revision used by the neovim-tool fixture. Record any
running-versus-installed kernel mismatch and do not reboot a VM without main
agent approval.

## One-time GitHub setup

Run these commands in Bash with `gh` already authenticated. They create a
`release` environment whose required reviewer is the current GitHub user. Run
the environment command only once: updating an environment replaces its
protection rules.

```bash
set -euo pipefail

export REPO="pandalec/den-android"
export KEYSTORE="$HOME/.local/share/den-android/den-android-release.p12"
test -f "$KEYSTORE"

USER_ID="$(gh api user --jq '.id')"
jq -n --argjson user_id "$USER_ID" \
  '{wait_timer: 0, prevent_self_review: false, reviewers: [{type: "User", id: $user_id}]}' |
  gh api --method PUT "repos/$REPO/environments/release" --input - --silent

gh variable set DEN_ANDROID_KEY_ALIAS \
  --repo "$REPO" --env release \
  --body den-android-release

# keytool prompts for the password; it is not placed in the command or history.
CERT_SHA256="$(
  keytool -list -v -keystore "$KEYSTORE" -alias den-android-release |
    awk -F': ' '
      /^[[:space:]]*SHA256:/ && !found {
        gsub(/:/, "", $2)
        print tolower($2)
        found = 1
      }
    '
)"
printf 'Certificate SHA-256: %s\n' "$CERT_SHA256"
test "${#CERT_SHA256}" -eq 64
gh variable set DEN_ANDROID_CERT_SHA256 \
  --repo "$REPO" --env release \
  --body "$CERT_SHA256"
unset CERT_SHA256

# Base64 is only transport encoding; treat this value as sensitive.
base64 -w0 "$KEYSTORE" |
  gh secret set DEN_ANDROID_KEYSTORE_BASE64 \
    --repo "$REPO" --app actions --env release

read -r -s -p 'Keystore password: ' DEN_ANDROID_KEYSTORE_PASSWORD
printf '\n'
printf '%s' "$DEN_ANDROID_KEYSTORE_PASSWORD" |
  gh secret set DEN_ANDROID_KEYSTORE_PASSWORD \
    --repo "$REPO" --app actions --env release
unset DEN_ANDROID_KEYSTORE_PASSWORD
```

The two secrets are:

| Name | Contents |
| --- | --- |
| `DEN_ANDROID_KEYSTORE_BASE64` | Base64-encoded PKCS#12 keystore, including its private key |
| `DEN_ANDROID_KEYSTORE_PASSWORD` | Password for both the PKCS#12 keystore and private key |

The alias and expected certificate SHA-256 are non-secret environment variables.
The fingerprint check prevents a valid but unintended key from publishing a
release. Do not paste either secret into chat, a workflow log, or Git.

## Publish a version

1. Merge the reviewed changes to `main`, with an incremented `versionCode` and
   the intended `versionName` in `app/build.gradle.kts`.
2. Write the release notes to a file. If the signing certificate changes, the
   notes must explicitly say that users must uninstall the old version first.
3. Create and push an annotated tag whose name matches `versionName`:

   ```bash
   git switch main
   git pull --ff-only origin main
   git tag -a vX.Y.Z -F /path/to/release-notes.md
   git push origin vX.Y.Z
   ```

4. Approve the waiting `release` environment deployment in GitHub Actions.

A successful run publishes these assets and verifies the downloaded copies:

- `den-X.Y.Z.apk`
- `den-app-icon.svg`
- `den-app-icon-monochrom.svg`
- `SHA256SUMS.txt`
