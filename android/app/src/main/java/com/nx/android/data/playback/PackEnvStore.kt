package com.nx.android.data.playback

import java.io.File

/**
 * A data pack's run options: the game's language and the Vulkan driver, as env.txt rows the host reads at its
 * start (DM_LANG / DM_VK_DRIVER — the choices the per-game APK's launcher page used to keep). The options come
 * from the pack's lists (languages.txt, drivers.txt); writing replaces the two rows in place, everything else
 * (the profile's rows, the comments) stays. Free of Android, so the tests run on the JVM.
 */
internal object PackEnvStore {

    /** The pack's languages (languages.txt rows of `code<TAB>name`), code first */
    fun languages(pack: File): List<Pair<String, String>> =
        text(File(pack, "languages.txt")).mapNotNull { l ->
            val (code, name) = l.split('\t', limit = 2)
            code.trim().takeIf { it.isNotEmpty() }?.let { it to (name.trim().ifEmpty { it }) }
        }

    /** The pack's Vulkan drivers (drivers.txt names, kept when the pack really carries the file) */
    fun drivers(pack: File): List<String> {
        val dir = File(pack, "drivers")
        return text(File(pack, "drivers.txt")).map { it.trim() }.filter { it.isNotEmpty() && File(dir, it).isFile }
    }

    /**
     * The driver's field: the device's own driver, the drivers the app has installed, the ones the pack carries.
     * Every choice is a value (what goes into env.txt) and a name (what the player reads): the installed drivers
     * live in the app's own folder and are named by their path, the pack's by their file name. The device's own
     * driver has no name here - the app names it in its own words, in the language the player reads.
     * Free of Android, so the tests run on the JVM.
     */
    fun driverChoices(pack: File, installed: List<Pair<String, String>>): List<Pair<String, String?>> =
        listOf("" to null) + installed + drivers(pack).map { it to it }

    /**
     * The rows' current values (DM_LANG, DM_VK_DRIVER), null when the row is absent.
     *
     * The driver's row has three states: absent (null) — the player never picked a driver, an empty value ("") —
     * the player picked the device's own driver, and a value — the player picked that driver. The host reads an
     * empty value as no driver at all (the device's own one), so the difference between absent and empty is the
     * app's own: absent is where the default goes, empty is a choice the app keeps.
     */
    fun current(pack: File): Pair<String?, String?> {
        var lang: String? = null; var drv: String? = null
        for (l in lines(pack)) {
            val (k, v) = splitRow(l)
            if (k == "DM_LANG") lang = v else if (k == "DM_VK_DRIVER") drv = v
        }
        return lang to drv
    }

    /**
     * The default driver: writes [driver] into the pack's row when the row is not there at all (the player never
     * picked one). An empty row — the player picked the device's own driver — is left alone: the default never
     * takes that choice back.
     */
    fun ensureDriverDefault(pack: File, driver: String) {
        val (lang, drv) = current(pack)
        if (drv != null) return
        set(pack, lang, driver)
    }

    /** Sets the rows (null removes one, an empty driver writes an empty row); the file's other lines keep their places */
    fun set(pack: File, lang: String?, driver: String?) {
        val rest = lines(pack).filter { l ->
            val (k, _) = splitRow(l)
            k != "DM_LANG" && k != "DM_VK_DRIVER"
        }.toMutableList()
        lang?.let { rest.add("DM_LANG=$it") }
        driver?.let { rest.add("DM_VK_DRIVER=$it") }
        val env = File(pack, "env.txt")
        val tmp = File(pack, "env.txt.new")
        tmp.writeText((rest + "").joinToString("\n"), Charsets.UTF_8)   // trailing newline, as the porter wrote it
        if (!tmp.renameTo(env)) {
            env.writeText((rest + "").joinToString("\n"), Charsets.UTF_8)   // a replace-in-place refusal: write directly
            tmp.delete()
        }
    }

    private val KCD_TITLE_IDS = setOf("010021601C496000", "0100650018FE0000")

    private val KCD_FORCED_ENV = linkedMapOf(
        "DM_GPU_TURBO" to "1",
        "DM_VK_ASYNC_PIPE" to "1",
    )

    private val KCD_DEFAULT_ENV = linkedMapOf(
        "DM_LANG" to "en-US",
        "DM_FPS_TARGET" to "30",
        "DM_ADAPTIVE_FPS" to "0",
        "DM_VK_FRONT" to "2",
        "DM_GPU_TURBO" to "1",
        "DM_VK_CB_DRAWS" to "0",
        "DM_VK_ASYNC_PIPE" to "1",
        "DM_VK_ORDER_KEEP" to "0",
        "DM_VK_NAN_SANITIZE" to "1",
        "DM_VK_EXPAND_320X180" to "1",
        "DM_VK_C2_FAST" to "1",
        "DM_VK_MT_REPLAY" to "1",
        "DM_VK_ZCOPY_SNAPSHOT" to "1",
        "DM_VK_SUBGROUP_PIN" to "64",
    )

    private val KCD_REMOVED_ENV = setOf("DM_PIN_REPLAY", "DM_RENDER_SCALE")

