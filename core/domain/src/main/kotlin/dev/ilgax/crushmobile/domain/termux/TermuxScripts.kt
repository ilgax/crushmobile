package dev.ilgax.crushmobile.domain.termux

import dev.ilgax.crushmobile.api.CrushVersion
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.transport.StoredHostKey

/**
 * The shell scripts the onboarding runs inside Termux (L2, D11/D12). They are plain POSIX sh,
 * idempotent, and print progress lines; they rely only on Termux's `$HOME` and `$PREFIX`, so
 * the JVM tests run them against scratch directories.
 *
 * The scripts are `$$"""` strings: a single `$` is shell, `$$name` is Kotlin.
 */
public object TermuxScripts {
    public const val TERMUX_PACKAGE: String = "com.termux"
    public const val TERMUX_PREFIX: String = "/data/data/com.termux/files/usr"
    public const val TERMUX_HOME: String = "/data/data/com.termux/files/home"
    public const val TERMUX_BASH: String = "$TERMUX_PREFIX/bin/bash"

    /** The Crush release we install (D12, pinned like D16). */
    public const val CRUSH_VERSION: String = CrushVersion.VERSION
    public const val RELEASE_BASE: String = "https://github.com/charmbracelet/crush/releases/download/v$CRUSH_VERSION"
    public const val CRUSH_ASSET: String = "crush_${CRUSH_VERSION}_Android_arm64.tar.gz"

    /**
     * Version of the setup the scripts below apply (sshd config, services). BUMP IT whenever a
     * script or the sshd config changes: apps that find an older stamp in `~/.crush-mobile/setup.version`
     * re-apply the setup by themselves (D34).
     */
    public const val SETUP_VERSION: Int = 1

    /** Private directory in Termux's home that holds everything the app sets up. */
    public const val APP_DIR_REL: String = ".crush-mobile"

    /** Crush binary inside Termux, as the profile's `crushCommand`. */
    public const val CRUSH_COMMAND: String = "~/$APP_DIR_REL/bin/crush"

    /** What the user must put into `~/.termux/termux.properties` so apps may run commands. */
    public const val ALLOW_EXTERNAL_APPS_COMMAND: String =
        "mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings"

    /** Reports user name, architecture and what is already installed / running, as `key=value` lines. */
    public val probe: String = $$"""
        APP="$HOME/.crush-mobile"
        echo "user=$(id -un)"
        echo "arch=$(uname -m)"
        echo "sshd=$(command -v sshd >/dev/null 2>&1 && echo 1 || echo 0)"
        echo "curl=$(command -v curl >/dev/null 2>&1 && echo 1 || echo 0)"
        if [ -x "$APP/bin/crush" ]; then echo "crush=$("$APP/bin/crush" --version 2>/dev/null | head -n 1)"; else echo "crush="; fi
        if [ -f "$APP/sshd.pid" ] && kill -0 "$(cat "$APP/sshd.pid")" 2>/dev/null; then echo "sshd_running=1"; else echo "sshd_running=0"; fi
        echo "setup=$(cat "$APP/setup.version" 2>/dev/null | head -n 1)"
        # The RUNNING server's version, asked of the server itself: installing a new binary does not restart it.
        SV=""
        if [ -S "$APP/crush.sock" ] && command -v curl >/dev/null 2>&1; then
          SV="$(curl -fsS -m 4 --unix-socket "$APP/crush.sock" http://localhost/v1/version 2>/dev/null | sed -n 's/.*"version" *: *"\([^"]*\)".*/\1/p' | head -n 1)"
        fi
        echo "server=$SV"
    """.trimIndent()

    /** Installs OpenSSH and the download tools. */
    public val installPackages: String = $$"""
        set -e
        export DEBIAN_FRONTEND=noninteractive
        echo "Updating package lists"
        pkg update -y -o Dpkg::Options::=--force-confold
        echo "Installing openssh, curl, tar"
        pkg install -y -o Dpkg::Options::=--force-confold openssh curl tar
        echo "packages ok"
    """.trimIndent()

    /** The `sshd_config` of the app's own sshd (D11); `@APP@` and `@PREFIX@` are filled in by the script. */
    public fun sshdConfig(port: Int = ConnectionProfile.TERMUX_PORT): String = """
        # Written by Crush Mobile. A separate sshd, not your own: loopback only, key only.
        Port $port
        ListenAddress 127.0.0.1
        HostKey @APP@/ssh_host_ecdsa_key
        PidFile @APP@/sshd.pid
        AuthorizedKeysFile @APP@/authorized_keys
        AuthenticationMethods publickey
        PubkeyAuthentication yes
        PasswordAuthentication no
        KbdInteractiveAuthentication no
        PermitRootLogin no
        StrictModes yes
        # `no` would also block the unix-socket forward the app uses to reach Crush (D32).
        AllowTcpForwarding local
        AllowStreamLocalForwarding yes
        AllowAgentForwarding no
        X11Forwarding no
        PermitTTY yes
        PrintMotd no
        LogLevel ERROR
        Subsystem sftp @PREFIX@/libexec/sftp-server
    """.trimIndent() + "\n"

