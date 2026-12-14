package org.privatenav.core.pack

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One installed pack version. */
data class InstalledPack(
    val id: String,
    val version: String,
    val dir: File,
    val manifest: Manifest,
    /** This version failed its install-time probe route but was kept (nothing to fall back to): no local routes. */
    val routingBroken: Boolean = false,
) {
    /** dir/<PackFile.name>; the style role is the unpacked directory dir/style/. */
    fun file(role: String): File = if (role == "style") styleDir else File(dir, manifest.file(role)?.name ?: role)

    val styleDir: File get() = File(dir, "style")

    /** The traffic file as shipped; the phone's working copy lives outside the pack (spec §7.2). */
    val trafficPristine: File get() = File(dir, manifest.file("traffic")?.name ?: "valhalla/traffic.tar")
}

/** Where the store writes bytes; tests replace it to simulate a full disk. */
interface FileOps {
    fun write(input: InputStream, to: File)
    fun copy(from: File, to: File)

    object Real : FileOps {
        override fun write(input: InputStream, to: File) {
            to.parentFile?.mkdirs()
            FileOutputStream(to).use { out -> input.copyTo(out, 64 * 1024); out.fd.sync() }
        }

        override fun copy(from: File, to: File) = from.inputStream().use { write(it, to) }
    }
}

/**
 * Packs on the phone (spec §7.2):
 * ```
 * root/<id>/<version>/          manifest.json, manifest.json.sig, the files, style/
 * root/<id>/<version>.staging/  an install being assembled
 * root/<id>/current             "<version>", replaced by an atomic rename
 * root/<id>/previous            "<version>" kept until the new one is confirmed
 * root/.partial/                resumable downloads
 * ```
 * A failed install never touches the current version: everything is assembled in staging, and only the last step,
 * the rename of `current.tmp` over `current`, switches packs.
 */
class PackStore(private val root: File, private val ops: FileOps = FileOps.Real, private val nowMs: () -> Long = System::currentTimeMillis) {
    val partialDir: File get() = File(root, ".partial")

    /** Installed packs; directories under the root that aren't pack ids are skipped. */
    fun installed(): List<InstalledPack> = packIds().mapNotNull { current(it) }.sortedBy { it.id }

    /**
     * Packs committed but not yet checked and confirmed (or rolled back), for instance because the app was killed
     * while "Checking the new map". The caller checks them again at start.
     */
    fun unconfirmed(): List<InstalledPack> =
        packIds().filter { File(packDir(it), PREVIOUS).isFile || File(packDir(it), UNCHECKED).isFile }.mapNotNull { current(it) }.sortedBy { it.id }

    fun isStaged(id: String, version: String): Boolean = File(packDir(id), "$version$STAGING").isDirectory

    /** Whether [from] can be hard-linked into [dir] (same filesystem), so reusing it takes no space. */
    fun canLink(from: File, dir: File): Boolean = try {
        Files.getFileStore(from.toPath()) == Files.getFileStore(dir.apply { mkdirs() }.toPath())
    } catch (_: IOException) {
        false
    }

    private fun packIds(): List<String> =
        root.listFiles().orEmpty().filter { it.isDirectory && ID.matches(it.name) }.map { it.name }

    fun current(id: String): InstalledPack? = load(id, pointer(id, CURRENT))

    fun previous(id: String): InstalledPack? = load(id, pointer(id, PREVIOUS))

    fun staging(id: String, version: String): File = File(packDir(id), "$version$STAGING").also { it.mkdirs() }

    /** A file in current(id) with the same installed hash as [f], checked by size; null when there is none. */
    fun reusable(id: String, f: PackFile): File? {
        val cur = current(id) ?: return null
        val same = cur.manifest.phoneFiles.firstOrNull { it.installedSha256 == f.installedSha256 } ?: return null
        val file = File(cur.dir, same.name)
        return if (file.isFile && file.length() == f.installedBytes) file else null
    }

    /** Hard link when the filesystem allows, else a copy (so the old version can be deleted on its own). */
    fun linkOrCopy(from: File, to: File) {
        to.parentFile?.mkdirs()
        to.delete()
        try {
            Files.createLink(to.toPath(), from.toPath())
        } catch (_: Exception) {
            ops.copy(from, to)
        }
    }

