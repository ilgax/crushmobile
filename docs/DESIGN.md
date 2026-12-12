# Crush Mobile: Native Android Client Design

Status: **Draft for review** (no code yet)
Target: Android, Kotlin + Jetpack Compose
Upstream reference: `charmbracelet/crush` @ `5cec164` (2026-12-03)

---

## 1. Goal

A native Android app for [Crush](https://github.com/charmbracelet/crush) with two ways to run:

| Mode       | Where the agent runs                      | What the phone does                         |
| ---------- | ----------------------------------------- | ------------------------------------------- |
| **Local**  | On the phone, in a bundled `crush server` | Renders UI, starts and stops the server     |
| **Remote** | On a workstation or server you own        | Renders UI over a secure link to that host  |

Both modes use the same UI and the same client code. Only how the app reaches the server changes.

## 2. Key finding: Crush already has a client/server API

Crush ships an experimental **client/server mode** (`internal/server`, `internal/backend`, `internal/proto`, docs in `docs/server/`):

- `crush server --host <addr>` runs the agent, LSPs, MCP servers and the session DB headless.
- Clients speak **HTTP/1.1 + JSON**, and receive live updates over **Server-Sent Events** at `GET /v1/workspaces/{id}/events`.
- The server can describe its own API: `GET /v1/docs/openapi.json`.
- The TUI itself is just one such client (`internal/workspace/client_workspace.go`), and so is `crush run` (`internal/cmd/run.go`).
- Listens on `unix://` (default), `tcp://` / `http://`, or `npipe://`.
- Upstream already cross-compiles **`android/arm64`** with `CGO_ENABLED=0` (see `.goreleaser.yml`). SQLite is pure Go (`ncruces/go-sqlite3` wasm / `modernc`), and the shell tool uses `mvdan.cc/sh`, so there is no C toolchain dependency.

**Consequence:** we don't need to fork Crush or write a custom bridge. The Android app is a **Kotlin client for the existing Crush server API**. "Local" means running that same server on the phone.

## 3. Architecture

```
┌──────────────────────── Android app ────────────────────────┐
│  UI (Compose)                                               │
│   ├─ Connections   ├─ Workspaces   ├─ Sessions              │
│   └─ Chat (stream, tool calls, diffs, permission sheets)    │
│                      │                                      │
│  Domain / state (ViewModels, StateFlow)                     │
│                      │                                      │
│  CrushClient (Kotlin)  ← generated from openapi.json        │
│   ├─ REST (OkHttp/Ktor)                                     │
│   └─ EventStream (SSE, reconnect + refetch)                 │
│                      │                                      │
│  Transport (pluggable)                                      │
│   ├─ LocalTransport ──► unix socket in app files dir        │
│   └─ RemoteTransport ─► SSH tunnel │ VPN │ TLS proxy        │
│                                                             │
│  LocalServerService (foreground service)                    │
│   └─ exec libcrush.so server --host unix://…                │
└─────────────────────────────────────────────────────────────┘
                 │ remote
                 ▼
     ┌───────────────────────────┐
     │ host: crush server        │
     │   --host unix://… (SSH)   │
     │   or tcp://127.0.0.1:…    │
     └───────────────────────────┘
```

### 3.1 Modules (Gradle)

| Module            | Contents                                                                         |
| ----------------- | -------------------------------------------------------------------------------- |
| `:app`            | Activity, navigation, DI wiring                                                  |
| `:core:api`       | Kotlin models + REST client generated from `openapi.json`, plus the SSE event decoder |
| `:core:transport` | `Transport` interface, local socket, SSH tunnel, plain HTTP(S)                   |
| `:core:data`      | Repositories, connection profiles (DataStore), secrets (Android Keystore)        |
| `:feature:*`      | `connections`, `workspaces`, `sessions`, `chat`, `settings`                      |
| `:local-runtime`  | Bundled `crush` binary, foreground service, process supervision                  |

### 3.2 Protocol use (from `docs/server/02-api.md`)

Lifecycle the client must implement:

1. Generate one `client_id` (UUID) per app process. Never reuse a retired one.
2. `POST /v1/workspaces {path, client_id}` → workspace `id`.
3. Open SSE `GET /v1/workspaces/{id}/events?client_id=…` **within 30 s**.
4. `POST /v1/workspaces/{id}/current-session` when the user opens a session, so permission prompts and questions are routed to this client.
5. Send a prompt with `POST /v1/workspaces/{id}/agent {session_id, run_id, prompt, attachments?}`, which returns `202`. Match `run_complete.run_id`.
6. Cancel with `POST /v1/workspaces/{id}/agent/sessions/{sid}/cancel`.
7. On exit, call `DELETE /v1/clients/{client_id}`.

Event handling rules that matter for mobile:

- A `message` event carries the **whole** message on every update. Replace it by ID; don't append.
- **No replay and no keepalives.** After any reconnect, refetch the session list and the open session's messages.
- `404` on a workspace means it's gone: re-`POST /v1/workspaces` and swap the ID.
- Detach grace is **10 s** (`CRUSH_SERVER_DETACH_GRACE`). Backgrounding the app on a server that a client auto-started would close the workspace and cancel the run. Mitigations are in §5.
- Permission grant: post the **entire** request object back with `action: allow | allow_session | deny`.
- Also handle: `question_batch_request` (yes_no / single / multi / free_text), `pinentry_prompt_request`, `ssh_prompt_request`, `tool_progress`, `file`, `lsp_event`, `mcp_event`.

## 4. Local mode (on-device)

### 4.1 Running the binary

> **Superseded by D10.** Crush runs inside the user's Termux, not bundled in the APK. Kept for reference.

- Build `crush` for `android/arm64` (upstream target). We can't download it at runtime on Play-distributed builds, so we ship it in the APK as `jniLibs/arm64-v8a/libcrush.so`, with `useLegacyPackaging = true` so it is extracted into `nativeLibraryDir`.
  - Why: since targetSdk 29, Android forbids `exec` of files in app-writable dirs (W^X). `nativeLibraryDir` is the sanctioned executable location.
- Started by a **foreground service** (`specialUse` / `dataSync` type) so long agent runs survive the app being backgrounded.
- Command: `libcrush.so server --host unix://$filesDir/crush.sock`, with `HOME`, `XDG_*`, `CRUSH_DATA_DIR` and `TMPDIR` pointed at app-private dirs.
- The server is started by us ("by hand" in Crush terms), so it **doesn't idle-exit and keeps workspaces open** when SSE drops. That's exactly what mobile needs.
- The client connects to the unix socket with `LocalSocket` or a custom OkHttp `SocketFactory`. No TCP port is opened, so no other app can reach it.

### 4.2 What works and what doesn't on-device

| Works                                           | Limited / doesn't work without extra setup                   |
| ----------------------------------------------- | ------------------------------------------------------------ |
| Chat, sessions, SQLite history                  | External commands (`git`, `go`, `npm`, `rg`, …) aren't on Android |
| Built-in file tools (view/edit/write/glob/grep) | LSPs (need the language toolchain)                           |
| `mvdan/sh` builtins                             | MCP servers that are local executables                       |
| HTTP MCP servers, remote LLM providers          | Anything needing root                                        |

Options for a usable toolchain on-device (**decided: A, see D3**):

- **A. Termux integration**: projects live in Termux storage. The agent's shell commands go to Termux through its `RUN_COMMAND` intent, or Crush runs inside Termux and the app connects to its socket. Full Linux userland, but the user has to install Termux.
- **B. Bundled minimal userland**: ship BusyBox plus a static `git` (e.g. via `libgit2`/`go-git`). Self-contained, but the APK grows and is never complete.
- **C. Chat/edit only**: no external commands, and the app shows a banner saying so.

### 4.3 Project files on-device

Workspaces need a real filesystem path the Crush process can read. Candidates: the app-private `filesDir/projects/…` (clone or import into it), or a Termux home (with A). Android's SAF `content://` URIs **can't** be used directly by a native process.

### 4.4 Offline

The agent needs an LLM. For it to work with no internet on-device, the provider has to be local. Candidates are an on-device model server (llama.cpp / Ollama under Termux, which Crush supports as an OpenAI-compatible provider) or a LAN host. **Out of scope (D8).**

## 5. Remote mode

The Crush server has **no authentication** ("Anyone who can reach it can do anything you can do", `docs/server/01-index.md` §Security). The phone must **never** talk to a bare `tcp://0.0.0.0` listener. Transport options:

| Option                        | How                                                                                                                                        | Pros                                          | Cons                                                                   |
| ----------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ | --------------------------------------------- | ---------------------------------------------------------------------- |
| **R1. Built-in SSH tunnel**   | App holds an SSH key (Keystore). It connects to the host and forwards to the server's **unix socket** (`direct-streamlocal@openssh.com`). It can also launch `crush server` over SSH if one isn't running. | Nothing exposed. Works with any SSH box. Uses existing auth. | Needs an SSH library (e.g. `sshj` or `mina-sshd`). Mobile reconnect is our job. |
| **R2. Private network**       | Tailscale / WireGuard. Server binds `tcp://<tailnet-ip>:port`.                                                                              | Simple client code                            | Network-level auth only. Any device on the tailnet gets full access.   |
| **R3. Auth reverse proxy**    | Caddy/nginx with TLS + bearer token or mTLS in front of a loopback `tcp://127.0.0.1` server.                                               | Works over the public internet                | Extra server setup. Proxy must not buffer SSE.                         |

Mobile-specific remote concerns:

- **Backgrounding / flaky network.** Run the remote server "by hand" (a systemd user unit or `tmux` + `crush server`) so workspaces survive drops, as in §4.1. An auto-started server would kill the run 10 s after the phone loses signal.
- **No SSE keepalives.** Mobile NATs drop idle TCP. We detect dead streams by pinging `GET /v1/health` periodically, then reconnect + refetch.
- **Notifications.** While the app is backgrounded, a foreground service holds the SSE stream and posts notifications for `permission_request`, `question_batch_request` and `run_complete`. No push server is needed.

## 5a. Two remote modes

You want two remote options. Both use SSH to reach the remote machine (D4).

### R-A "Remote Crush": everything lives on the server

```
Phone app ──SSH tunnel──► server: crush server (unix socket)
                                  ├─ config, API keys, sessions DB
                                  └─ tools run here
```

- The app opens an SSH connection and forwards to the server's Crush socket (`direct-streamlocal`). It streams exactly like local mode: same API, same UI.
- Configs, provider keys, sessions and history are the **server's**. Opening Crush in a terminal on the server shows the same sessions live.
- Setup helper (optional, over SSH): check for `crush` on the server, install the pinned release if missing, and install a `systemd --user` unit (or a `tmux` fallback) for `crush server`. A server started that way keeps workspaces open when the phone drops off (§3.2), so long runs survive tunnels and pockets.
- Workspace picker browses the server's filesystem over SFTP.

### R-B "Local Crush, remote hands": Crush lives on the device, works on the server

```
Phone app ──► Termux: crush server  (config, API keys, sessions stay on phone)
                        │
                        └─ tool calls ──SSH──► server: project files + commands
```

Crush has no built-in "remote workspace", so this has to be assembled from its extension points. Crush supports:
- `PreToolUse` hooks that can **rewrite tool input** (`updated_input`, shallow merge)
- `PostToolUse` hooks that can replace output (`updated_output`)
- `options.disabled_tools`
- shell-backed **plugin tools**
- built-in **SSH prompt handling** that routes password/passphrase prompts to the UI

Candidate approaches:

| | **B1. Mirror + remote exec** | **B2. Remote tool set** | **B3. sshfs mount** | **B4. Ship Crush to the server per run** |
|---|---|---|---|---|
| How | Project is mirrored into Termux (rsync). Crush's built-in file tools edit the local mirror. A `PreToolUse` hook pushes changes and rewrites every `bash` command to `ssh host 'cd /proj && …'`. A `PostToolUse` hook pulls changes back. | Disable the built-in file/bash tools. Add plugin tools (`remote_bash`, `remote_view`, `remote_edit`, `remote_grep`, …) that act over SSH. | Mount the remote project with sshfs. Crush works on it as if local. Commands still go through the hook from B1. | The app uploads the pinned Crush + your config to the server over SSH and runs it there (= R-A), then copies the sessions DB back afterwards. |
| Native edit/diff UI and file history | ✅ (local edits) | ❌ (plugin output is plain text) | ✅ | ✅ |
| Commands run on server | ✅ | ✅ | ✅ | ✅ |
| Keys and config stay on phone | ✅ | ✅ | ✅ | ❌ (they're on the server during runs) |
| Works without root | ✅ | ✅ | ❌ (Android FUSE needs root) | ✅ |
| Cost / risk | Sync latency on big repos. Must sync before and after each command; `.git` and build outputs need rules. LSP runs on the phone (needs the toolchain) or is disabled. | Lots of tool plumbing, and the agent loses Crush's tuned tools | Root only | Sessions split between devices, sync conflicts |
| Effort | Medium | Medium–high | Low (if rooted) | Medium |

Leaning: **B1** keeps Crush's real tools and UI while commands run on the server. It needs `rsync` + `openssh` in Termux (`pkg install`). Hook scripts and the sync rules would ship with the app and be installed into Termux. *Decision pending.*

#### R-B follow-up (feedback 2026-12-03)

- **B1 rejected**: the agent edits a *copy* on the phone, so it isn't really working on the server.
- **B3 + Shizuku: not possible without root.** Shizuku runs as the ADB `shell` user unless the phone is rooted. Mounting a FUSE filesystem (sshfs/rclone) needs `CAP_SYS_ADMIN` plus a setuid `fusermount`, and SELinux denies mounts from the `shell` domain. With a rooted phone Shizuku *can* run as root, but that's root again.
- Other no-root tricks don't help either. `LD_PRELOAD` VFS shims can't hook Crush because it's a static Go binary that makes syscalls directly. proot can only remap paths to *local* files.

Remaining options that really operate on the server, with Crush, config and sessions on the phone:

| | **B2. Remote tools via plugins** | **B5. Remote tools via MCP over SSH** | **B6. Patched Crush with SFTP backend** |
|---|---|---|---|
| How | Disable built-in `bash/view/edit/write/glob/grep/ls`. Add plugin tools whose commands run `ssh host …` | Disable the same built-ins. Add an MCP server of type stdio, `command: ssh`, `args: [host, <mcp-server>]`. A filesystem/shell MCP server runs **on the server** and talks over the SSH pipe. | Patch Crush's file tools and shell to use SFTP + SSH exec when the workspace is remote (and propose it upstream) |
| Real files and commands on the server | ✅ | ✅ | ✅ |
| Config, keys and sessions on phone | ✅ | ✅ | ✅ |
| Nice edit/diff cards | ✅ if the app renders our own tool names specially (we own the UI) | ✅ same | ✅ native |
| Crush's file history (`file` events) and tuned built-in tools | ❌ | ❌ | ✅ |
| LSP | Off (or `ssh host gopls`, but paths differ) | Same | Possible |
| Server needs | sshd only | sshd + an MCP server binary (the app could install one) | sshd only |
| Upstream coupling | Config only | Config only | **A Crush patch** to rebase on every pinned version (D6) |
| Effort | Medium | Medium (less code if we reuse existing MCP servers) | High |

## 5b. Local link options (decided: A, see D11)

| # | Option | Security | Notes |
|---|---|---|---|
| A | SSH to Termux `sshd` on 127.0.0.1, key-only | Strong | Same code path as remote |
| B | `socat`/`stunnel` mutual-TLS proxy on 127.0.0.1 → Crush socket | Strong | Lighter; plain HTTPS client |
| C | Plain loopback TCP | **None** (any app can drive the agent) | Not recommended |
| D | Reverse link: helper in Termux dials into the app with a one-time token (passed via RUN_COMMAND) | Strong | No listener in Termux; most custom code |
| E | Abstract unix socket | None + likely blocked by SELinux between apps | Not recommended |

Not viable: RUN_COMMAND-only (no streaming), sockets on `/sdcard` (FUSE), Termux internals (no forking, D10). Crush's server does no peer check (only its own client verifies the server UID). The barrier is Termux's private `$HOME`.

## 6. UI (Compose, Material 3)

1. **Connections**: list of profiles (Local, SSH host, URL), with status dot and server version.
2. **Workspaces**: recent project paths per connection, plus "open path" with a remote directory picker over SSH (R1).
3. **Sessions**: list with title, cost and busy indicator. Create / rename / delete.
4. **Chat**:
   - Streaming assistant text (Markdown) and a collapsible reasoning block.
   - Tool-call cards: bash with live `tool_progress` output, file edits as a unified diff viewer, view/grep results.
   - Permission bottom sheet: Allow once / Allow for session / Deny, with `danger` highlighted.
   - Question sheet for all four question types. Secret sheet for pinentry/SSH prompts.
   - Composer: text, attach file/photo (base64 `attachments`), cancel button while busy, queued-prompt indicator.
5. **Settings**: model/provider picker (`/config/model`, `/config/provider-key`), permission mode (normal/yolo/sysadmin), LSP/MCP status, theme (can consume `host_theme`).

## 7. Phasing

| Phase | Scope                                                                                              |
| ----- | -------------------------------------------------------------------------------------------------- |
| 0     | Generate Kotlin API from `openapi.json`. SSE decoder. JVM tests against a real `crush server` on CI. |
| 1     | Remote via chosen transport. Connections → workspaces → sessions → chat with permissions and cancel. |
| 2     | Local mode: bundled binary, foreground service, unix socket, private project dir.                  |
| 3     | Questions, pinentry/SSH prompts, diffs, notifications, settings, LSP/MCP status.                   |
| 4     | Chosen on-device toolchain story (§4.2) and offline provider (§4.4).                               |

## 7a. Local runtime options compared

**UX goal (from you):** running Crush on the phone should be intuitive, easy and pretty. Termux (or anything else) can be plumbing under the hood. You should never see a terminal, SSH or a socket.

### The options

| | **L1. Self-contained (proot + Linux)** | **L2. Termux, auto-configured** | **L3. Termux + our plugin, same signing key** | **L4. Fork Termux** |
|---|---|---|---|---|
| What you install | Our APK only | Termux + our APK | Our builds of Termux + our plugin (replaces your existing Termux) | Our APK only |
| One-time manual steps | None | Set `allow-external-apps = true` in Termux once, grant the "Run commands in Termux" permission | Uninstall/back up your current Termux | None |
| How the app reaches Crush | Unix socket in our own data dir | SSH to Termux `sshd` on `127.0.0.1` (key auto-generated), or loopback TCP | Unix socket directly (shared Linux UID) | In-process / unix socket |
| Tools (git, go, node…) | `apk add …` (Alpine) or `apt` (Debian) inside proot; the app gets a "Tools" screen | Full Termux `pkg` repo | Full Termux `pkg` repo | Full Termux `pkg` repo |
| Performance | proot uses ptrace, so syscall-heavy work (builds, `git status` on big repos) is ~1.5–3× slower. LLM calls are unaffected. | Native | Native | Native |
| First-run download | Rootfs (~3 MB Alpine / ~30 MB Debian) + Crush (tens of MB) + any tools | Crush + openssh via `pkg` | Crush via `pkg` | Bundled |
| Build/maintenance effort for us | **High**: proot packaging, rootfs bootstrap, updates | **Low–medium**: RUN_COMMAND orchestration + SSH client | **Medium**: build and sign Termux ourselves on every update | **Very high**: maintain a GPLv3 fork. Termux packages are hard-wired to `com.termux`, so either keep that ID (can't coexist with real Termux) or rebuild the package repo. |
| Works alongside your normal Termux | Yes | Yes (it *is* your Termux) | No (replaces it) | No if it keeps the `com.termux` ID |
| Ease for you | ★★★★★ | ★★★☆☆ | ★★★★☆ | ★★★★★ |

Notes:

- L1 needs to exec binaries from app storage, so it targets SDK 28 like Termux does. That's fine for sideloading (D5), but not for Play.
- L2 is the only option where we don't ship or build any Linux userland ourselves.
- L3 works because Termux plugins share Termux's Linux user via `sharedUserId` and must be signed with the same key. We can only do that by building both APKs ourselves.

### Where Shizuku fits

[Shizuku](https://shizuku.rikka.app/) lets an app run privileged commands as the ADB `shell` user. You start it via Wireless debugging; root is optional. It **doesn't** provide a Linux userland, and `shell` can't read Termux's or our private data. So it can't *replace* any option above. It is a strong **add-on** for all of them:

| Problem | Without Shizuku | With Shizuku (one tap in our app) |
|---|---|---|
| Android 12+ **phantom process killer** kills background child processes (Termux/proot shells, LSPs) with signal 9 | User runs ADB commands or (Android 14+) finds "Disable child process restrictions" in Developer options | App runs `device_config put activity_manager max_phantom_processes 2147483647` (and `settings put global settings_enable_monitor_phantom_procs false`) |
| Battery optimisation pauses long agent runs | User navigates system settings | App runs `dumpsys deviceidle whitelist +<pkg>` (and for Termux in L2) |
| Permission/settings prompts during setup | Several system dialogs | `pm grant` / `appops set` for runtime perms and all-files access |
| Projects in shared storage (`/sdcard/…`) | All-files-access dialog | Granted via `appops` |

Costs: it's a third app, and without root Shizuku has to be restarted after every reboot through Wireless debugging (once per boot). The device_config fix also resets on some ROMs after reboot, which the app can re-apply whenever Shizuku is up. **Recommendation: optional, auto-detected.** If Shizuku is running, the app offers "Make Crush reliable" and applies the fixes. If not, it shows a short manual guide.

### L1 vs L2 in depth

L3 and L4 are ruled out: you don't want to modify or fork Termux. The comparison below covers the two remaining options.

- **L1 "Built-in"**: one APK with its own Linux userland under proot.
- **L2 "Use my Termux"**: our APK drives your existing, unmodified Termux.

#### 1. First-run experience

**L1:** Install APK → open → "Set up" → progress bar (downloads the rootfs + Crush) → pick a provider/API key → chat. **0 trips into other apps.**

**L2:** Install APK → open → the app detects Termux (or links you to F-Droid) → you open Termux and paste one line we show (`echo allow-external-apps=true >> ~/.termux/termux.properties`) → back in our app, tap "Allow" on the *Run commands in Termux* permission → the app installs `openssh`, generates a key, adds it to `authorized_keys`, downloads Crush and starts `sshd` + `crush server` → provider → chat. **1 paste in Termux + 1 permission dialog.** Some devices also need Termux's "Display over other apps" so it can start from the background.

#### 2. Getting Crush itself

- **Crush is not in the Termux package repo** as far as we could find. Its documented installs are npm (`@charmland/crush`) or release binaries.
- **L2:** download the official `android/arm64` release binary into Termux `$PREFIX/bin` (no Node needed), pinned to the tested tag (D6). Updating means replacing the file.
- **L1:** use the official `linux/arm64` binary inside the rootfs. Same pinning.

#### 3. Tools the agent can use

- **L2:** the Termux `pkg` repo (thousands of packages built for Android/bionic: git, go, rust, node, python, clang…). Gaps: prebuilt **glibc-only binaries don't run**. This affects e.g. some npm/pip packages with native prebuilds and vendor toolchains such as downloaded SDKs and some LSPs.
- **L1:** a real Linux distro (Alpine `apk` / Debian `apt`). Generic `linux-arm64` binaries and prebuilds work (with Debian/glibc), so it's closer to the environment Crush is usually run in. Gaps: anything needing real kernel features (namespaces, Docker) or root.

#### 4. Performance

- **L2:** native speed.
- **L1:** proot intercepts **every syscall via ptrace**. CPU-bound work is close to native, but syscall-heavy work (process spawning, `stat` storms such as `git status`, `npm install`, builds, starting editors) is noticeably slower. Third-party reports say multi-second startups that are near-instant natively, and ~44% lower UnixBench vs chroot. LLM latency, which dominates agent turns, is unaffected. *We'd benchmark our own workload before committing.*

#### 5. Reliability while the phone is in your pocket

| Risk | L1 | L2 |
|---|---|---|
| App killed in background | Our foreground service holds the server | **Two** apps must survive: Termux's session service *and* our service |
| Android 12+ phantom process killer (limit of 32 child processes, SIGKILL) | Affects proot children | Affects Termux children |
| Fix | Shizuku one-tap / Android 14+ developer toggle (same for both) | same |
| OEM battery killers (Xiaomi, Samsung…) | One app to whitelist | Two apps to whitelist |

#### 6. Security

- **L1:** the server socket is in our private data dir, so no other app can reach it. Only our app has the userland.
- **L2:** `allow-external-apps=true` lets **any app holding the RUN_COMMAND permission** run commands as Termux. The user grants that permission per app, but it's a broader door than L1. The Crush server stays on a unix socket inside Termux. We reach it via `sshd` bound to `127.0.0.1` with key-only auth, so other apps can't use it without our key (sshd itself is one more listener). Termux's own docs warn not to enable `allow-external-apps` if an untrusted app has the permission.

#### 7. Your projects and files

- **L2:** projects live in Termux `$HOME`. You can also open them in Termux yourself, use your existing git/SSH config, and so on. This is a big plus if you already use Termux.
- **L1:** projects live in our app's data. We'd expose them to other apps via a `DocumentsProvider` (as Termux does), plus optional shared-storage access.
- **Both:** `/sdcard` works but is slow (FUSE) and can't hold unix sockets or exec bits, so it isn't recommended for repos.

#### 8. Storage

- **L1:** a duplicate userland. ~30–50 MB for a minimal setup, growing to hundreds of MB to GBs with toolchains, separate from your Termux.
- **L2:** reuses what you already have. Only Crush (tens of MB) is added.

#### 9. Android platform risk

- **Executing binaries:** apps targeting Android 10+ can't `exec()` files in their own data dir. Termux's Play build works around it via `system_linker_exec` (running binaries through `/system/bin/linker64`), and L1 can do the same. So L1 does **not** have to target SDK 28 after all. Proot already supports this mode.
- **L2:** our app does no exec at all, so it can target the latest SDK freely. It inherits Termux's own platform risk.
- **Termux variants:** the F-Droid/GitHub builds are the official ones. The Play Store build is a separate project, and whether RUN_COMMAND behaves the same there is **unverified**. **Not a target (D9): we support the F-Droid build.**

#### 10. Build and maintenance effort (for us)

| Work item | L1 | L2 |
|---|---|---|
| Kotlin client, UI, SSE, notifications | same | same |
| SSH client | Not needed for local (remote still needs it) | Reused from remote (D4) |
| Runtime | Package proot (+ linker exec), rootfs download/verify, distro choice, tool installer UI, upgrades | RUN_COMMAND orchestration, setup state machine, Termux detection/health checks |
| Ongoing | Track proot + rootfs updates and Android exec changes | Track Termux behaviour changes |
| Rough size | **Large** | **Small–medium** |

#### 11. Overall

| | L1 Built-in | L2 Use my Termux |
|---|---|---|
| Setup ease | ★★★★★ | ★★★☆☆ |
| Speed | ★★★☆☆ | ★★★★★ |
| Tool compatibility | ★★★★☆ (real Linux) | ★★★★☆ (huge repo, no glibc) |
| Background reliability | ★★★★☆ | ★★★☆☆ |
| Security | ★★★★★ | ★★★★☆ |
| Fits your existing setup | ★★☆☆☆ | ★★★★★ |
| Effort to build | ★★☆☆☆ | ★★★★☆ |

Both options share ~80% of the code: the API client, UI, transport abstraction and Shizuku add-on. The runtime layer sits behind one `LocalRuntime` interface, so building one first and adding the other later is cheap to keep open.

Sources: Termux RUN_COMMAND wiki and Termux:Tasker README (permission + `allow-external-apps`); termux/termux-app#5245 and the GrapheneOS forum (proot overhead reports); termux-play-store project (`system_linker_exec`, targetSdk); Termux "Android 10" wiki (exec restriction); Charm install docs (npm / binaries).

## 7b. Library options

Researched 2026-12-03. ✅ = verified in source, ⚠️ = needs a spike.

### SSH (the most important choice)

Crush listens on a **unix socket**, so the client must open OpenSSH's `direct-streamlocal@openssh.com` channel (the equivalent of `ssh -L local:/path/crush.sock`).

| | **JSch (mwiede fork)** | **sshj** | **Apache MINA SSHD** |
|---|---|---|---|
| Latest | `2.28.9`, very active (commit 2026-12-03) | `0.41.2`, active (2026-12-01) | `2.20.1` stable, `3.0.0-M7` milestone |
| Unix-socket forwarding | ✅ **Built in** (`ChannelDirectStreamLocal`) | ❌ Not built in. Doable by subclassing `AbstractDirectChannel(conn, "direct-streamlocal@openssh.com")` (protected constructor ✅), ~50 lines | ❌ Not built in. Custom client channel needed |
| Exec + PTY (terminal tab), SFTP | ✅ | ✅ | ✅ (richest) |
| Dependencies | **None** (optional BouncyCastle) | slf4j, asn-one, BouncyCastle | Several modules + slf4j |
| Android | Widely used on Android (e.g. git and SFTP apps) | Widely used. Needs the full BouncyCastle provider registered over Android's stripped one | Upstream says Android is **"not verified"** |
| Android Keystore key (non-exportable, ECDSA P-256) | Via a custom `Identity` (public interface) ⚠️ | JCA `PrivateKey` handle should work ⚠️ | JCA `KeyPair` should work ⚠️ |
| API style | Old-fashioned, blocking | Clean, blocking | Async futures, large surface |
| Size impact | Smallest | Medium (BouncyCastle is big) | Largest |

Wiring: the SSH channel's streams are wrapped as a `java.net.Socket` and given to the HTTP client through a custom `SocketFactory`. That keeps everything in-process. We deliberately **don't** open an in-app `127.0.0.1` port-forward, because any app on the phone could use it.

### HTTP + SSE

| | **OkHttp 5 + okhttp-sse** | **Ktor client 3 (OkHttp engine) + SSE plugin** |
|---|---|---|
| Custom socket (SSH channel) | ✅ `socketFactory()` + custom `Dns` | ✅ via its OkHttp engine config (same mechanism underneath) |
| SSE | `EventSource` | `sse { }` returns a `Flow` |
| Coroutines | Via small wrappers | Native |
| Multiplatform | No | Yes (irrelevant: Android-only, D1) |
| Size / layers | Smaller, one layer | Ktor sits on top of OkHttp |
| Fit with codegen | Retrofit or `openapi-generator` `jvm-okhttp4` | `openapi-generator` `jvm-ktor` |

### JSON

| | **kotlinx.serialization** | **Moshi** |
|---|---|---|
| Codegen | Compiler plugin, no reflection | KSP codegen |
| Polymorphic SSE envelopes (`type` + `payload`) | ✅ `JsonContentPolymorphicSerializer` | ✅ `PolymorphicJsonAdapterFactory` |
| Unknown fields/events | `ignoreUnknownKeys` | Lenient by default |
| Pairs with | Ktor / any | OkHttp/Retrofit |

### API code

| | **Generate from `openapi.json` (v0.105.0)** | **Hand-written** | **Hybrid** |
|---|---|---|---|
| Models (~70 endpoints, many types) | Always matches the pinned tag | Tedious, drift-prone | Generated |
| SSE event union | Generators model this poorly | Clean sealed classes | Hand-written |
| Version bumps (D6) | Regenerate + diff | Manual audit | Regenerate models, review the events file |
| Generator quirks | Odd names, nullable everywhere | None | Contained to models |

### Dependency injection

| | **Hilt** | **Koin** | **Manual** |
|---|---|---|---|
| Checking | Compile-time | Runtime (verify in tests) | Compile-time (plain code) |
| Build cost | KSP/kapt, slower builds | None | None |
| Compose/ViewModel support | First-class | Good | Hand-rolled factories |
| Fits ~6 modules | Yes | Yes | Gets verbose as it grows |

### Possibly later

- **Terminal tab** (if wanted): Termux's own `terminal-emulator` + `terminal-view` libraries (Apache-2.0) render a PTY from our SSH exec channel. This is a library, not a fork.
- Markdown in chat: e.g. `compose-markdown` / `richtext` ⚠️ pick at UI time. A diff viewer will probably be custom.

## 8. Decisions

| #  | Topic              | Decision                                   | Date       |
| -- | ------------------ | ------------------------------------------ | ---------- |
| D1 | Platform / UI      | Android only, Kotlin + Jetpack Compose     | 2026-12-03 |
| D2 | Modes              | Both local (on-device) and remote          | 2026-12-03 |
| D3 | On-device toolchain | **Termux integration** (option A, §4.2)   | 2026-12-03 |
| D4 | Remote transport   | **SSH tunnel** (R1, §5)                    | 2026-12-03 |
| D5 | Distribution       | **Personal sideload**                      | 2026-12-03 |
| D6 | Upstream coupling  | **Pin a tested Crush tag**. Regenerate the client per tag and warn on `/v1/version` mismatch. | 2026-12-03 |
| D7 | Min SDK            | **API 29 (Android 10)**                    | 2026-12-03 |
| D8 | Offline            | **Not a requirement** (withdrawn). §4.4 is out of scope. | 2026-12-03 |
| D9 | Supported Termux | **F-Droid build** (`com.termux`). The Play Store build is not a target, so its RUN_COMMAND uncertainty is moot. | 2026-12-03 |
| D10 | Local runtime | **L2 only**: drive the user's existing F-Droid Termux. L1 (built-in proot), L3 and L4 are out of scope, and §4.1 (bundling `libcrush.so`) no longer applies. | 2026-12-03 |
| D11 | Local link | **SSH to Termux on 127.0.0.1.** A separate `sshd` instance with its own config and port (not the user's 8022 setup), `ListenAddress 127.0.0.1`, key-only, only the app's Keystore key. Also gives shell, PTY (terminal tab) and SFTP. | 2026-12-03 |
| D12 | Crush install in Termux | **Official pinned `android/arm64` release binary**, downloaded by the app into Termux. No Node.js. | 2026-12-03 |
| D14 | Remote modes | **Two**: R-A remote Crush (everything on the server) and R-B local Crush with remote execution (§5a). R-B approach pending. | 2026-12-03 |
| D15 | Remote mode B | **Deferred.** Build local + R-A first. B6 depends on whether upstream accepts native remote workspaces. | 2026-12-03 |
| D16 | Crush pin | **v0.105.0** (released 2026-12-03, commit `b4d24ca9`). Generate the client from that tag's `openapi.json`. Supersedes v0.104.0 (2026-11-27, commit `cb76d94`), which was pinned on 2026-12-03. v0.105.0 adds `jobs/running`, `lsps/{lsp}/diagnostic-counts` and `agent/sessions/{sid}/model`, and no longer builds the agent when a workspace opens (call `POST /agent/init`). | 2026-12-04 |
| D17 | App ID | **`dev.ilgax.crushmobile`** | 2026-12-03 |
| D18 | Libraries | **SSH:** JSch (mwiede fork). **HTTP/SSE:** OkHttp 5 + okhttp-sse. **JSON:** kotlinx.serialization. **API code:** hybrid (models generated from Crush's Go `internal/proto` types, see D20; SSE events hand-written). **DI:** Hilt. | 2026-12-03 |
| D19 | Terminal tab | **Yes, early** (first version). It shows the real Crush TUI over an SSH PTY channel, rendered with Termux's `terminal-emulator`/`terminal-view` libraries (Apache-2.0, a library dependency, not a fork). | 2026-12-03 |
| D20 | API model source | **Generate Kotlin data classes from Crush's Go `internal/proto` structs** at the pinned tag, using a small Go generator in the repo. Reason: the `openapi.json` of the pinned tag (v0.105.0: OpenAPI 3.2.1) has no `components`, inlines and duplicates every schema, omits the `/v1` prefix and contradicts the docs in places (e.g. marks `id` required on create-workspace). The spec is still used in tests to check route coverage. | 2026-12-03 |
| D13 | Shizuku | **Optional add-on**, auto-detected. If it's running, offer "Make Crush reliable" (phantom-process limit, battery whitelist for our app + Termux, permission grants). Otherwise show a manual guide. | 2026-12-03 |
| D21 | Agent init | **The client inits the agent automatically** (`POST /agent/init`, `interactive: true`) after the event stream attaches, again after the workspace is re-opened, and after a reconnect that finds `is_ready=false`. Configurable (`AgentInit`: Interactive / NonInteractive / None). Reason: v0.105.0 no longer builds the agent at workspace open. Init is idempotent on the server (an existing agent is kept, only its models/tools are refreshed), and a failure (e.g. no provider configured yet) does not fail `open()`. | 2026-12-04 |
| D22 | 404 handling | **Split.** `WorkspaceNotFoundException` only for a 404 on a workspace-scoped route whose message is `workspace not found` (this alone triggers re-open); every other 404 (unknown LSP client, unknown path) is `NotFoundException(route, message)`. Reason: v0.105.0 reuses 404 for "LSP client not found" and plain-text unknown paths, which must not make the client re-open a healthy workspace. | 2026-12-04 |
| D23 | SSH host keys | **Trust on first use, with a prompt**: unknown host -> ask the user (SHA256 fingerprint) and remember; known and matching -> accept; **changed key -> hard fail** (`HostKeyChangedException`), never a prompt. Strict `KnownHostsVerifier` stays for pre-provisioned setups. | 2026-12-04 |
| D24 | SSH password login | **Fallback after the key** (`publickey, keyboard-interactive, password`), the password comes from a `PasswordProvider` callback (null = cancel), asked lazily and at most once per connection attempt. Whether and how it is stored is decided in the UI phase. | 2026-12-04 |
| D25 | targetSdk | **37** (latest stable platform installed; compileSdk 37.1, minSdk 29). Edge-to-edge is handled in the skeleton (`enableEdgeToEdge()` + safe-drawing insets). | 2026-12-04 |
| D26 | Theme | **Follow Crush's theme.** Crush exposes no API for its own theme (`/theme` is host -> Crush), so the app carries the resolved palettes of the 7 built-in themes of the pinned Crush (charmtone-panther, gruvbox-dark, keanu, rose-pine, rose-pine-moon, rose-pine-dawn, kitt; alias `charmtone` = charmtone-panther), generated by `tools/themegen` (runs `ExportResolvedPalette` inside a scratch copy of the Crush tree). `options.tui.active_theme` from the workspace config (open-workspace response or `GET /v1/workspaces/{id}/config`) picks the palette for a Material 3 color scheme; unknown or missing = charmtone-panther, which is also used before a workspace is open. | 2026-12-04 |
| D27 | Navigation | **Chat + drawer.** The drawer lists connections -> workspaces -> sessions, "new session" and settings. The main screen is the chat; each connection also has a Terminal tab/toggle. | 2026-12-04 |
| D28 | First target | **Remote SSH (R-A) and local Termux (L2) together.** R-A tunnels to the `crush server` unix socket and starts it over SSH when it is not running. | 2026-12-04 |
| D29 | SSH keys | **Local Termux:** an app-generated Android Keystore key (non-exportable; Ed25519 where the Keystore supports it, else ECDSA P-256, see D60) signing through a custom JSch `Identity`. **Remote servers:** either an imported OpenSSH key (ed25519/rsa/ecdsa, optional passphrase, stored encrypted with a Keystore AES-GCM key) or the app's Keystore key, chosen per server. The app public key is shown in OpenSSH format with copy/share. | 2026-12-04 |
| D30 | Passwords | When SSH password / keyboard-interactive is needed the app **prompts each time** with a "Remember" checkbox. Remembered passwords are encrypted with a Keystore AES-GCM key and can be forgotten in settings. (Completes D24.) | 2026-12-04 |
| D31 | Chat Markdown | **mikepenz multiplatform-markdown-renderer** (m3 variant, plus its code-highlighting add-on), styled with the Crush palette. | 2026-12-04 |
| D32 | Termux sshd forwarding | The app's own Termux sshd uses **`AllowTcpForwarding local`** (not `no`): OpenSSH also applies `AllowTcpForwarding` to `direct-streamlocal`, so `no` blocks the unix-socket forward to `crush server`, and `PermitOpen none` would too. Risk is small: only the app's Keystore key can log in and sshd listens on 127.0.0.1 only. Re-running setup restarts the app's sshd when its config changed. | 2026-12-04 |
| D33 | Stale vs refused socket | sshd answers a refused unix-socket forward and a dead socket with the same SSH failure code (connect failed), so the launcher cannot tell them apart from the channel. When the socket exists but the health check fails, it scans `/proc/*/cmdline` over SSH for a live `crush server --host unix://<sock>`: if one exists the socket is never deleted and the user gets a clear "can't reach the socket" error (forwarding refused or Crush not answering); if none exists the socket is stale and the server is restarted. | 2026-12-04 |
| D34 | Termux setup upkeep | The app keeps its Termux setup current by itself. `startServices` stamps `~/.crush-mobile/setup.version` (`TermuxScripts.SETUP_VERSION`, bumped whenever a script or the sshd config changes) and the app remembers the last applied `versionCode:setup:crush` key. Before connecting the Termux profile, a changed key triggers a probe and, if needed, a quiet re-run of only the config and service steps (plus the Crush install when the pinned version differs; never the package install), shown as "Updating Termux setup". A connect that fails with a network, channel-open, unreachable-socket or start error gets one forced re-apply and a retry. `startServices` also stops stray `crush server` processes of our socket. | 2026-12-04 |
| D35 | Local crash reports | An uncaught-exception handler in the Application writes the stack trace, app version, device model, Android version and ABIs to `filesDir/crash/last-crash.txt` (then chains to the previous handler). The next launch shows "The app crashed last time" with Copy, Share and Dismiss. Nothing is sent anywhere automatically; the user decides whether to share the report. | 2026-12-04 |
| D36 | Default project folder | The open-a-folder field and the drawer's "Open folder" dialog start with a default so the user can just press Open. The defaults are settings (DataStore, edited in Settings, applying to every connection of that kind): "Termux default folder" `~/projects` and "SSH default folder" `~`. `~` forms are expanded to an absolute path on the server before the workspace is opened, since the API needs absolute paths; any other path can still be typed. A missing folder is created with `mkdir -p` silently on Termux; on an SSH server the app first asks "Create <absolute path> on <server>?" (Create / Cancel, Cancel leaves the user on the folder screen), for any path typed there, not only the default. | 2026-12-04 |
| D37 | Native Charm Hyper sign-in, Prism by default | The "Crush has no model provider yet" card has a primary "Use Prism (Charm Hyper)" button (Retry and Open terminal stay as secondary). The app runs Hyper's OAuth device flow itself, mirroring Crush v0.105.0 `internal/oauth/hyper/device.go` and `internal/ui/dialog/oauth_hyper.go`: `POST {BaseURL}/device/auth` (`{"device_name":"Crush (<device>)"}`), `GET {BaseURL}/device/auth/{device_code}` every 5 s with `x-crush-id` until `refresh_token` (`authorization_pending` continues, any other error fails with its `error_description`, expiry from `expires_in`), `POST /token/exchange`, `POST /token/introspect` (must be `active`); `BaseURL` is `https://hyper.charm.land`. These calls go phone to Hyper with OkHttp. The credential then goes to the Crush server exactly as the TUI saves it (`SetProviderAPIKey(ScopeGlobal, "hyper", *oauth.Token)`) through `POST /v1/workspaces/{id}/config/provider-key` (`kind: "oauth"`, `scope: 0`), so it lands in the global config of the machine running Crush (Termux or remote) and the TUI there works too; no config file is written over SSH. Then `POST .../config/model` selects `hyper/prism` as large (and `hyper/prism-flash` as small when none is set, as `handleSelectModel` does), then `POST .../agent/init`. The sheet shows the big user code with Copy, Open browser, a spinner with expiry countdown and Cancel; success leaves a ready chat. `config/refresh-oauth` is wrapped in `CrushApi` but not called by the flow (the server refreshes tokens itself). Device-flow client is unit-tested against a local HTTP server answering with Crush's shapes. | 2026-12-04 |
| D38 | Chat/Terminal switch without tick | The segmented switch in the top bar shows the selected segment by colour only: no check icon (`icon = {}`), labels centred with even padding. | 2026-12-04 |
| D39 | Configure Crush from the app: full schema coverage | Every option in Crush v0.105.0's config JSON schema (35 `$defs`, 205 leaf settings) is configurable in the app. The screens are hand-designed (grouping, labels, friendly controls), not generated forms; the schema is the source of truth for what must be covered and for types, enums, defaults, min/max and descriptions. `schema.json` is committed as a test resource and `tools/schemagen/gen.py` generates `ConfigSchema.kt` (GENERATED v0.105.0 header). `SettingsCatalog` is the UI's registry of the schema paths each screen covers (`*` = map key, `[]` = array element); a coverage test fails for any schema path with no UI entry, so a moved pin surfaces new options as test failures. Free-form sub-objects (`extra_body`, `provider_options`, `env`, `headers`, `init_options`, ...) are covered by a key/value or JSON editor. | 2026-12-04 |
| D40 | Settings scope | Each change is saved with a Global / This project switch shown on every settings screen: `ScopeGlobal` (0, the data config) or `ScopeWorkspace` (1, `.crush/crush.json`), sent as `scope` on `config/set`, `config/remove`, `config/model` and `config/provider-key`. The API only returns the merged config (`GET config`), so the shown value is the merged one and the app cannot tell which scope it came from. After each write the config is fetched again; Crush errors are shown inline. Input is validated against the schema (type, enum, min/max) before sending. | 2026-12-04 |
| D41 | Configuration areas and design | Four areas as screens under Settings > "Crush" (for the current connection and workspace): Models & providers (large/small model pickers, reasoning/think and per-model options, custom providers, API keys, Hyper sign-in/out, Copilot import), Permissions (mode, allowed tools, command lists, tool options), MCP & skills (server list with live state, add/edit/remove, OAuth, refresh, Docker MCP; skills enable/disable and paths), Options & LSP (every Options/TUI/Attribution/Experimental/Completions/Hooks/custom tool field, theme picker with palette preview, LSP list with state, start/stop, add/edit/remove). Material 3 with the Crush palette, list to detail navigation, search across all settings, schema descriptions as supporting text. Writes go through `config/set` / `config/remove`; settings that need an agent or LSP restart are marked and the restart is offered (`agent/update`, `lsps/stop` and `lsps/start`). | 2026-12-04 |
| D42 | Important settings first, the rest behind "Show more" | Each settings screen shows its important settings up front and everything else behind a "Show more" button that expands in place and keeps its state for the session. Search still finds every setting and auto-expands to show the match. Up front: Models & providers = large model, small model, reasoning effort, provider API keys, Hyper sign-in; Permissions = permission mode, allowed tools, allowed and blocked commands; MCP & skills = only the loaded MCP servers (running or connected per `mcp/states`) and the loaded skills (`GET skills`, the active ones: `skills/enabled` only lists per-repository enable overrides, so it cannot give the enabled set), with status; Options & LSP = context paths, "Auto-summarize" (the positive form of `disable_auto_summarize`), notifications, attribution, theme picker. Everything else (per-model sampling, custom provider headers and extra_body, tool options, safe_commands, adding or signing in MCP servers, refresh actions, Docker MCP, the LSP list, TUI details, experimental, hooks, custom tools, data directories, timeouts, debug) is behind Show more. Each registry entry carries its tier and a test pins the up-front set; the coverage test still requires every schema path to be reachable in either tier. | 2026-12-04 |
| D43 | Lists are saved per scope; each value shows where it comes from | The merged config (`GET config`) cannot say which file a value comes from, and writing a merged list to one scope would copy the other scope's entries into it. So the app reads each scope's own file, read-only, over the existing SSH connection (`sh -c` with `cat`; Termux is the same, through its sshd); a missing file is empty. The global path follows Crush's `GlobalConfigData`: `$CRUSH_GLOBAL_DATA/crush.json`, else `$XDG_DATA_HOME/crush/crush.json`, else `$HOME/.local/share/crush/crush.json`, taken from the environment of the running `crush server` (`/proc/<pid>/environ`, found by the launcher's socket scan), because that is what Crush itself resolved; with no such process the login shell's environment is used and `globalVerified` is false. The project file is `<Workspace.data_dir>/crush.json` (Crush's resolved data directory; `.crush` under the folder unless `data_dir` is set) rather than a hard-coded `<workspace>/.crush`. Rows show the merged value with a "Global" or "Project" badge (Project wins when both set it); list and map rows and the hook and model array editors show and write only the selected scope's own entries (a caption says how many come from the other scope), still written whole through `config/set`. Files are never written by the app. Files are read again when the screen opens and after every write. | 2026-12-04 |
| D44 | Permission modes stay as built | The default-mode config setting offers all four modes (normal, yolo, sysadmin, plan) and the live switch offers three (normal, yolo, sysadmin), as `permissions/mode` takes them. Recorded, no change. | 2026-12-04 |
| D45 | Restart Crush | A "Restart Crush" button appears in the restart bar for settings that only apply after Crush itself restarts (data directory, debug, env, experimental, pinentry and so on, `Restart.Crush`). It asks first and says that running sessions are interrupted. `ServerConnection.restartServer()` closes the open workspaces, stops the server and starts a fresh one over the same SSH session: on Termux with the `startServices` logic (stop `server.pid` and any other server of our socket, remove the socket, start and record the new pid), elsewhere with the launcher's `/proc` scan for our socket (TERM, then KILL after 5 s) and `ensureStarted`. The connection stays `Connected` while this runs so screens do not jump. The app then reopens the workspaces that were open and swaps the current one in place, so the settings screen carries on with the new session; a failure is shown in a dialog. | 2026-12-04 |
| D46 | Models page and scope switch wording | The Hyper card is titled "Charm Hyper". The "Import Copilot" button and its UI code are removed at the user's request; the `CrushApi.importCopilot` route and its route-coverage entry stay (it was never in the settings schema coverage, being an action). The Global option of the scope switch names the machine: "Global (this phone)" for the Termux profile and "Global (<connection name>)" for SSH profiles, names over 18 characters cut with an ellipsis, and the caption says "Saved in Crush's global config on <name>; applies to every project there." "This project" is unchanged. | 2026-12-04 |
| D47 | Confirm session deletion; short folder names in the drawer | Deleting a session asks first ("Are you sure?": Delete session "<title>"? Its messages are removed from Crush on <connection name>. This can't be undone.; Delete in the error colour, Cancel). The drawer's trash button is the only place a session can be deleted (no swipe, long-press or chat-screen action exists), so the one dialog covers all. Folder rows show the last path segment; when two open folders of a connection share a name, `FolderLabels` adds just enough parent segments to tell them apart ("work/app", "home/app"). Long-pressing a folder row opens a dialog with the full path and a Copy button. | 2026-12-04 |
| D48 | Settings live where they apply | Supersedes D40's in-screen Global / This project switch: the entry point decides the scope. **App settings** (drawer bottom) keep only app things: app key, known hosts, remembered passwords, default folders, appearance, the pinned Crush version, Shizuku. **Crush settings** (connection row menu) opens the four areas and search on ScopeGlobal of that machine, titled "Crush settings \u00b7 <connection>"; a connection that is not connected is offered a connect first. The API calls need a workspace: an open one of that connection, else its default folder is opened quietly (created silently on Termux; on SSH a missing default folder is an error asking the user to open a folder first, since folders on an SSH server are never created unasked). **Project settings** (folder row: menu button or long-press, together with "Copy path", which replaces the long-press path dialog of D47) opens the same areas on ScopeWorkspace of that folder, titled "Project settings \u00b7 <folder>"; origin badges (D43) still show values inherited from Global and lists show the scope's own entries. **Session settings** (session row menu, with Delete using the D47 confirm) is a screen with: rename (`PUT sessions/{sid}`, the current session sent back with the new title), model for this session and its reasoning effort (`agent/sessions/{sid}/model`, shown from `GET agent/sessions/{sid}` `model_cfg`), summarize (`agent/sessions/{sid}/summarize`, disabled while busy), a note for the next prompt (`agent/sessions/{sid}/notes`), auto-approve permissions for the session (`sessions/{sid}/auto-approve`, confirmed first because the API has no undo), and delete. The caption of a settings screen names the machine or folder. Restart bar, Show more tiers, search and coverage tests are unchanged; after Restart Crush the settings screen reopens its workspace on the new server. | 2026-12-04 |
| D49 | Chat top bar | The top bar shows the current session's title in large type ("New session" before a session exists) and, below it in grey, "<folder> \u00b7 <connection name>" with the folder name from `FolderLabels` (D47). Both lines are one line with an ellipsis. The title is read from the workspace's live session list, so Crush's auto-title and a rename in Session settings show at once. Without an open workspace the bar shows the connection name. The Chat / Terminal pill (D38) is replaced by two 48dp icon buttons, a chat bubble and a terminal window, the selected one on a tonal (secondary container) circle in the Crush palette, with content descriptions "Chat" and "Terminal" and long-press tooltips; the icons are drawn as vectors because only the core icon set is a dependency. The title and subtitle get the freed width. | 2026-12-04 |
| D50 | Context ring and multi-select (ideas from opencode's app) | Rule from the user: adopt nothing that plain Crush does not already have; the chat transcript stays as it is. Two patterns were liked in opencode's Android app and are written here from scratch: the ideas are inspired by it, no code, constants or structure were taken. **Context ring:** the chat top bar ends with a \u22ee button after the Chat/Terminal switcher, with a thin ring around it showing how full the session's context window is (neutral, orange from 80%, red from 95%; hidden with no session or an unknown window). The percentage is the Crush TUI's own: `(session.CompletionTokens + session.PromptTokens) / contextWindow * 100` cut to a whole number, with a `~` when `EstimatedUsage` (`internal/ui/model/header.go`, v0.105.0), where the window is the session's model (`GET agent/sessions/{sid}` `model.context_window`, so a pinned model counts). Token counts come from the live session events. Content description "Session menu, context N% full"; the menu is the drawer's session menu (Session settings, Delete with the D47 confirm). **Multi-select:** long-press a session row in the drawer (haptic tap) to start selecting, taps toggle, the drawer header turns into "N selected" with an exit button and Delete; Back leaves the mode. Delete is the only action (Crush has no read, archive or pin), asks once ("Delete N sessions? ...") and deletes in turn, listing any that failed. No swipe actions. | 2026-12-05 |
| D51 | Guiding rule | Crush decides WHAT the app does; opencode's official Android app only inspires HOW it looks and works on a phone. Ideas only: no code is copied and its source is not opened. No feature that plain Crush lacks. Notifications are out of scope for now. Crush TUI parity is built in three phases with an APK after each. | 2026-12-05 |
| D52 | Phase 1 of TUI parity | (1) **Queue**: Send stays while a run is active and queues the prompt (POST agent, as the TUI); Stop sits beside Send (a second button is clearer than a long-press). A pill "N queued" above the composer opens a sheet listing `prompts/list` with "Clear queue" (`prompts/clear`); the pill counts `prompts/queued` plus prompts just sent. Stop mirrors Esc: with queued prompts the first press clears the queue, otherwise the first press arms a cancel (2 s, shown as "Tap Stop again") and the second cancels the run. (2) **Passphrase and SSH prompts**: a masked dialog for GPG passphrase or PIN and for SSH password, passphrase, PIN and yes/no confirmations (`pinentry/answer|cancel`, `ssh/answer|cancel`); the secret lives in composition state only, never saved, restored or logged. An SSH touch prompt shows as a banner hint; the GPG touch-pending state has no event on the wire, so no hint there (deviation). (3) **Permissions and questions**: per-tool bodies (bash, edit, write, multiedit, replace_symbol, download, fetch, agentic_fetch, view, ls, MCP params); commands and long values show two lines that expand; diffs open full screen; multiedit shows one diff as the TUI; buttons are 48dp with 8dp radius, stacked on a phone, keeping Crush's three actions (allow, allow for session, deny). Questions show label, choice descriptions, "Other" fill-in on choice types, notes (per choice and `_question`, sent as `notes` and `fill_in_text`) and a review step when there are several questions or a confirm title. (4) **Todos**: the `todos` tool call renders as a checklist card; a "To-Do c/t" pill (Crush's wording) shows only while a todo is unfinished and opens the list, kept live from session events. (5) **Copy and history**: long-press a message for Copy or Select text; copy buttons on code blocks and tool output; prompt history from the composer's history button as a sheet (This session / All sessions, newest first, 200 max; `messages/user`), picking one fills the box (a sheet is clearer than a swipe). | 2026-12-05 |
| D53 | Phase 2 of TUI parity | (1) **Attachments**: a + button in the composer (rotates to a cross while open) opens a non-focusable menu, so the keyboard stays up: Camera, Photos, Files (plus Paste image while the clipboard holds one; images from the keyboard arrive through the field's content receiver). No share-sheet entry (the user excluded it). A paste past 10 lines or with a line over 1000 bytes becomes `paste_N.txt` (the TUI's `pasteIdx` numbering; a paste over 5 MB is refused), detected as a single inserted block of 20+ characters because Android gives an app no paste event. Chips above the field show name or thumbnail with remove; sent images show as thumbnails (tap for full size). The TUI's checks are mirrored: 5 MB per file, no image without vision and no audio without audio (an unknown model counts as unsupported, as in the TUI), at most `max_attachments` of the model's catalog entry, and a prompt needs text or a text attachment. Wire form as the TUI: `AgentMessage.attachments` with name as `file_path` and `file_name`, MIME type, bytes base64 in `content`. Deviation: a photo that is not JPEG or PNG, or is over 5 MB, is re-encoded to a JPEG that fits instead of being refused, because phone photos are often HEIC or large. (2) **Tool cards**: per-tool bodies as the TUI: `view` with line numbers and syntax colours, grep as files with their matching lines and glob as a path list (the TUI shows plain text; lists read better on a phone), ls tree, fetch, web_fetch, web_search, agentic_fetch and download with their URL, format and result, bash with description, cwd hint, background and auto-background flags and output, job_output, job_kill and job_list, the question tool's answers, LSP and MCP calls as parameters plus a generic result (JSON pretty, a diff as a diff, markdown as markdown), images returned by tools, hook lines from `metadata.hook`, an elapsed timer from `started_at_ms` while a call runs and its duration after, a footer "model via provider in Ns" under a finished reply and REFUSED and TRUNCATED notices with the TUI's text. Diffs get syntax colours per line (first 600 lines) from the same highlighter as code blocks. (3) **Sub-agents**: the child session (`messageId$$toolCallId`) is read level by level on load and kept live from `message` events, so agent, agent_dispatch and agentic_fetch cards show the sub-agent's tools as they run; a tap on the card pushes a page with the child transcript and Back. A dispatch is running until a report with the server's name for it (the result's `label`, which differs from the asked-for label) lands; reports show as cards (job reports as shell output). Pills above the composer: "N sub-agents running" (opens the list), "N jobs running" (`jobs/running`, refreshed on run end and on bash and job tool results). (4) **Modified files**: from `sessions/{sid}/history`, first against latest version of each path with the TUI's rules (unchanged files left out, newest first), kept live from `file` events; a sheet with +/- per file opens each file's diff full screen; reachable from the session menu and a "N files changed" pill. `filetracker/files` lists files that were read, not changed, so it is not used. **The user approved the three deviations of this phase**: re-encoding photos to JPEG, grep and glob results as lists, and the paste heuristic. | 2026-12-05 |
| D54 | Phase 3 of TUI parity | (1) **Modes**: a chip above the composer shows the TUI's badge (PLAN MODE in the plan colour, YOLO MODE in the yolo colour, SYSADMIN MODE in the destructive colour; precedence plan, sysadmin, yolo) or a quiet "Code"; tapping it opens a menu with Code, Plan, Yolo and Sysadmin and the TUI's banner copy. Behaviour follows `ui.go`: plan is `POST agent/main` "plan" followed by `agent/update`, and the mode changes only after both succeed; yolo and sysadmin toggle `permissions/mode` (back to normal when already active); yolo while planning sets yolo and returns to the coder; switching the input mode is refused while a run is active ("Agent is busy, please wait before switching input mode..."). The permission mode is live from `permission_mode_changed`; the main agent is read from `GET agent` on open, after each run and on reconnect and adopted when another client changed it. Plan mode belongs to a session: opening another session returns to the default (`options.default_mode` plan or code) unless the mode was adopted from another client or a run is active. Plan handoff: a clean, uncancelled plan-mode run of this session whose text has the plan-ready marker on a line of its own (backticks and spaces tolerated) opens a card "Ready to start coding?" with Start coding, Yolo coding and Revise plan. Start and Yolo set yolo literally (on or off), clear the pending plan, switch to the coder and send the hidden message "Implement the plan." (`hidden_user_message`); Revise asks "What should change?" and sends the feedback as a normal message; the close button keeps the pending plan and a "Plan ready" pill reopens it. (2) **Slash commands and init**: `/` at the start of an empty composer (a slash with no whitespace yet) opens a list above it, filtered fuzzily like the TUI's palette: New Session, Switch Model (opens the session's model settings, the app's equivalent), Summarize Session, Enable or Disable Thinking Mode (only for a model that thinks without effort levels, as the TUI; writes `models.large.think` as the Models page does), Plan Mode, Toggle Yolo Mode, Toggle Sysadmin Mode, Initialize Project, then user-invocable skills (`skills`; picking one attaches its body from `skills/read` as a markdown attachment, as `attachSkill`; the server sends the body base64 encoded) and MCP prompts (`mcp/prompts`; one with arguments opens a form with required fields marked and the TUI's "Required argument 'x' is missing." warning, then `mcp/get-prompt` and the text is sent). On opening a folder `project/needs-init` is checked (an empty folder is never offered); if needed a dialog asks "Would you like to initialize this project?" with the TUI's wording and Yep! or Nope; Yep creates a new session, sends the `project/init-prompt` text and marks the project (`project/init`), Nope only marks it. User and project custom markdown commands are TUI-only and were skipped; reading them over the D43 SSH read is possible but not done, pending the coordinator's decision. (3) **Session search**: a field above the drawer's session list filters by title with the same fuzzy match as the TUI's session picker. (4) **Update notice**: `update_available` shows as a dismissible info banner with the TUI's wording ("Crush update available: vX -> vY." or the development-version text), separate from the pinned-version warning. Deviations: the thinking toggle uses the Models page's catalog flag for "can reason", which approximates the TUI's check; the TUI's shift+tab cycle is a menu, not a gesture; the notice for a mode switch is a banner that clears after six seconds instead of a status-bar toast. | 2026-12-05 |
| D55 | Custom markdown commands | Supersedes the D54 decision to skip them. Crush v0.105.0 loads them in `internal/commands/commands.go` (`buildCommandSources`), in this order: `$XDG_CONFIG_HOME/crush/commands` (else `$HOME/.config/crush/commands`), `$HOME/.crush/commands`, both prefixed `user:`, then `<data_dir>/commands` prefixed `project:`; nothing is loaded for a `CRUSH_CLEAN` server. Every `.md` file (any case) under them is a command, walked in lexical directory order; unreadable files are skipped. The id and label is the prefix plus the path parts joined with `:`, the last without its extension (`user:team:review`). Arguments are the distinct `$NAME` placeholders (a capital, then capitals, digits and underscores) in order of appearance, all required. Running one with placeholders opens the argument form (title "Custom Command Arguments"), then every `$NAME` is replaced by its value and the text is sent as a normal message; one without placeholders is sent as the file is. The app reads the directories read-only over the connection's SSH, as D43 does for config files, with HOME, XDG_CONFIG_HOME and CRUSH_CLEAN taken from the environment of the running `crush server` (`/proc/<pid>/environ`; the login shell's when there is none) and the project directory from `Workspace.data_dir`; one remote script lists and base64-encodes the files. Files that cannot be read are skipped without a message (a debug-level log only). The `/` list now shows the TUI's tabs as headers (System; User, which is commands first and then skills; MCP), and tags rows by group while a filter is typed. Deviation: Go replaces placeholders in random map order, so a name that begins another (`$FOO`, `$FOOBAR`) is unpredictable there; the app replaces longer names first. | 2026-12-05 |
| D56 | Shizuku skill for Crush in Termux | Crush in Termux can look at and control the phone through Shizuku's `rish` (ADB `shell` user). Approach chosen after comparing skill+rish, a Termux MCP, an app-hosted MCP (Shizuku or Accessibility), wireless ADB and Termux:API: remote use is not needed, so a **skill** is enough. No tool restrictions: the skill covers Look (screenshot, UI tree, apps, device info, logcat) and Act (tap, swipe, type, keys, open apps/URLs/intents) and allows any other `rish -c` command; Crush's own per-command permission prompt applies. rish itself is set up with Shizuku's own in-app guide for terminal apps (not bundled, not installed by us). App settings › Shizuku has a switch that installs/removes `${XDG_CONFIG_HOME:-~/.config}/crush/skills/shizuku/SKILL.md` in Termux via RUN_COMMAND (only a file with our marker is removed), a rish status line, "Check rish" (`rish -c id`), and Open/Get Shizuku. Skills load when a folder opens, so open folders need Restart Crush. D13's "Make Crush reliable" stays open. | 2026-12-06 |
| D57 | Visual refresh: modern, still Crush | Whole-app visual pass inspired by opencode's Android app (ideas only, D51), keeping Crush's palette (D26). Lists and settings are grouped rounded cards (surfaceContainer, 20dp) under mono small-caps headers, rows with leading icon and trailing value, chevron or switch. Crush feeling: monospace for headers, badges, chips, model names, paths and tool names (body text stays sans); the Charm gradient (palette primary to secondary) on the main button (Send, Save, Allow, empty-state actions) and the CRUSH wordmark; Crush's diagonal stripes under the drawer header and in empty states. Subtle motion: pulsing dots instead of spinners for running items, animated expand and collapse, haptics on send, stop, permission decisions, toggles and confirmed deletes. The chat transcript gets visual polish only (shapes, spacing, mono labels), with unchanged content and behaviour. Active mode chips keep their Crush mode colours (confirmed by the user). SSH servers in the drawer use a hand-drawn server-rack icon. User-visible text says "device", not "phone" (existing profile names are not renamed). | 2026-12-07 |
| D58 | Reliability: network, outbox, drafts, offline copies | (1) **Network**: `NetworkMonitor` (ConnectivityManager default-network callback; available + network id). Offline pauses reconnecting without burning the backoff; a return or a changed default network drops the SSH session when the id changed (once per change) and reconnects at once with the backoff reset (`ReconnectGate`, `NetworkReconnectPolicy`). On app start (ProcessLifecycleOwner) each connection runs a `health` check with a 4 s timeout; a failure drops the SSH session and forces a reconnect. Chips read "offline" or a pulsing "reconnecting". (2) **Outbox**: while the workspace connection is not Connected, or when a send fails with a transport error, or while earlier prompts of the session wait, the prompt (text, attachments, hidden flag, session) is kept in a file store per connection and workspace, shown as a pending bubble ("waiting to send", cancel). When connected and the agent is ready the items go out one at a time in order through `sendPrompt` (the item id is the run id) and are removed only after the server accepted them; a refusal or a gone session marks the item failed (Retry, Cancel) and holds back later prompts of that session; a conflict or transport error just waits. (3) **Drafts**: text and attachments per connection, workspace and session ("new" for a session not created yet), saved 500 ms after the last change and when leaving, restored on opening, cleared on send; bytes are files in the cache dir. (4) **Offline copies**: the session list and the transcripts of the 20 most recently opened sessions per connection are written as JSON (debounced, after loads and finished runs) and shown read-only while connecting or opening; prompts typed there go to the outbox. There is no setting to clear them. | 2026-12-07 |
| D59 | Session status dots, model recents | (1) **Dots** on drawer session rows, colours from the Crush palette: working = green (`success`, pulsing), needs you = yellow (`warning`), unread = blue (`info`); precedence needs you > working > unread; content descriptions "Working", "Needs you", "Unread". The chat top bar's menu button gets a dot when another session of the open folder needs you (yellow), else when another is unread (blue). What Crush sends (v0.105.0, `internal/server/events.go`): session, message and `run_complete` events reach every client; permission and question requests and notifications are scoped to the session the client reports with `current-session` (none for a client on no session), so another session's prompt is never seen and no endpoint lists pending prompts; pinentry and SSH prompts are not scoped and have no session id; session events carry no `is_busy` (only `GET sessions` and `agent/sessions/{sid}` do). So: **working** from the session list (`is_busy`) on open, on Reconnected, after each run completion and every 5 s while the drawer is open, plus assistant messages without a finish part and `run_complete` between refreshes; **needs you** from permission, question and credential prompts seen while the session was on screen (kept when the user leaves it, dropped on run completion, on Reconnected, and when the session is opened again, because the server re-sends what is still pending); a prompt raised in a session that is not on screen stays invisible until it is opened (a Crush limit). A credential prompt counts for the session on screen. **Unread** is device-only: per connection, workspace and session the session's `updated_at` as of the last time it was on screen is stored (`SeenStore`, `FileSeenStore` JSON under files/seen); a session is unread when its `updated_at` is newer and it is not the one on screen; a session never opened on this device has no baseline and shows none. Only the open folder of a connected connection has live dots. State logic is `SessionStatusTracker` in core/domain with unit tests. Session events no longer reset the busy flag of the list. (2) **Model recents**: Crush keeps `recent_models` (`large`/`small`, up to 5, most recent first) in its config and updates it in `UpdatePreferredModel` (POST `config/model`), which also publishes `config_changed`; `GET config` returns it. The model picker dialog (Models page large and small, and Session settings, which the chat's switch-model command opens) shows a mono "Recent" group above "All" with the entries still offered by the providers; the app stores nothing and has no favourites. Pinning a session's model (`agent/sessions/{sid}/model`) does not touch recents in Crush (the TUI also sets the preferred model), so Session settings only shows what Crush has. | 2026-12-07 |
| D60 | App key is Ed25519 where possible | Amends D29. `KeystoreAppKey` generates an **Ed25519** key (`ECGenParameterSpec("ed25519")`, digest NONE) when the Keystore supports it (Android 13+ with KeyMint v2), signing through `Ed25519Identity` (RFC 8709). Otherwise (older Android, or the attempt fails) it falls back to the earlier ECDSA P-256 key. A key already under the alias is kept: no migration; "Regenerate" prefers Ed25519. StrongBox does not list Curve25519, so it is not used. | 2026-12-09 |
| D61 | CI and APK distribution | GitHub Actions: every push and PR runs unit tests (`./gradlew test`; the real-Crush integration tests skip without `-PcrushBin`/`CRUSH_BIN`) and `:app:assembleDebug`. Every push to `master` replaces a rolling `nightly` pre-release carrying the debug APK, with `versionName` `0.<minor of the latest vX.Y.Z tag>.<commits since that tag>` (`0.0.<commits>` before any tag). A `vX.Y.Z` tag builds `assembleRelease` and publishes a GitHub Release with the APK, `versionName` = the tag without `v`. The signing keystore lives only in the repo secret `ANDROID_KEYSTORE_BASE64` (PKCS12, store and key password `android`, alias `crushmobile`) and is never committed; without it (fork PRs, local builds) debug uses the normal debug key and release stays unsigned, and the nightly and release jobs fail. `versionCode` is the git commit count (`-PversionCode` overrides), so nightly and release builds are one app that installs over itself in order. | 2026-12-09 |
| D62 | Crush pin v1.0.0 | Supersedes D16: pinned to **v1.0.0** (2026-12-11). `Proto.kt`, `ConfigSchema.kt`, `CrushThemes.kt` and the test resources `openapi.json` and `crush-config-schema.json` regenerated from the tag. App-visible API changes, all additive for the routes the app uses: `ToolResult.outcome`, `POST .../summarize` takes an optional body and may answer 400, `coreutils` defaults to `turtle` (was `auto`), eight new config options (auto-summarize threshold, `compaction.*`, `save_plans`, `tui.key_glyphs`, `tui.timestamps`, `providers.*.session_affinity_header`). The new `terminal_call` event is sent only to clients that opt in with `terminal_host=1`, which the app does only for D66. |
| D63 | v1.0.0 features | **Summarize**: the session menu gets "Summarize…" (optional instructions, "Preview first") and "Undo summarize". `POST .../summarize` takes `{"instructions"}` (blank sends no body); the preview is `POST .../summarize/preview` (answers a checkpoint the session has not adopted), Keep = `POST .../summarize/preview/accept` with the preview JSON sent back unchanged (`SummaryPreview` keeps the raw object, so unknown fields survive), Discard = `DELETE .../summarize/preview/{cid}` (also when the dialog is dismissed; the server refuses a checkpoint already in use); an empty `checkpoint_id` means nothing to summarize. `DELETE .../summarize` restores the messages the latest checkpoint replaced and fails with "this session has no compaction to undo" when `summary_message_id` is empty, which is also when the menu shows the item. A busy session answers 500 "session is currently processing another request", shown as "Agent is busy, please wait before summarizing session...". Summarize and preview calls get a 10 minute read timeout (the checkpoint is written before the answer). The `/summarize` command and the Session settings button stay direct. **Chat**: the reply footer adds the TUI's "• 14:05" (completion time; device 12 or 24 hour clock, date added on another day, hidden when `options.tui.timestamps` is `off`); tool results with `outcome` denied, cancelled or interrupted (older messages: the TUI's text match) are a warning (WARN tag and short text in the palette's warning colour, no red); `agent_event` `summarize` notifications (`progress`, `done`) show a pill with the progress and "Hang on..." in the composer until `done`, whose progress is shown as the toast; the mode menu tags the default mode and offers "Set default" (`options.default_mode`, global scope through the settings controller, as the TUI), Sysadmin asks for a confirmation as the TUI's repeat-to-confirm; Plan mode replies are a card in the plan colour (open while streaming, "PLAN READY" after `<!-- CRUSH_PLAN_READY -->`) and the markers are stripped as `plan.StripMarkers` does (fence pair included). Crush saves ready plans to `.crush/plans/` but only logs the path (no event or field carries it), so the card shows no path. | 2026-12-11 |
| D64 | BouncyCastle for JSch | `org.bouncycastle:bcprov-jdk18on` is an `implementation` dependency of `core/transport`. JSch chooses its crypto classes with `JavaVersion.getVersion()` (multi-release jar); Android does not support multi-release jars, so it gets the Java 8 choices, the `bc` classes (Ed25519/Ed448, XDH, ML-KEM), which need BouncyCastle on the classpath. Without it ssh-ed25519 was marked unavailable and the client never sent a publickey request, so the app's Ed25519 Keystore key (D60) could not log in. `JschConfig` now forces those `bc` implementations (`ssh-ed25519`, `ssh-ed448`, `keypairgen.eddsa`, `xdh`, `mlkem768`, `mlkem1024`) on every platform, so JVM tests exercise what runs on the phone. Only the lightweight API (`org.bouncycastle.crypto.*`) is used; no JCA "BC" provider is registered (Android ships its own stripped BC). Fixes Ed25519 app keys, imported ed25519 keys and Ed25519 host keys, and enables curve25519 and post-quantum key exchange. | 2026-12-11 |
| D65 | Termux Crush updates | Fixes "Crush 1.0.0 is already installed" while the running server was still v0.105.0: installing a binary does not restart `crush server`. (1) The probe now also asks the **running server** for its version (`curl --unix-socket crush.sock /v1/version`, `server=`). Setup (`TermuxProvisioner`) and `TermuxSetupKeeper` run `restartServer` instead of `startServices` whenever they install a binary or the running server is not the pinned version (`SetupPlan.restartServer`); version matching is exact (`TermuxCrushUpdate.matches`). (2) On **Termux connections only** the version-mismatch warning is replaced by a banner "Crush vX is available for Termux (now vY)" with an **Update** button, shown when the running server or the installed binary differs from `CrushVersion.VERSION` (the binary is probed over SSH in the background after connecting). Update runs only on tap: it refuses while any session of the open workspaces is working (the restart stops turns), installs the pinned release (existing `installCrush`, checksum verified, download progress), restarts the server (D45 logic, workspaces reopened) and re-checks; progress and errors show in the banner. SSH servers keep the plain warning, no button. Crush's own `update_available` notice (D54) is unchanged. | 2026-12-11 |
| D66 | Terminal host | The app hosts Crush v1.0.0's agent **terminal** tool (supersedes the "app does not" of D62). **Where**: the PTY runs on the machine the SSH connection leads to (the remote server, or Termux through its own sshd): one exec channel with a pty on the existing SSH session (`SshTerminalLauncher`, `ptyType=xterm-256color`), in the workspace folder, `$SHELL -c <command>` (`-i` for an empty command), with `TERM=xterm-256color COLORTERM=truecolor CLICOLOR_FORCE=1 FORCE_COLOR=1 CRUSH=1 AGENT=crush AI_AGENT=crush`. The wrapper writes its process-group id to a temp file; kill is SIGKILL of that group over a second channel. **Protocol**: the event stream opens with `terminal_host=1` when the setting "Run the agent's terminals on this device" (default on, `TerminalSettings`) is on at the time the folder is opened; `terminal_call` events (`TerminalCall{id, session_id, tool_call_id, op, params}`) go to `WorkspaceSession`, which runs them in a `TerminalHost` and answers `POST /v1/workspaces/{id}/terminal/result?client_id=` with `{call_id, content, metadata, is_error}`; op `cancel` stops the in-flight call and answers nothing. The server half (block list, permission prompts with `TerminalPermissionsParams`, which client gets the call: the one whose current session is the chat) is unchanged, so the app keeps reporting the viewed session. **Host** (`core/domain/.../terminal`, a port of `internal/agent/tools/terminal.go` ExecTerminal and `internal/shell/interactive.go`): ops start/read/write/paste/kill/handover/take (+ `inspect`); one running session at a time; ids `%03X`; owner = chat session; the keyboard holder decides who may type (the agent needs `take`); start waits for the user by default (`wait` unset/true: until exit, handback to the agent, kill or 5 min) and `wait:false` drives from the agent; read `wait_seconds` (cap 300) and `wait_for` (50 ms poll, 30 s default); write settles 250 ms (cap 10 s); kill waits up to 5 s and returns scrollback + screen; result texts, geometry line, bell, alt-screen note and the `TerminalResponseMetadata` JSON (`action, session_id, command, working_dir, exited, exit_code, user_controlled`, omitempty) follow Go. Screen state comes from Termux's `terminal-emulator` (headless, one per session); sizes 80x24 until a view attaches, the agent-held session runs at window height with the panel showing the top (Crush's ghost fullscreen), a user-held one at the panel size. Keys are encoded as xterm (`TerminalKey`). **UI**: a dock above the composer (`TerminalDock`): command or program title, running or `exited N`, who holds the keyboard, TUI tag, give/take keyboard, End (kills; Dismiss when exited), chips to switch between several terminals, tap the header for fullscreen; read-only for the user while the agent holds the keyboard; while the user holds it, typing and long-press paste go to the PTY and the shared extra-keys row (`ExtraKeysRow`: Esc, Ctrl, Alt, Tab, arrows, Home/End, PgUp/PgDn; also used by the Terminal tab) is shown. Tool cards read "Terminal Start ID 001 run ..."; the permission sheet shows description, command and directory. The Terminal tab is separate and unchanged otherwise. **Not matched exactly**: the Go-side block list and permission checks stay in `crush server`; OSC 7 directories are reported as plain paths; a failing `cd` shows on the screen and ends the session with exit 1 instead of failing the start; an exit without a status (lost connection, signal) counts as 1, or 137 after a kill; the tool card shows the result text for every action when expanded (the TUI hides read/write bodies); mouse wheel left/right and events for programs without mouse tracking are ignored; an exited terminal stays in the panel until dismissed; the setting is read when a folder is opened, not live; one running terminal per workspace connection instead of per process. | 2026-12-11 |
| D67 | Steer or queue a prompt sent while the agent works | Crush v1.0.0 (`internal/agent/agent.go`, `drainQueueForStep`): a prompt sent to a busy session **without `run_id`** is folded into the running turn at its next step (steering; the server stores the model-only `<system_reminder>` note in the text part's `context`, apart from `text`, so the chat shows only the user's words), has no `run_complete` of its own, and runs as the next turn if the turn ends first; a prompt **with** `run_id` stays queued and runs as its own turn with its own `run_complete`. The TUI steers; the app always queued (D58). New app setting (Settings › "While the agent is working", DataStore, not Crush config): **Steer (add to the current turn)**, the default, or **Queue (run after it)**, the previous behaviour exactly. With Steer, a non-hidden prompt sent while the chat is busy (same `busy` flag as the composer) goes out without run id (`PromptDelivery`); it is not shown in the app's queue pill, and the server accepting it ends the send (nothing waits for a `run_complete`; the user message appears when the server publishes it). A transport failure files it in the outbox like any prompt, **with a run id** (a steered send has no id that makes a repeat safe), so that retry queues instead of steering. Prompts written to the outbox while offline or behind earlier waiting prompts, and replayed by the flusher, always use the run id (queue), whatever the setting. Hidden prompts (plan handoff) never steer. | 2026-12-11 |
| D68 | Local profile is named "This device" | The Termux profile's display name is "This device" (was "This device (Termux)"; amends the naming note of D57). Saved profiles with id `local-termux` and exactly the old name are renamed when profiles are loaded (`DataStoreProfileRepository`, written back on the next save); any other name the user chose is kept. Other "Termux" wording (setup, update notices) is unchanged. Also: the drawer's "Search sessions" field is not focusable until tapped, so opening the drawer no longer pops up the keyboard. | 2026-12-11 |
| D69 | Crush TUI logo as the wordmark | Amends D57's wordmark: the gradient "CRUSH" text is replaced by the Crush v1.0.0 terminal app's logo (`internal/ui/logo`), ported to Kotlin in `core/domain` (`CrushLogo`: letterforms C R U S H, stretch, compact and wide layout, `cachedRandN`; Crush only, no Hypercrush) and checked against rows the Go code produced (`logo/crush-v1.0.0-logo.txt`, every letter plain and stretched, compact, wide at several widths). Colours map as the TUI's `Logo` styles: stripes and version = palette primary, title gradient = secondary to primary (CIELAB blend as lipgloss `Blend1D`), "Charm™" = secondary, so every D26 theme follows. **Compact** (the sidebar logo; drawer header) shows the version line; **wide** (empty states) is cut to the available width like the TUI's `Width`, with the stripe fields either side. The version is the connected server's (`GET version`), omitted until connected. **Drawing**: each grid cell is a character, but the half blocks, full block and `╱` are drawn as shapes filling whole-pixel cells (cell 1:2) instead of font glyphs, since Android's monospace font does not guarantee these glyphs or their advance (gaps); the text cells ("Charm™", version) use the monospace font, one per cell. **Stretch**: as the TUI, one letter of the wide logo is stretched, picked once per app start (a cached random shared by the letter and its width, as in Go); Settings › Appearance › "Stretch a letter in the CRUSH logo" (default on, DataStore) turns it off; the compact logo never stretches. | 2026-12-11 |
| D70 | Drawer shows only the current folder | Amends the drawer layout of D27: the FOLDERS group no longer lists every recent folder with a ⋮ menu. It shows the open workspace as one row (same `FolderLabels` label) with a "Change folder" icon button (a down arrow) at the right; the button opens a menu of the recent folders (the current one checked) and "Open folder…" at the bottom. Long-pressing the row opens its menu (Project settings, Copy path); a plain tap does nothing. With no folder open on the connection, only the "Open folder…" button is shown. | 2026-12-11 |
| D71 | New session is created by the first send | Follows the Crush v1.0.0 TUI (`internal/ui/model/ui.go`): `newSession()` only clears to the landing state (no session); `ensureSession()` creates it, titled "New Session", when the first prompt is sent (`runShellCommandInternal` does the same for `!` commands; the app has no bang mode). "New session" (drawer, `/new`, the empty state) therefore opens `WorkspaceSession.openNewChat()`: a `ChatController` whose `sessionId` is null, so nothing exists on the server and leaving it (another session or folder, back, delete) leaves nothing behind; a workspace with no sessions opens in it too. The first `send` creates the session then sends (the server titles it from that first prompt as before); the app's selection follows (`ChatController.sessionId`). A failed creation shows the error as other send errors and hands the text and files back to the composer (`ChatState.unsent`). Session-only UI (menu, settings, terminal dock, Summarize) is hidden until a session exists; `/model` works in the landing state as in the TUI (`handleSelectModel` → `saveModelPick` with no session id): it writes only the global large model and updates the agent, and the session made by the first send starts on it (no per-session pin); mode switches, drafts (`DraftKey` "new") and slash commands work in the landing state. Offline: a first message sent while the link is down is filed in the outbox under `ChatOutbox.NEW`; the flush creates one session for those items, rewrites them to its id durably (`OutboxStore.bindNew`) before sending, so a retry after a drop or restart reuses it and never makes a second session, sends them in order, and the open landing chat moves into it (`createdByOutbox`). `initializeProject()` still creates and sends at once. | 2026-12-11 |
| D72 | rish installable from Downloads; Open Shizuku removed | Amends D56. rish is no longer "not installed by us": when the Shizuku status says `not found`, app settings › Shizuku shows "Install rish from Downloads". The user first exports `rish` and `rish_shizuku.dex` from Shizuku ("Use Shizuku in terminal apps" › Export files) to a folder named `rish` inside Downloads (Download/rish; Android's folder picker cannot choose the Downloads root itself); the button runs `ShizukuSkill.installRish` in Termux, which searches `~/storage/downloads` (or `/storage/emulated/0/Download`) for `rish/` holding both files and, if absent, falls back to any subfolder (3 levels) with both, taking the most recently modified pair, copies them to `$PREFIX/bin` (overwriting), `chmod 700 rish` and `chmod 400 rish_shizuku.dex` (rish requires a non-writable dex on Android 14+), then the app re-probes and runs `rish -c id`. Without storage access it runs `termux-setup-storage` (Android shows the permission prompt) and tells the user to grant it and tap again; missing files give a message to export them into Download/rish first. The rish script is not edited; `RISH_APPLICATION_ID=com.termux` is set when invoking it, as before. The "Open Shizuku" row is removed; "Get Shizuku" (https://shizuku.rikka.app/) shows only when the Shizuku package is not installed. | 2026-12-11 |
| D73 | Session details drawer | The right-side drawer is the app's version of the TUI sidebar (`internal/ui/model/sidebar.go`). Opened from the top-right button (the context ring stays) and by a right-edge swipe, on the Chat tab only. Contents in the TUI's order: title, folder and branch, model with provider and reasoning, context % with tokens and cost, sub-agents and jobs, modified files with +/-, LSPs with counts, MCP, skills; below them the actions moved from the old ⋮ menu (Session settings, Summarize…, Undo summarize). Deleting a session stays in the left drawer (D47). Live status comes from the lsp, mcp and skills events plus re-reads; the git branch is polled every 5 s (30 s when backgrounded). The top bar reads "folder · branch · connection" plus E<n>, the sum of all diagnostics as the TUI's `lspErrorCount`. The composer model line carries the reasoning label; the to-do pill shows the active form with a spinner. **Deviations**: the reasoning label comes from the session's model; no built-in skills are listed; sub-agent rows are read-only. | 2026-12-11 |
| D74 | Hyper credits and provider usage meters | Mirrors the TUI header and sidebar (`header.go`, `common.ModelInfo`). Both are **direct calls from the client** in Crush (no server route), so the phone makes them too (`core/domain/.../usage`): Hyper `GET https://hyper.charm.land/v1/credits` (`balance` integer; absent means a team shown in dollars, so no figure) when `models.large` is `hyper`, and the large model's provider's `usage` spec (`url`, `method`, `groups`, `meters`, `spent_percent`, `model_groups`, ...; `usage.Fetch`, `ForModel`) with its `extra_headers`. Token from the config (`providers.<id>.oauth.access_token`, else a literal `api_key`; a `$VAR` key resolves only on the Crush machine, so it shows nothing); an expired token (`IsExpired`: within max(`expires_in`/10, 60 s)) is renewed first through `config/refresh-oauth`. Read on open, on a large-model change, after each finished run and every 60 s (the credits poll pauses while a run is busy, as the TUI's; the meters poll regardless); failures are silent and keep the last figure. Shown on the composer model line after the cost ("◆ 1,234", "◆ 5h 42% · weekly 12%"; fraction = share used, else the amount as Go `%g`) and in the details drawer as "◆ 1,234 Hypercredits" and one `Meter.Summary` line per meter. **Deviations**: `$HYPER_URL` is not read (default URL only); the gjson paths are a subset (dotted keys, indexes, `*`/`?`, `#`, `@this`). | 2026-12-11 |
| D75 | Repository-scoped MCP and skill toggles | Mirrors the TUI's Toggle MCPs / Toggle Skills (`dialog/mcp_toggles.go`, `dialog/skills_toggles.go`, `model/skills.go`). **Local** (this repository's override in Crush's database, not `.crush/crush.json`): `POST mcp/disabled` / `skills/disabled` `{name, disabled}`; the server also keeps an enabled override (`mcp/enabled`, `skills/enabled`) and an MCP toggle stops or starts the running client at once, a skill toggle applies from the next message, so no restart is asked. **Global**: `POST mcp/config-disabled` / `skills/config-disabled` write the config flag. Effective local state = `disabled override or (config disabled and no enabled override)`; the Global switch reads the config flag, so the two can disagree (Local shows an MCP off while Global reads on, as the TUI's `itemStatus`). The session details drawer's MCP and Skills rows carry a switch for this project (Local); Crush settings › MCP & skills lists the same switches for the page's scope (Global, or This project = Local), replacing the old skill switch that always wrote the config and asked for an agent restart. Overrides are read on open and after each toggle (`WorkspaceSession.overrides`); a failed read keeps what is shown. **Deviations**: the skill list is the discovered skills plus config-disabled and override names (no built-in skills, D73). | 2026-12-12 |
| D76 | Account sign-in and re-authenticate prompt | Mirrors the v1.0.0 TUI (`dialog/oauth*.go`, `auth_method.go`, `internal/oauth/{openai,grok,copilot}`). The flows run on the phone (`core/domain/.../oauth`, as Hyper in D37); only the token goes to the server: `config/provider-key` kind `oauth`, global scope, then config re-read and agent rebuild (what `SetProviderAPIKey` and the TUI's `ActionCompleteOAuth` do; the server also fetches the ChatGPT/Grok model lists and sets Copilot up). No model is picked. **Copilot**: GitHub device flow, then the Copilot token. **Grok**: PKCE browser flow on a loopback listener (`http://127.0.0.1:<any port>/callback`, CORS for accounts.x.ai), pasted code or callback URL as the fallback, device flow when the listener or the browser flow fails. **ChatGPT**: PKCE browser flow, redirect `http://localhost:1455/auth/callback` (1457 as fallback), the one the Codex client id allow-lists. The listener is a small `ServerSocket` bound to 127.0.0.1 only while a sign-in runs; the authorization URL opens in the phone's browser. UI: Crush settings › Models › Accounts (ChatGPT and Grok ask account or API key first), the sign-in sheet (URL or code, copy/open, waiting, errors), and account buttons on the "No model" card. `agent_event` type `re_authenticate` (`notify.TypeReAuthenticate`, `provider_id`) shows a banner with "Sign in" for the same flow (Hyper keeps its own). **Deviations**: the authorization URL is opened directly, not Crush's `/auth/start` handoff page; the landing page is plain; the account/API-key choice is also offered when a key is set; no sign-out button; the redirect needs the app alive while the browser is in front. | 2026-12-12 |
| D77 | `@` file mention | Mirrors the TUI (D51). Typing `@` at the start or after whitespace opens a popup (max 10 rows) over the word; picking inserts the relative path and a space, then attaches the file. Files are listed and read over the existing SSH session, no server route: one `sh` script (`SshMentionFileSource`) runs POSIX `find -L` with the TUI's pruned dirs and `-maxdepth` from `options.tui.completions.{max_depth,max_items}`, reading HOME and XDG from the server process as D43/D55 do. Ports of the TUI's rules (golden-tested against the real Go code): go-git gitignore matching over the common patterns, global git excludes, `~/.config/crush/ignore` and every `.gitignore`/`.crushignore`; sahilm/fuzzy ranking with the exact/prefix/segment tiers; `http.DetectContentType`. Image/audio by extension with the model check; no size cap. Filetracker as the TUI: `lastread` skips an unchanged file, `read` is posted for each mentioned path on send (also from the outbox), then `LSPStart`. `PendingAttachment.path` becomes `file_path` and persists in drafts and the outbox. MCP resources are omitted: no list route, and the TUI in client/server mode shows none. Deviations: `find` order (the TUI's parallel walk is unordered) so a limit cuts a different set; a symlink named like a fast-ignored dir is pruned; a list failure shows a warning; no match highlight. | 2026-12-12 |

Implications:

- D3 + D5 + D10: Crush runs inside Termux, so nothing is bundled in the APK (§4.1 superseded).
- D5: the Play Store W^X and licensing constraints are mostly moot for personal use.

## 9. Open questions (need your decision)

1. ~~Offline meaning~~: withdrawn (D8).
2. ~~On-device toolchain~~: decided (D3).
3. ~~Remote transport~~: decided (D4).
4. ~~Crush binary source~~: decided (D12).
5. ~~Distribution~~: decided (D5).
6. ~~Min SDK~~: decided (D7).
7. ~~Upstream-coupling policy~~: decided (D6).
8. ~~How local mode connects to Crush in Termux~~: decided (D11).
9. **R-B approach**: **deferred** (D15). B1 rejected, B3 needs root. Candidates: B2 plugins, B5 MCP over SSH, B6 patched Crush (you may propose native remote workspaces to the Crush maintainers), B4.
