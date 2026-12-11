package dev.ilgax.crushmobile.domain.termux

/** What [ShizukuSkill.probe] found in Termux. */
public data class ShizukuProbe(val skillInstalled: Boolean, val rishPath: String?, val dexPresent: Boolean)

/** Outcome of [ShizukuSkill.installRish], see [ShizukuSkill.parseInstallRish]. */
public sealed interface RishInstallResult {
    /** Copied into `$PREFIX/bin`. */
    public data object Installed : RishInstallResult

    /** Termux cannot read Downloads yet; `termux-setup-storage` was started so Android asks for the permission. */
    public data object NeedsStorage : RishInstallResult

    /** Downloads is readable but `rish` and `rish_shizuku.dex` are not both there. */
    public data object FilesMissing : RishInstallResult

    public data class Failed(val message: String) : RishInstallResult
}

/**
 * The "Shizuku skill": a Crush skill (SKILL.md) installed into Crush's global skills directory
 * in Termux, so Crush can look at and control the device through Shizuku's `rish`.
 *
 * Scripts are plain POSIX sh like [TermuxScripts] and `$$"""` strings: a single `$` is shell,
 * `$$name` is Kotlin.
 */
public object ShizukuSkill {
    public const val SKILL_NAME: String = "shizuku"

    /** Crush's global skills directory (its `home.Config()` + `/crush/skills`) in Termux. */
    public const val SKILL_DIR: String = "\${XDG_CONFIG_HOME:-\$HOME/.config}/crush/skills/$SKILL_NAME"

    /** Written right after the frontmatter; [remove] only deletes a SKILL.md that has it. */
    public const val MARKER: String = "<!-- Installed by Crush Mobile; turning the switch off removes this file. -->"

    public val skillMd: String = $$"""
        ---
        name: shizuku
        description: Look at and control this Android device through Shizuku's rish, which runs commands as the ADB shell user. Use when the user asks to see the screen, read what an app shows, list apps, check device info or logs, tap, swipe, type, press keys, open an app, URL or intent, or run any other adb shell command on this device.
        ---
        <!-- Installed by Crush Mobile; turning the switch off removes this file. -->

        # Shizuku (device control)

        Crush runs in Termux on the device it controls. `rish` (from Shizuku) gives a
        shell with ADB `shell` user rights, so `rish -c '<command>'` can do what
        `adb shell <command>` can.

        ## Find rish first

            RISH="$(command -v rish || ls ~/rish ~/.rish/rish "$PREFIX/bin/rish" 2>/dev/null | head -n1)"
            RISH_APPLICATION_ID=com.termux sh "$RISH" -c id

        Expect `uid=2000(shell)`. If rish is missing, tell the user to open Shizuku ›
        "Use Shizuku in terminal apps" and follow its guide for Termux. If it hangs or
        fails, Shizuku is probably not running (it must be restarted after every
        reboot through Wireless debugging) or Termux was not allowed in Shizuku.
        Below, `rish` means `RISH_APPLICATION_ID=com.termux sh "$RISH"`.
        Quote the whole command for `-c` in single quotes.

        ## Look

        - Screenshot: `rish -c 'screencap -p /data/local/tmp/s.png' && rish -c 'cat /data/local/tmp/s.png' > ~/screen.png`, then view `~/screen.png`. Remove the temp file afterwards with `rish -c 'rm /data/local/tmp/s.png'`.
        - What is on screen (text, buttons, bounds): `rish -c 'uiautomator dump /data/local/tmp/ui.xml >/dev/null && cat /data/local/tmp/ui.xml'`. Each node has `text`, `content-desc`, `resource-id`, `clickable` and `bounds="[x1,y1][x2,y2]"`; tap the centre of the bounds. Prefer this over guessing from a screenshot. It can fail on screens that keep animating; retry once.
        - Foreground app: `rish -c 'dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"'`
        - Apps: `rish -c 'pm list packages -3'` (user apps), `-s` for system apps; label and version: `rish -c 'dumpsys package <pkg> | grep -m2 -E "versionName|firstInstallTime"'`
        - Device: `rish -c 'getprop ro.product.model; getprop ro.build.version.release; wm size; wm density; dumpsys battery | grep level'`
        - Logs: `rish -c 'logcat -d -t 200'`, filter with `*:E` or `--pid=$(pidof <pkg>)`. Always use `-d` so it returns.

        ## Act

        - Tap: `rish -c 'input tap X Y'`
        - Swipe/scroll: `rish -c 'input swipe X1 Y1 X2 Y2 300'` (long press: same point, 800 ms)
        - Type: `rish -c "input text 'hello%sworld'"` (`%s` is a space; type into a focused field, tap it first)
        - Keys: `rish -c 'input keyevent KEYCODE_BACK'` (also HOME, APP_SWITCH, ENTER, DEL, VOLUME_UP, POWER)
        - Open an app: `rish -c 'monkey -p <pkg> -c android.intent.category.LAUNCHER 1'`
        - Open a URL: `rish -c 'am start -a android.intent.action.VIEW -d "https://example.com"'`
        - Other intents: `rish -c 'am start -n <pkg>/<activity>'`, `am start -a <action> --es key value`, `am broadcast -a <action>`

        After an action, wait briefly (`sleep 1`) and look again (UI dump or
        screenshot) to confirm it worked before the next step.

        ## Anything else

        Any other `adb shell` command works the same way through `rish -c`. This is
        the user's own device: say what you are about to do, and ask before anything
        destructive or hard to undo (uninstalling, clearing data, changing settings,
        sending messages, paying, deleting files).
    """.trimIndent() + "\n"