    /** Writes manifest+sig into staging, unpacks style.tar to style/, renames staging→<version>, swaps the current pointer atomically. */
    @Synchronized
    fun commit(id: String, version: String, manifestBytes: ByteArray, sigBytes: ByteArray): InstalledPack {
        val manifest = PackFormat.parseManifest(manifestBytes)
        if (manifest.id != id || manifest.version != version) throw PackFormatException("manifest is for ${manifest.id} ${manifest.version}")
        val staging = File(packDir(id), "$version$STAGING")
        val target = File(packDir(id), version)
        val old = pointer(id, CURRENT)
        if (old == version) throw IOException("$id $version is already installed")
        try {
            if (!staging.isDirectory) throw IOException("nothing staged for $id $version")
            for (f in manifest.phoneFiles) if (!File(staging, f.name).isFile) throw IOException("missing ${f.name}")
            ops.write(manifestBytes.inputStream(), File(staging, MANIFEST))
            ops.write(sigBytes.inputStream(), File(staging, SIG))
            manifest.file("style")?.let { style ->
                if (style.phone) {
                    // A style left half unpacked by an earlier commit that ran out of space is unpacked afresh.
                    File(staging, "style").deleteRecursively()
                    File(staging, style.name).inputStream().use { unpackTar(it, File(staging, "style")) }
                }
            }
            if (target.exists()) target.deleteRecursively()
            move(staging, target)
            // The version to fall back to: the one kept by an install that was never confirmed (the app was killed
            // during its check) if there is one, else the version this replaces. The unconfirmed one is dropped.
            val prev = pointer(id, PREVIOUS)?.takeIf { File(packDir(id), it).isDirectory }
            val fallback = prev ?: old
            if (fallback != null) writePointer(id, PREVIOUS, fallback) else File(packDir(id), PREVIOUS).delete()
            // Whether the fallback itself was never checked (a first install whose check was cut short), so a
            // rollback to it leaves it unconfirmed and it is checked later. A kept previous keeps its own state.
            val fallbackUnchecked = when {
                prev != null -> File(packDir(id), PREVIOUS_UNCHECKED).isFile
                old != null -> File(packDir(id), UNCHECKED).isFile
                else -> false
            }
            if (fallbackUnchecked) {
                ops.write(fallback!!.encodeToByteArray().inputStream(), File(packDir(id), PREVIOUS_UNCHECKED))
            } else {
                File(packDir(id), PREVIOUS_UNCHECKED).delete()
            }
            ops.write(version.encodeToByteArray().inputStream(), File(packDir(id), UNCHECKED))
            writePointer(id, CURRENT, version)
            if (prev != null && old != null && old != prev && old != version) File(packDir(id), old).deleteRecursively()
        } catch (e: Exception) {
            // A file error (most often a full disk) keeps the staged, already verified downloads, so Try again after
            // freeing space downloads nothing again (final review, P1 M5); the next install's plan re-hashes them,
            // and cleanStale removes them if no install comes back. Anything else (a bad manifest) frees them.
            if (e is IOException && e !is PackFormatException && staging.isDirectory) {
                File(staging, "style").deleteRecursively()
            } else {
                staging.deleteRecursively()
            }
            if (pointer(id, CURRENT) != version) target.deleteRecursively()
            throw e
        }
        return current(id)!!
    }

    /**
     * Written just before the native probe route runs on [p] and removed after. Still there at the next start means the
     * probe's process died: a native crash no catch sees, or just the low-memory killer or an app update. [probeStarts]
     * counts such starts, so the caller can run it again a bounded number of times.
     */
    @Synchronized
    fun beginProbe(p: InstalledPack) {
        val starts = probeStarts(p) + 1
        ops.write("${p.version} $starts".encodeToByteArray().inputStream(), File(packDir(p.id), PROBE_STARTS))
        ops.write(p.version.encodeToByteArray().inputStream(), File(packDir(p.id), PROBING))
    }

    @Synchronized
    fun endProbe(id: String) = clearProbe(id)

    private fun clearProbe(id: String) {
        File(packDir(id), PROBING).delete()
        File(packDir(id), PROBE_STARTS).delete()
    }

    /** How many probes of [p]'s version started and never finished (0 when none is marked as running). */
    @Synchronized
    fun probeStarts(p: InstalledPack): Int {
        if (!probeInterrupted(p)) return 0
        val f = File(packDir(p.id), PROBE_STARTS)
        val parts = if (f.isFile) f.readText().trim().split(' ') else emptyList()
        // A marker written before the count existed (or a damaged count) is one start.
        return parts.takeIf { it.size == 2 && it[0] == p.version }?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    }

    /** Whether a probe of this exact version started and never finished. */
    fun probeInterrupted(p: InstalledPack): Boolean = pointer(p.id, PROBING) == p.version

    /** Whether a version to fall back to is kept (the current one is not confirmed yet). */
    fun hasPrevious(id: String): Boolean = pointer(id, PREVIOUS)?.let { File(packDir(id), it).isDirectory } == true

    /**
     * The new version passed its checks: the previous one is deleted. [routingBroken]: it passed, but its probe route
     * failed and there was nothing to fall back to, so the map and search are kept and local routing is off for it.
     */
    @Synchronized
    fun confirm(id: String, routingBroken: Boolean = false) {
        val cur = pointer(id, CURRENT)
        if (routingBroken && cur != null) ops.write(cur.encodeToByteArray().inputStream(), File(packDir(id), ROUTING_BROKEN))
        else File(packDir(id), ROUTING_BROKEN).delete()
        File(packDir(id), UNCHECKED).delete()
        File(packDir(id), PREVIOUS_UNCHECKED).delete()
        clearProbe(id)
        val prev = pointer(id, PREVIOUS) ?: return
        File(packDir(id), PREVIOUS).delete()
        if (prev != pointer(id, CURRENT)) File(packDir(id), prev).deleteRecursively()
    }

