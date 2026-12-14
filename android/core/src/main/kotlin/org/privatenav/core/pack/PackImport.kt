package org.privatenav.core.pack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Installs a `.pnpack` (spec §7.7, offline transfer): a plain ustar whose first two entries are `manifest.json` and
 * `manifest.json.sig`, then each phone file under its `url` name. The tar is streamed. The signature is checked
 * before anything is written, and each file goes through the downloader's [PackDownloader.verifyAndUnpack] (size,
 * hash, gzip limits). Unchanged files missing from the tar are taken from the installed version. Same checks as a
 * download: engine version, anti-rollback, free space. Commits, does not confirm.
 */
suspend fun PackInstaller.importTar(
    input: InputStream,
    allowOlder: Boolean = false,
    progress: (InstallProgress) -> Unit = {},
): InstalledPack = withContext(Dispatchers.IO) {
    try {
        val tar = TarReader(input)
        val manifestBytes = tar.readSmall(PackStore.MANIFEST, PackInstaller.MAX_JSON)
        val sig = tar.readSmall(PackStore.SIG, PackInstaller.MAX_SIG)
        val m = verifyManifest(manifestBytes, sig)
        checkInstallable(m, allowOlder)?.let { return@withContext it }
        val reusable = m.phoneFiles.associateWith { store.reusable(m.id, it) }
        val reusedNames = reusable.filterValues { it != null }.keys.map { it.name }.toSet()
        if (freeBytes() < PackStore.requiredBytes(m, reusedNames)) throw PackInstallException(PackInstallException.Reason.NOT_ENOUGH_SPACE)

        val existed = store.isStaged(m.id, m.version)
        val staging = store.staging(m.id, m.version)
        try {
            val byUrl = m.phoneFiles.associateBy { it.url }
            val got = HashSet<String>()
            while (true) {
                coroutineContext.ensureActive()
                val e = tar.next() ?: break
                val f = byUrl[e.name]
                if (e.isDirectory || f == null || !got.add(f.url) || e.size != f.bytes) throw TarException("unexpected entry ${e.name}")
                progress(InstallProgress.Downloading(f.name, 0, f.bytes))
                PackDownloader.verifyAndUnpack(tar.stream, f, File(staging, f.name))
                progress(InstallProgress.Downloading(f.name, f.bytes, f.bytes))
            }
            for (f in m.phoneFiles) {
                if (f.url in got) continue
                val from = reusable[f] ?: throw TarException("missing ${f.url}")
                store.linkOrCopy(from, File(staging, f.name))
            }
            progress(InstallProgress.Verifying)
            store.commit(m.id, m.version, manifestBytes, sig)
        } catch (e: Throwable) {
            if (!existed) staging.deleteRecursively()
            throw e
        }
    } catch (e: TarException) {
        throw PackInstallException(PackInstallException.Reason.BAD_FORMAT, e)
    } catch (e: PackFormatException) {
        throw PackInstallException(PackInstallException.Reason.BAD_FORMAT, e)
    } catch (e: PackDownloadException) {
        if (e.kind == PackDownloadException.Kind.STORAGE) throw PackInstallException(PackInstallException.Reason.NOT_ENOUGH_SPACE, e)
        // Size or hash wrong: the file in the archive is damaged.
        throw PackInstallException(PackInstallException.Reason.BAD_FORMAT, e)
    }
}

private fun TarReader.readSmall(name: String, max: Long): ByteArray {
    val e = next() ?: throw TarException("missing $name")
    if (e.name != name || e.isDirectory || e.size > max) throw TarException("expected $name first, got ${e.name}")
    val out = ByteArrayOutputStream(e.size.toInt())
    stream.copyTo(out)
    return out.toByteArray()
}
