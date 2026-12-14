package org.privatenav.core.pack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException

sealed interface InstallProgress {
    data class Downloading(val file: String, val done: Long, val total: Long) : InstallProgress
    data object Verifying : InstallProgress
}

/** The newest catalog `updated` seen per catalog URL (anti-rollback, spec §7.7). */
interface CatalogSeen {
    fun get(url: String): String?
    fun put(url: String, updated: String)
}

class PackInstallException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason { BAD_SIGNATURE, OLDER_CATALOG, OLDER_PACK, NOT_ENOUGH_SPACE, ID_MISMATCH, DOWNLOAD, INCOMPATIBLE, BAD_FORMAT }
}

/**
 * Catalog → manifest → files → [PackStore.commit] (spec §7.7). Every catalog and manifest must verify against
 * [verifier] before it is parsed; every file is hashed by the downloader before it reaches staging. Commit is not
 * confirm: the caller confirms (or rolls back) after its own checks.
 *
 * [engineValhallaVersion] is the Valhalla the app's routing engine bundles; a pack built by a different major.minor
 * is refused. Null skips the check (no engine in the app yet).
 */
class PackInstaller(
    internal val store: PackStore,
    private val verifier: () -> SignatureVerifier,
    private val downloader: (PackSource) -> PackDownloader,
    internal val freeBytes: () -> Long,
    private val seen: CatalogSeen,
    private val engineValhallaVersion: String? = null,
) {
    internal class Fetched(val manifest: Manifest, val bytes: ByteArray, val sig: ByteArray, val url: HttpUrl)

    suspend fun catalog(source: PackSource): Catalog {
        val dl = downloader(source)
        val url = source.catalogUrl
        val sigUrl = source.resolve(url, url.pathSegments.last() + SIG_SUFFIX) ?: throw PackInstallException(Reason.BAD_FORMAT)
        val bytes = fetch { dl.fetchSmall(url, MAX_JSON) }
        val sig = fetch { dl.fetchSmall(sigUrl, MAX_SIG) }
        if (!verifier().verify(bytes, sig)) throw PackInstallException(Reason.BAD_SIGNATURE)
        val cat = parse { PackFormat.parseCatalog(bytes) }
        val updated = instant(cat.updated)
        val key = url.toString()
        val last = seen.get(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }
        if (last != null && updated < last) throw PackInstallException(Reason.OLDER_CATALOG)
        if (last == null || updated > last) seen.put(key, cat.updated)
        return cat
    }

    suspend fun manifest(source: PackSource, entry: CatalogEntry): Pair<Manifest, ByteArray> =
        fetchManifest(source, entry).let { it.manifest to it.sig }

    suspend fun install(
        source: PackSource,
        entry: CatalogEntry,
        allowOlder: Boolean = false,
        progress: (InstallProgress) -> Unit = {},
    ): InstalledPack {
        val f = fetchManifest(source, entry)
        val m = f.manifest
        checkInstallable(m, allowOlder)?.let { return it }
        val staging = store.staging(m.id, m.version)
        try {
            val plan = plan(m, staging)
            val reused = m.phoneFiles.map { it.name }.toSet() - plan.todo.map { it.name }.toSet()
            // Space is checked before anything is linked or copied into staging (a copy takes space too).
            if (freeBytes() < PackStore.requiredBytes(m, reused - plan.copies)) throw PackInstallException(Reason.NOT_ENOUGH_SPACE)
            plan.link(store)
            val dl = downloader(source)
            for (file in plan.todo) {
                val url = source.resolve(f.url, file.url) ?: throw PackInstallException(Reason.BAD_FORMAT)
                fetch { dl.download(url, file, File(staging, file.name)) { done, total -> progress(InstallProgress.Downloading(file.name, done, total)) } }
            }
        } catch (e: PackInstallException) {
            // Out of space: free what this install took (its staging and partial files), the installed version stays.
            if (e.reason == Reason.NOT_ENOUGH_SPACE) {
                staging.deleteRecursively()
                m.phoneFiles.forEach { File(store.partialDir, "${it.sha256}.part").delete() }
            }
            throw e
        }
        progress(InstallProgress.Verifying)
        return parse {
            try {
                store.commit(m.id, m.version, f.bytes, f.sig)
            } catch (e: IOException) {
                // A write or move that failed with the disk nearly full is "not enough space" (spec §7.2), not a
                // dropped connection. The staged files are kept for Try again (see PackStore.commit).
                if (e !is PackFormatException && freeBytes() < PackStore.requiredBytes(m, emptySet())) {
                    throw PackInstallException(Reason.NOT_ENOUGH_SPACE, e)
                }
                throw e
            }
        }
    }

    /**
     * Compatibility and anti-rollback checks shared with import. Returns the installed pack when this exact version
     * is already current (nothing to do).
     */
    internal fun checkInstallable(m: Manifest, allowOlder: Boolean): InstalledPack? {
        engineValhallaVersion?.let { engine ->
            if (majorMinor(engine) != majorMinor(m.valhallaVersion)) throw PackInstallException(Reason.INCOMPATIBLE)
        }
        val cur = store.current(m.id) ?: return null
        if (cur.version == m.version) return cur
        if (!allowOlder && instant(m.builtAt) < instant(cur.manifest.builtAt)) throw PackInstallException(Reason.OLDER_PACK)
        return null
    }

    /** What staging still needs: files to download, and unchanged files to take from the current version. */
    internal class StagePlan(val todo: List<PackFile>, private val reuse: Map<File, File>, val copies: Set<String>) {
        /** [reuse] is keyed by the staged file (dest → source), so two new files with the same content both get one. */
        fun link(store: PackStore) = reuse.forEach { (to, from) -> store.linkOrCopy(from, to) }
    }

    /**
     * Looks at what is already on the phone, without writing: files staged by an earlier, interrupted install
     * (re-hashed; kept) and unchanged files of the current version (to link). [StagePlan.copies] are reused files that
     * can't be hard-linked (another filesystem), so they need space like a download.
     */
    internal suspend fun plan(m: Manifest, staging: File): StagePlan = withContext(Dispatchers.IO) {
        val reuse = LinkedHashMap<File, File>()
        val copies = HashSet<String>()
        val todo = m.phoneFiles.filter { file ->
            currentCoroutineContext().ensureActive()
            val dest = File(staging, file.name)
            if (dest.isFile && dest.length() == file.installedBytes && sha256(dest) == file.installedSha256) return@filter false
            dest.delete()
            val same = store.reusable(m.id, file) ?: return@filter true
            reuse[dest] = same
            if (!store.canLink(same, staging)) copies += file.name
            false
        }
        StagePlan(todo, reuse, copies)
    }

    internal fun verifyManifest(bytes: ByteArray, sig: ByteArray): Manifest {
        if (!verifier().verify(bytes, sig)) throw PackInstallException(Reason.BAD_SIGNATURE)
        return parse { PackFormat.parseManifest(bytes) }
    }

    private suspend fun fetchManifest(source: PackSource, entry: CatalogEntry): Fetched {
        val dl = downloader(source)
        val url = source.resolve(source.catalogUrl, entry.manifest) ?: throw PackInstallException(Reason.BAD_FORMAT)
        val sigUrl = source.resolve(url, url.pathSegments.last() + SIG_SUFFIX) ?: throw PackInstallException(Reason.BAD_FORMAT)
        val bytes = fetch { dl.fetchSmall(url, MAX_JSON) }
        val sig = fetch { dl.fetchSmall(sigUrl, MAX_SIG) }
        val m = verifyManifest(bytes, sig)
        if (m.id != entry.id || m.version != entry.version) throw PackInstallException(Reason.ID_MISMATCH)
        return Fetched(m, bytes, sig, url)
    }

    private suspend fun <T> fetch(block: suspend () -> T): T = try {
        block()
    } catch (e: PackDownloadException) {
        currentCoroutineContext().ensureActive()
        throw PackInstallException(if (e.kind == PackDownloadException.Kind.STORAGE) Reason.NOT_ENOUGH_SPACE else Reason.DOWNLOAD, e)
    }

    private inline fun <T> parse(block: () -> T): T = try {
        block()
    } catch (e: PackFormatException) {
        throw PackInstallException(Reason.BAD_FORMAT, e)
    }

    companion object {
        private const val SIG_SUFFIX = ".sig"
        internal const val MAX_JSON = 8L * 1024 * 1024
        internal const val MAX_SIG = 4096L

        private fun instant(s: String): Instant = try {
            Instant.parse(s)
        } catch (e: DateTimeParseException) {
            throw PackInstallException(Reason.BAD_FORMAT, e)
        }

        internal fun majorMinor(v: String): String = v.trim().split('.').take(2).joinToString(".")

        internal fun sha256(f: File): String {
            val d = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    d.update(buf, 0, n)
                }
            }
            return PackDownloader.hex(d.digest())
        }
    }
}

private typealias Reason = PackInstallException.Reason
