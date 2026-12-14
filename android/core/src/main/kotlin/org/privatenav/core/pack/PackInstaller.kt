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
        val todo = stage(m, staging)
        if (freeBytes() < PackStore.requiredBytes(m, m.phoneFiles.map { it.name }.toSet() - todo.map { it.name }.toSet())) {
            throw PackInstallException(Reason.NOT_ENOUGH_SPACE)
        }
        val dl = downloader(source)
        for (file in todo) {
            val url = source.resolve(f.url, file.url) ?: throw PackInstallException(Reason.BAD_FORMAT)
            fetch { dl.download(url, file, File(staging, file.name)) { done, total -> progress(InstallProgress.Downloading(file.name, done, total)) } }
        }
        progress(InstallProgress.Verifying)
        return parse { store.commit(m.id, m.version, f.bytes, f.sig) }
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

    /**
     * Fills staging with what is already on the phone: files staged by an earlier, interrupted install (re-hashed)
     * and unchanged files from the current version (linked). Returns the files still to download.
     */
    internal suspend fun stage(m: Manifest, staging: File): List<PackFile> = withContext(Dispatchers.IO) {
        m.phoneFiles.filter { file ->
            currentCoroutineContext().ensureActive()
            val dest = File(staging, file.name)
            when {
                dest.isFile && dest.length() == file.installedBytes && sha256(dest) == file.installedSha256 -> false
                else -> {
                    dest.delete()
                    val same = store.reusable(m.id, file)
                    if (same != null) store.linkOrCopy(same, dest)
                    same == null
                }
            }
        }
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
        throw PackInstallException(Reason.DOWNLOAD, e)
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
