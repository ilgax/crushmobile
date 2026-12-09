# Crush Mobile

> An unofficial Android client for Charm's Crush. Not affiliated with or endorsed by Charm.

Native Android client for [Crush](https://github.com/charmbracelet/crush) (pinned to **v0.105.0**, see `docs/DESIGN.md`).
Phase 0 contains the protocol and transport layers plus an empty app skeleton.

## Layout

| Path | What |
| --- | --- |
| `core/api` | Pure Kotlin/JVM. `CrushApi` (OkHttp REST), `CrushEvents` (okhttp-sse) decoded into `CrushEvent`, `WorkspaceConnection` (client lifecycle: `client_id`, SSE attach, reconnect + `Reconnected` signal, workspace re-open when the server reports the workspace missing, `DELETE /v1/clients/{id}`). `model/Proto.kt` is **generated**; `model/ContentPart.kt` is the hand-written message-part union. |
| `core/transport` | Pure Kotlin/JVM. `CrushTransport` -> `OkHttpClient`. `SshTransport` (JSch, one shared session, one `direct-streamlocal@openssh.com` channel per HTTP connection, wrapped as a `java.net.Socket`; no local port-forward; also `openExec` / `openSftp`), `UnixSocketTransport` (JVM tests only: needs the Java 16+ unix-domain-socket API, which minSdk 29 does not guarantee), `PasswordProvider` (password login as a fallback after the key), `HostKeyVerifier` (strict, trust-on-first-use with prompt, accept-any for tests), `SshIdentity`. |
| `app` | Android skeleton (Compose, Hilt, one empty screen). Only included when an Android SDK is found (`local.properties` `sdk.dir` or `ANDROID_HOME`); skip with `-PskipApp=true`. |
| `tools/protogen` | Go program that generates `Proto.kt` from a Crush checkout's `internal/proto` (D20). |

## Build and test

Requires JDK 21 (Gradle toolchain), and for the integration tests a Crush v0.105.0 binary and OpenSSH `sshd`.

```sh
./gradlew :core:api:test :core:transport:test      # JVM modules
./gradlew :app:assembleDebug                       # needs the Android SDK (platform 37.1)
```

Integration tests locate the server binary via `-PcrushBin=/path/to/crush`, else `$CRUSH_BIN`;
**without a binary they skip** (JUnit assumptions). Build the pinned binary with
`git clone --depth 1 -b v0.105.0 https://github.com/charmbracelet/crush && cd crush && CGO_ENABLED=0 go build -o /path/to/crush .` SSH tests need `/usr/sbin/sshd` and
`ssh-keygen`; they create `/run/sshd` if missing and skip when that is not possible. The tests start throw-away
servers (temp `HOME`, unix socket, sshd on a free loopback port) and kill them on teardown. The mock-LLM tests
configure Crush through `crushrc` (`provider add ... --type completions`, `model large/small`).

Maven Central occasionally answers HTTP 429; just re-run.

Go generator tests: `cd tools/protogen && go test ./...`.

## Regenerating the models

```sh
tools/protogen/gen.sh /path/to/crush-source v0.105.0   # tag is recorded in the file header
```

This rewrites `core/api/src/main/kotlin/dev/ilgax/crushmobile/api/model/Proto.kt`; review the diff, then adapt
`CrushEvent` / `ContentPart.kt` by hand if the wire format changed. Mapping rules and the field overrides for
custom-JSON types (`Message.parts`) are documented in `tools/protogen/generate.go`. Bumping the pinned Crush
tag also means updating `core/api/src/test/resources/openapi-v0.105.0.json` (route coverage test).