    /**
     * Writes the sshd config, the authorized key (only [publicKeyLine], the app's key) and, once,
     * the sshd host key. [publicKeyLine] is a public key: it is safe to embed.
     */
    public fun writeSshConfig(publicKeyLine: String, port: Int = ConnectionProfile.TERMUX_PORT): String {
        require(publicKeyLine.none { it == '\n' || it == '\'' }) { "unexpected characters in the public key" }
        val cfg = sshdConfig(port).trimEnd().replace("\n", "\n            ")
        return $$"""
            set -e
            APP="$HOME/.crush-mobile"
            mkdir -p "$APP/bin"
            chmod 700 "$APP"
            printf '%s\n' 'no-agent-forwarding,no-X11-forwarding,no-user-rc $$publicKeyLine' > "$APP/authorized_keys"
            chmod 600 "$APP/authorized_keys"
            if [ ! -f "$APP/ssh_host_ecdsa_key" ]; then
              echo "Generating the sshd host key"
              ssh-keygen -q -t ecdsa -b 256 -N '' -f "$APP/ssh_host_ecdsa_key"
            fi
            cat > "$APP/sshd_config.in" <<'CFG_EOF'
            $$cfg
            CFG_EOF
            sed -e "s|@APP@|$APP|g" -e "s|@PREFIX@|${PREFIX:-/usr}|g" "$APP/sshd_config.in" > "$APP/sshd_config"
            sshd -t -f "$APP/sshd_config"
            echo "hostkey=$(cut -d' ' -f1,2 "$APP/ssh_host_ecdsa_key.pub")"
            echo "ssh config ok"
        """.trimIndent()
    }

    /**
     * Downloads the pinned Crush release and installs it after verifying its SHA-256 against the
     * release's own `checksums.txt` (exit 3 on a mismatch or a missing entry). [base] is
     * overridden by tests with a `file://` directory.
     */
    public fun installCrush(base: String = RELEASE_BASE, asset: String = CRUSH_ASSET): String = $$"""
        set -eu
        APP="$HOME/.crush-mobile"
        BASE='$$base'
        ASSET='$$asset'
        mkdir -p "$APP/bin"
        TMP="$(mktemp -d)"
        # download.part / download.total sit at fixed paths so `downloadProgress` can poll them.
        # download.part survives a failed run so the next run resumes it (download.asset names
        # the release it belongs to); it is only dropped once moved in, or when it is unusable.
        trap 'cd /; rm -rf "$TMP"; rm -f "$APP/download.total"' EXIT
        rm -f "$APP/download.total"
        if [ "$(cat "$APP/download.asset" 2>/dev/null)" != "$ASSET" ]; then rm -f "$APP/download.part"; fi
        printf '%s' "$ASSET" > "$APP/download.asset"
        # Runs curl up to 5 times with a growing pause (RETRY_PAUSE seconds, x attempt); -C - continues a partial file.
        fetch() {
          n=1
          while :; do
            if curl -fsSL --connect-timeout 20 -C - -o "$1" "$2"; then return 0; fi
            [ $n -ge 5 ] && { echo "Download failed after $n attempts: $2" >&2; return 1; }
            echo "Network error, retrying ($n/5)"
            sleep $((n * ${RETRY_PAUSE:-3})); n=$((n + 1))
          done
        }
        cd "$TMP"
        echo "Downloading checksums.txt"
        fetch checksums.txt "$BASE/checksums.txt"
        echo "Downloading $ASSET"
        TOTAL="$(curl -fsSIL --connect-timeout 20 "$BASE/$ASSET" 2>/dev/null | tr -d '\r' | awk 'tolower($1) == "content-length:" { n = $2 } END { print n }' || true)"
        printf '%s' "$TOTAL" > "$APP/download.total"
        HAVE=0
        if [ -f "$APP/download.part" ]; then HAVE="$(wc -c < "$APP/download.part" | tr -d ' ')"; fi
        if [ -n "$TOTAL" ] && [ "$HAVE" -gt "$TOTAL" ]; then rm -f "$APP/download.part"; HAVE=0; fi
        if [ "$HAVE" -gt 0 ]; then echo "Resuming at $HAVE bytes"; fi
        if [ -z "$TOTAL" ] || [ "$HAVE" -lt "$TOTAL" ]; then
          fetch "$APP/download.part" "$BASE/$ASSET"
        fi
        mv -f "$APP/download.part" "$ASSET"
        rm -f "$APP/download.asset"
        rm -f "$APP/download.total"
        WANT="$(awk -v a="$ASSET" '$2 == a { print $1 }' checksums.txt)"
        if [ -z "$WANT" ] || [ "$(printf '%s\n' "$WANT" | wc -l)" -ne 1 ]; then
          echo "No checksum for $ASSET in checksums.txt" >&2
          exit 3
        fi
        GOT="$(sha256sum "$ASSET" | awk '{ print $1 }')"
        if [ "$WANT" != "$GOT" ]; then
          echo "Checksum mismatch for $ASSET: expected $WANT, got $GOT" >&2
          exit 3
        fi
        echo "Checksum verified ($GOT)"
        tar -xzf "$ASSET"
        BIN="$(find . -type f -name crush | head -n 1)"
        [ -n "$BIN" ] || { echo "crush binary not found in the archive" >&2; exit 4; }
        install -m 755 "$BIN" "$APP/bin/crush.new"
        mv -f "$APP/bin/crush.new" "$APP/bin/crush"
        "$APP/bin/crush" --version
        echo "crush ok"
    """.trimIndent()