    /**
     * The new version failed: the pointer goes back to the previous one, and the failed version is deleted. When the
     * restored version was itself never checked, it stays unconfirmed (listed by [unconfirmed]) so it gets its check.
     */
    @Synchronized
    fun rollback(id: String) {
        val failed = pointer(id, CURRENT)
        val prev = pointer(id, PREVIOUS)
        val restored = prev != null && File(packDir(id), prev).isDirectory
        val restoredUnchecked = restored && File(packDir(id), PREVIOUS_UNCHECKED).isFile
        if (restored) writePointer(id, CURRENT, prev!!) else File(packDir(id), CURRENT).delete()
        File(packDir(id), PREVIOUS).delete()
        File(packDir(id), PREVIOUS_UNCHECKED).delete()
        clearProbe(id)
        if (restoredUnchecked) ops.write(prev!!.encodeToByteArray().inputStream(), File(packDir(id), UNCHECKED)) else File(packDir(id), UNCHECKED).delete()
        if (failed != null && failed != prev) File(packDir(id), failed).deleteRecursively()
    }

    /** Deletes the staging of an install that won't go on. */
    @Synchronized
    fun discardStaging(id: String, version: String) {
        if (VERSION.matches(version)) File(packDir(id), "$version$STAGING").deleteRecursively()
    }

    @Synchronized
    fun delete(id: String) {
        packDir(id).deleteRecursively()
    }

    /** Removes *.staging, versions that are neither current nor previous, stray pointer temp files, and partials older than 7 days. */
    @Synchronized
    fun cleanStale() {
        root.listFiles().orEmpty().filter { it.isDirectory && ID.matches(it.name) }.forEach { dir ->
            val keep = setOfNotNull(pointer(dir.name, CURRENT), pointer(dir.name, PREVIOUS))
            dir.listFiles().orEmpty().forEach { f ->
                when {
                    f.isDirectory && f.name.endsWith(STAGING) -> f.deleteRecursively()
                    f.isDirectory && f.name !in keep -> f.deleteRecursively()
                    f.isFile && f.name.endsWith(".tmp") -> f.delete()
                }
            }
            if (keep.isEmpty() && dir.listFiles().orEmpty().none { it.isDirectory }) dir.deleteRecursively()
        }
        val cutoff = nowMs() - PARTIAL_MAX_AGE_MS
        partialDir.listFiles().orEmpty().filter { it.lastModified() < cutoff }.forEach { it.delete() }
    }

    private fun packDir(id: String): File {
        if (!ID.matches(id)) throw IOException("bad pack id")
        return File(root, id)
    }

    private fun load(id: String, version: String?): InstalledPack? {
        if (version == null) return null
        val dir = File(packDir(id), version)
        val m = try { PackFormat.parseManifest(File(dir, MANIFEST).readBytes()) } catch (_: IOException) { return null }
        if (m.id != id || m.version != version) return null
        return InstalledPack(id, version, dir, m, routingBroken = pointer(id, ROUTING_BROKEN) == version)
    }

    private fun pointer(id: String, name: String): String? {
        val f = File(packDir(id), name)
        if (!f.isFile) return null
        val v = f.readText().trim()
        return if (VERSION.matches(v)) v else null
    }

    private fun writePointer(id: String, name: String, version: String) {
        val tmp = File(packDir(id), "$name.tmp")
        ops.write(version.encodeToByteArray().inputStream(), tmp)
        move(tmp, File(packDir(id), name))
    }

    private fun unpackTar(input: InputStream, into: File) {
        into.mkdirs()
        val tar = TarReader(input)
        while (true) {
            val e = tar.next() ?: break
            val out = File(into, e.name)
            if (e.isDirectory) out.mkdirs() else ops.write(tar.stream, out)
        }
    }

    private fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val MANIFEST = "manifest.json"
        const val SIG = "manifest.json.sig"
        private const val CURRENT = "current"
        private const val PREVIOUS = "previous"
        private const val STAGING = ".staging"
        /** Present from commit until confirm or rollback. */
        private const val UNCHECKED = "unchecked"
        /** Present while [PREVIOUS] names a version that was itself never checked. */
        private const val PREVIOUS_UNCHECKED = "previous-unchecked"
        /** "<version>" whose probe route failed at install (see [confirm]). */
        private const val ROUTING_BROKEN = "routing-broken"
        /** "<version>" whose probe route is running (see [beginProbe]). */
        private const val PROBING = "probing"
        /** "<version> <n>": how many probes of that version started without finishing (see [probeStarts]). */
        private const val PROBE_STARTS = "probing-starts"
        private const val PARTIAL_MAX_AGE_MS = 7L * 24 * 3600 * 1000
        private val ID = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
        private val VERSION = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}(-[0-9]{1,4})?$")

        /** Σ bytes + Σ installedBytes of the phone files not in [reused] (by name), plus 10 % (spec §7.7). */
        fun requiredBytes(m: Manifest, reused: Set<String>): Long {
            val need = m.phoneFiles.filter { it.name !in reused }.sumOf { it.bytes + it.installedBytes }
            return need + need / 10
        }
    }
}