    private const val HEREDOC_END = "SKILL_EOF"

    init {
        require(skillMd.lines().none { it.trim() == HEREDOC_END }) { "SKILL.md contains the heredoc terminator" }
    }

    /** Shell snippet that sets `RISH` to the first rish found (empty when none). */
    private val findRish: String = $$"""
        RISH=""
        for c in "$(command -v rish 2>/dev/null)" "$HOME/rish" "$HOME/.rish/rish" "${PREFIX:-}/bin/rish"; do
          if [ -n "$c" ] && [ -f "$c" ] && { [ -x "$c" ] || [ -r "$c" ]; }; then RISH="$c"; break; fi
        done
    """.trimIndent()

    private val dirLine: String = "DIR=\"$SKILL_DIR\""

    /** Writes `SKILL.md` into Crush's global skills directory. Prints `skill ok`. */
    public val install: String =
        "set -e\n$dirLine\nmkdir -p \"\$DIR\"\ncat > \"\$DIR/SKILL.md\" <<'$HEREDOC_END'\n" +
            skillMd + "$HEREDOC_END\nchmod 644 \"\$DIR/SKILL.md\"\necho \"skill ok\"\n"

    /** Removes our `SKILL.md` (only if it carries [MARKER]) and the directory when empty. */
    public val remove: String = dirLine + "\n" + $$"""
        if [ -f "$DIR/SKILL.md" ]; then
          if grep -qF -- '$${MARKER}' "$DIR/SKILL.md"; then
            rm -f "$DIR/SKILL.md"
            rmdir "$DIR" 2>/dev/null || true
            echo "removed"
          else
            echo "kept: not ours"
          fi
        else
          rmdir "$DIR" 2>/dev/null || true
          echo "removed"
        fi
    """.trimIndent() + "\n"

    /** Prints `skill=1|0`, `rish=<path or empty>` and `dex=1|0`. */
    public val probe: String = dirLine + "\n" + $$"""
        if [ -f "$DIR/SKILL.md" ] && grep -qF -- '$${MARKER}' "$DIR/SKILL.md"; then echo "skill=1"; else echo "skill=0"; fi
    """.trimIndent() + "\n" + findRish + "\n" + $$"""
        echo "rish=$RISH"
        if [ -n "$RISH" ] && [ -f "$(dirname "$RISH")/rish_shizuku.dex" ]; then echo "dex=1"; else echo "dex=0"; fi
    """.trimIndent() + "\n"

