package org.privatenav.core.net

import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** The only hosts the app may contact: the chosen server(s) and their service hosts. Thread-safe. */
class HostAllowlist {
    private val hosts = AtomicReference<Set<String>>(emptySet())

    fun set(hosts: Set<String>) {
        this.hosts.set(hosts.map { it.lowercase(Locale.ROOT) }.toSet())
    }

    fun allows(host: String): Boolean = host.lowercase(Locale.ROOT) in hosts.get()

    fun current(): Set<String> = hosts.get()

    companion object {
        fun single(host: String): HostAllowlist = HostAllowlist().also { it.set(setOf(host)) }
    }
}

class BlockedHostException(host: String) : IOException("blocked host $host")