    /**
     * Ensures cached KCD `env.txt` files receive verified performance defaults on upgrade
     * while preserving dynamic path rows (DM_ROMFS, DM_SHARED_FONT, DM_SHARED_FONT_EXT, DM_VK_DRIVER)
     * and removing deprecated flags (DM_PIN_REPLAY, DM_RENDER_SCALE).
     */
    fun ensureKcdDefaults(pack: File, titleId: String?, fpsPin: Int? = null) {
        if (titleId == null || titleId.uppercase() !in KCD_TITLE_IDS) return
        val env = File(pack, "env.txt")
        if (!env.isFile) return
        val existing = lines(pack)
        val presentKeys = HashSet<String>()
        val out = ArrayList<String>(existing.size + KCD_DEFAULT_ENV.size)
        var changed = false
        for (l in existing) {
            val (k, v) = splitRow(l)
            if (k in KCD_REMOVED_ENV) {
                changed = true
                continue
            }
            if (k in KCD_FORCED_ENV) {
                val target = KCD_FORCED_ENV.getValue(k)
                presentKeys.add(k)
                if (v != target) {
                    out.add("$k=$target")
                    changed = true
                } else {
                    out.add(l)
                }
            } else {
                if (k.isNotEmpty()) presentKeys.add(k)
                out.add(l)
            }
        }
        for ((k, v) in KCD_DEFAULT_ENV) {
            if (k !in presentKeys) {
                out.add("$k=$v")
                changed = true
            }
        }
        if (changed) {
            writeEnvLines(pack, out)
        }
        if (fpsPin != null) {
            updateFpsConfig(pack, fpsPin)
        }
    }

    /**
     * Dynamically updates `DM_FPS_TARGET`, `DM_ADAPTIVE_FPS`, `DM_FPS_CEILING` in `env.txt`
     * and `sys_MaxFPS` in `user.cfg` (both `pack/RomFS/user.cfg` and `DM_ROMFS/user.cfg` if present)
     * so selecting 60 FPS or Unlocked/0 in the UI unlocks the frame rate while 30 keeps the safe cap.
     */
    fun updateFpsConfig(pack: File, fps: Int) {
        val target = when (fps) {
            0 -> "0"
            60, 40 -> "60"
            else -> "30"
        }
        val adaptive = if (fps == 30) "0" else "1"
        val ceiling = if (fps == 30) "30" else "0"
        val maxFps = when (fps) {
            0 -> 0
            60 -> 60
            40 -> 40
            else -> 30
        }

        val envFile = File(pack, "env.txt")
        var dmRomfs: String? = null
        if (envFile.isFile) {
            val existing = lines(pack)
            val updates = linkedMapOf(
                "DM_FPS_TARGET" to target,
                "DM_ADAPTIVE_FPS" to adaptive,
                "DM_FPS_CEILING" to ceiling,
            )
            val seen = HashSet<String>()
            val out = ArrayList<String>(existing.size + updates.size)
            var changed = false
            for (l in existing) {
                val (k, v) = splitRow(l)
                if (k == "DM_ROMFS" && v.isNotBlank()) dmRomfs = v.trim()
                val want = updates[k]
                if (want != null) {
                    seen.add(k)
                    if (v != want) {
                        out.add("$k=$want")
                        changed = true
                    } else {
                        out.add(l)
                    }
                } else {
                    out.add(l)
                }
            }
            for ((k, v) in updates) {
                if (k !in seen) {
                    out.add("$k=$v")
                    changed = true
                }
            }
            if (changed) writeEnvLines(pack, out)
        }

        val cfgTargets = LinkedHashSet<File>()
        val packCfg = File(pack, "RomFS/user.cfg")
        if (packCfg.isFile) cfgTargets.add(packCfg)
        if (!dmRomfs.isNullOrBlank()) {
            val extCfg = File(dmRomfs, "user.cfg")
            if (extCfg.isFile) cfgTargets.add(extCfg)
        }
        for (cfg in cfgTargets) {
            updateUserCfgMaxFps(cfg, maxFps)
        }
    }

    private fun updateUserCfgMaxFps(cfg: File, maxFps: Int) {
        val raw = try { cfg.readText(Charsets.UTF_8) } catch (_: Exception) { return }
        val lines = raw.split('\n').map { it.trimEnd('\r') }.toMutableList()
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.lastIndex)
        val wantLine = "sys_MaxFPS = $maxFps"
        var found = false
        var changed = false
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.startsWith(";")) continue
            if (t.matches(Regex("^sys_MaxFPS\\s*=.*", RegexOption.IGNORE_CASE))) {
                found = true
                if (t != wantLine) {
                    lines[i] = wantLine
                    changed = true
                }
            }
        }
        if (!found) {
            lines.add(wantLine)
            changed = true
        }
        if (!changed) return
        val tmp = File(cfg.parentFile, "${cfg.name}.new")
        val body = lines.joinToString("\n") + "\n"
        tmp.writeText(body, Charsets.UTF_8)
        if (!tmp.renameTo(cfg)) {
            cfg.writeText(body, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun writeEnvLines(pack: File, out: List<String>) {
        val env = File(pack, "env.txt")
        val tmp = File(pack, "env.txt.new")
        val body = (out + "").joinToString("\n")
        tmp.writeText(body, Charsets.UTF_8)
        if (!tmp.renameTo(env)) {
            env.writeText(body, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun lines(pack: File): List<String> =   // env.txt: the rows and the porter's comments, both (set() only rewrites its own two rows)
        try { File(pack, "env.txt").readText(Charsets.UTF_8).split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() } }
        catch (e: Exception) { emptyList() }

    private fun text(f: File): List<String> =
        try { f.readText(Charsets.UTF_8).split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() && !it.startsWith("#") } }
        catch (e: Exception) { emptyList() }

    private fun splitRow(l: String): Pair<String, String> {
        val i = l.indexOf('=')
        return if (i <= 0) "" to "" else l.substring(0, i) to l.substring(i + 1)
    }
}