    /** Runs `rish -c id` (20 s timeout) and prints its output; exit 2 when rish is missing. */
    public val check: String = findRish + "\n" + $$"""
        if [ -z "$RISH" ]; then echo "rish not found"; exit 2; fi
        out="$(RISH_APPLICATION_ID=${RISH_APPLICATION_ID:-com.termux} timeout 20 sh "$RISH" -c id 2>&1)"
        code=$?
        echo "$out"
        exit "$code"
    """.trimIndent() + "\n"

    /**
     * Copies `rish` and `rish_shizuku.dex` (exported from Shizuku to Downloads) into `$PREFIX/bin`.
     * Uses the `rish` folder inside Downloads when it holds both files, otherwise searches `~/storage/downloads` (Termux's link after `termux-setup-storage`) and
     * `/storage/emulated/0/Download` and their subfolders (up to 3 levels; Shizuku's export lands in a
     * folder the user picked) for a folder holding both files, newest first. Prints `rish=installed` (exit 0), `rish=need-storage` (exit 10,
     * after starting `termux-setup-storage`) or `rish=missing` (exit 11).
     */
    public val installRish: String = $$"""
        SRC=""
        DEX=""
        READABLE=0
        NL="$(printf '\n_')"; NL="${NL%_}"
        OLDIFS="$IFS"
        for d in "$HOME/storage/downloads" "/storage/emulated/0/Download"; do
          if [ -d "$d" ] && [ -r "$d" ] && ls "$d" >/dev/null 2>&1; then
            READABLE=1
            if [ -f "$d/rish/rish" ] && [ -f "$d/rish/rish_shizuku.dex" ]; then DEX="$d/rish/rish_shizuku.dex"; break; fi
            IFS="$NL"
            for f in $(find -L "$d" -maxdepth 3 -type f -name rish_shizuku.dex 2>/dev/null); do
              if [ -f "$(dirname "$f")/rish" ] && { [ -z "$DEX" ] || [ "$f" -nt "$DEX" ]; }; then DEX="$f"; fi
            done
            IFS="$OLDIFS"
          fi
        done
        [ -n "$DEX" ] && SRC="$(dirname "$DEX")"
        if [ -z "$SRC" ]; then
          if [ "$READABLE" = 0 ]; then
            command -v termux-setup-storage >/dev/null 2>&1 && termux-setup-storage </dev/null >/dev/null 2>&1 || true
            echo "rish=need-storage"; exit 10
          fi
          echo "rish=missing"; exit 11
        fi
        BIN="${PREFIX:-/data/data/com.termux/files/usr}/bin"
        mkdir -p "$BIN"
        rm -f "$BIN/rish" "$BIN/rish_shizuku.dex"
        cp "$SRC/rish" "$BIN/rish" && cp "$SRC/rish_shizuku.dex" "$BIN/rish_shizuku.dex" || { echo "copy failed" >&2; exit 1; }
        chmod 700 "$BIN/rish"
        chmod 400 "$BIN/rish_shizuku.dex"
        echo "rish=installed"
    """.trimIndent() + "\n"

    public fun parseInstallRish(exitCode: Int, stdout: String, stderr: String = ""): RishInstallResult = when {
        exitCode == 0 && stdout.lineSequence().any { it.trim() == "rish=installed" } -> RishInstallResult.Installed
        exitCode == 10 || stdout.lineSequence().any { it.trim() == "rish=need-storage" } -> RishInstallResult.NeedsStorage
        exitCode == 11 || stdout.lineSequence().any { it.trim() == "rish=missing" } -> RishInstallResult.FilesMissing
        else -> RishInstallResult.Failed(stderr.ifBlank { stdout }.trim().ifEmpty { "The script failed (exit $exitCode)." })
    }

    public fun parseProbe(stdout: String): ShizukuProbe {
        val kv = stdout.lineSequence().mapNotNull { l ->
            val i = l.indexOf('=')
            if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
        }.toMap()
        return ShizukuProbe(
            skillInstalled = kv["skill"] == "1",
            rishPath = kv["rish"]?.ifEmpty { null },
            dexPresent = kv["dex"] == "1",
        )
    }
}