    /** Prints `total=<bytes or empty>` and `got=<bytes so far>` of the running [installCrush] download. */
    public val downloadProgress: String = $$"""
        APP="$HOME/.crush-mobile"
        echo "total=$(cat "$APP/download.total" 2>/dev/null || true)"
        if [ -f "$APP/download.part" ]; then echo "got=$(wc -c < "$APP/download.part" | tr -d ' \r\n')"; else echo "got=0"; fi
    """.trimIndent()

    /** The download fraction (0..1) from [downloadProgress] output; null when the total size is unknown. */
    public fun parseDownloadProgress(stdout: String): Float? {
        val kv = stdout.lineSequence().mapNotNull { l -> l.trim().split('=', limit = 2).takeIf { it.size == 2 } }.associate { it[0] to it[1].trim() }
        val total = kv["total"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val got = kv["got"]?.toLongOrNull() ?: 0L
        return (got.toDouble() / total).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Starts the app's sshd and `crush server`. sshd is restarted (only the one recorded in
     * `sshd.pid`) when its config changed since it was started, so a fixed config takes effect on
     * existing installs. A `crush server` is only replaced when its socket is gone, and the old
     * process recorded in `server.pid` is stopped first so no strays are left.
     */
    public val startServices: String = $$"""
        set -e
        APP="$HOME/.crush-mobile"
        SOCK="$APP/crush.sock"
        alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
        # Stops a pid we recorded, but only when it still looks like the process we started.
        stop_pid() {
          p="$1"; want="$2"
          alive "$p" || return 0
          if [ -r "/proc/$p/cmdline" ] && ! tr '\0' ' ' < "/proc/$p/cmdline" | grep -q "$want"; then return 0; fi
          kill "$p" 2>/dev/null || true
          i=0; while alive "$p" && [ $i -lt 25 ]; do sleep 0.2; i=$((i + 1)); done
          if alive "$p"; then kill -9 "$p" 2>/dev/null || true; fi
        }
        if command -v termux-wake-lock >/dev/null 2>&1; then termux-wake-lock || true; fi
        CFG_SUM="$(cksum < "$APP/sshd_config")"
        SSHD_PID="$(cat "$APP/sshd.pid" 2>/dev/null || true)"
        if alive "$SSHD_PID" && [ "$(cat "$APP/sshd.applied" 2>/dev/null)" = "$CFG_SUM" ]; then
          echo "sshd already running"
        else
          if alive "$SSHD_PID"; then echo "sshd configuration changed, restarting it"; stop_pid "$SSHD_PID" sshd; fi
          rm -f "$APP/sshd.pid"
          "$(command -v sshd)" -f "$APP/sshd_config"
          printf '%s\n' "$CFG_SUM" > "$APP/sshd.applied"
          echo "sshd started"
        fi
        SERVER_PID="$(cat "$APP/server.pid" 2>/dev/null || true)"
        # Every live `crush server` of our socket (the old launcher could leave two behind).
        PIDS=""
        for f in /proc/[0-9]*/cmdline; do
          pid=${f#/proc/}; pid=${pid%/cmdline}
          cmd="$(tr '\0' ' ' < "$f" 2>/dev/null)" || continue
          case "$cmd" in *"server --host unix://$SOCK"*) PIDS="$PIDS $pid";; esac
        done
        set -- $PIDS
        if [ "$#" -eq 1 ] && [ -S "$SOCK" ]; then
          echo "$1" > "$APP/server.pid"
          echo "crush server already running"
        else
          if [ "$#" -gt 1 ]; then echo "stopping $# crush servers to leave a single one"; fi
          for p in $PIDS; do stop_pid "$p" crush; done
          stop_pid "$SERVER_PID" crush
          rm -f "$SOCK"
          nohup "$APP/bin/crush" server --host "unix://$SOCK" >> "$APP/server.log" 2>&1 < /dev/null &
          echo "$!" > "$APP/server.pid"
          i=0
          while [ ! -S "$SOCK" ] && [ $i -lt 50 ]; do sleep 0.2; i=$((i + 1)); done
          if [ ! -S "$SOCK" ]; then echo "crush server did not create its socket; log:" >&2; tail -n 15 "$APP/server.log" >&2; exit 5; fi
          echo "crush server started"
        fi
        printf '%s\n' "$$SETUP_VERSION" > "$APP/setup.version"
    """.trimIndent()

    /**
     * "Restart Crush" on the phone (D45): stops the `crush server` recorded in `server.pid` and any other
     * live one of our socket, removes the socket, then runs [startServices], which starts a fresh server.
     */
    public val restartServer: String = $$"""
        APP="$HOME/.crush-mobile"
        SOCK="$APP/crush.sock"
        alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
        stop_pid() {
          p="$1"
          alive "$p" || return 0
          if [ -r "/proc/$p/cmdline" ] && ! tr '\0' ' ' < "/proc/$p/cmdline" | grep -q crush; then return 0; fi
          kill "$p" 2>/dev/null || true
          i=0; while alive "$p" && [ $i -lt 25 ]; do sleep 0.2; i=$((i + 1)); done
          if alive "$p"; then kill -9 "$p" 2>/dev/null || true; fi
        }
        stop_pid "$(cat "$APP/server.pid" 2>/dev/null || true)"
        for f in /proc/[0-9]*/cmdline; do
          pid=${f#/proc/}; pid=${pid%/cmdline}
          cmd="$(tr '\0' ' ' < "$f" 2>/dev/null)" || continue
          case "$cmd" in *"server --host unix://$SOCK"*) stop_pid "$pid";; esac
        done
        rm -f "$SOCK"
    """.trimIndent() + "\n" + startServices

    /** The sshd host key (`hostkey=<type> <base64>`) that [writeSshConfig] prints, as a known-hosts entry. */
    public fun parseHostKey(stdout: String): StoredHostKey? {
        val line = stdout.lineSequence().firstOrNull { it.startsWith("hostkey=") }?.removePrefix("hostkey=")?.trim() ?: return null
        val f = line.split(' ')
        if (f.size < 2) return null
        val blob = try { java.util.Base64.getDecoder().decode(f[1]) } catch (_: IllegalArgumentException) { return null }
        return StoredHostKey(f[0], blob)
    }

    /** Parses the `key=value` lines printed by [probe]. */
    public fun parseProbe(stdout: String): TermuxProbe {
        val kv = stdout.lineSequence()
            .mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1).trim() } }
            .toMap()
        return TermuxProbe(
            user = kv["user"].orEmpty(), arch = kv["arch"].orEmpty(), sshdInstalled = kv["sshd"] == "1",
            curlInstalled = kv["curl"] == "1", crushVersion = kv["crush"]?.takeIf { it.isNotBlank() },
            sshdRunning = kv["sshd_running"] == "1", setupVersion = kv["setup"]?.toIntOrNull(),
            serverVersion = kv["server"]?.takeIf { it.isNotBlank() },
        )
    }
}

/** What the onboarding learned about the Termux environment. */
public data class TermuxProbe(
    val user: String,
    val arch: String,
    val sshdInstalled: Boolean,
    val curlInstalled: Boolean,
    /** First line of `crush --version`, or null when our copy is not installed. */
    val crushVersion: String?,
    val sshdRunning: Boolean,
    /** The `setup.version` stamp of the last applied setup, or null when none was written. */
    val setupVersion: Int? = null,
    /** Version the running `crush server` reports, or null when none answers. */
    val serverVersion: String? = null,
) {
    /** The official Android release is arm64 only. */
    val archSupported: Boolean get() = arch == "aarch64" || arch == "arm64"
}
