# Crush Mobile

> An unofficial Android client for Charm's Crush. Not affiliated with or endorsed by Charm.

A native Android app for [Crush](https://github.com/charmbracelet/crush). It talks to `crush server` over SSH, either on another machine or locally through Termux, and gives you Crush's sessions, agent and settings on your device.

## Install

Download the APK from [GitHub Releases](../../releases): the latest release, or the `nightly` pre-release for the newest `master` build. Nightly and release builds share one signing key and application ID, so they install over each other.

## Features

- **Connections**: any SSH host running Crush, or a local Termux setup the app installs and keeps up to date.
- **Chat**: sessions, streaming replies, tool cards, diffs, sub-agents, attachments, modes, plan handoff, slash and custom commands, prompt queue and history.
- **Prompts**: permission requests, questions, and password or passphrase prompts from commands the agent runs.
- **Settings**: Crush's own config per scope, models and providers, MCP, LSP, skills, and Hyper sign-in.
- **Terminal**: a shell tab on the same connection.
- **Offline**: drafts, queued prompts that send on reconnect, and the last state of each session.
- **Shizuku** (optional): a Crush skill that lets the agent run device commands through `rish`.

## Requirements

- Android 10 or later.
- The Crush version the app is pinned to (D16 in [`docs/DESIGN.md`](docs/DESIGN.md)) on the machine you connect to. The Termux setup installs it for you.

## Building

Needs JDK 21 and the Android SDK (platform 37.1).

```sh
./gradlew :app:assembleDebug
./gradlew test
```

Integration tests need a Crush binary of the pinned version (`-PcrushBin=/path/to/crush`) and OpenSSH `sshd`; without them they're skipped.

## More

- [`docs/DESIGN.md`](docs/DESIGN.md): design and decisions.
- [`tools/protogen`](tools/protogen): generates the API models from Crush's source when the pinned version changes.
