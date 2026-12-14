package org.privatenav.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.Discovery
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerRegistry

/** Server checker used by the repository and screens (a fake in tests). */
fun interface ServerChecker {
    suspend fun check(address: String): CheckResult
}

fun Discovery.asChecker() = ServerChecker { check(it) }

/**
 * The user's saved servers. The app's allowlist always equals the hosts of these servers and nothing else.
 */
class ServerRepository(
    private val settings: SettingsStore,
    private val discovery: ServerChecker,
    private val allowlist: HostAllowlist,
) {
    private val mutex = Mutex()
    private val _servers = MutableStateFlow<List<Server>>(emptyList())
    val servers: StateFlow<List<Server>> = _servers.asStateFlow()
    private val _registry = MutableStateFlow(ServerRegistry(emptyList()))
    val registry: StateFlow<ServerRegistry> = _registry.asStateFlow()

    /** Loads saved servers from cached info, without contacting anyone. */
    suspend fun load() = mutex.withLock {
        val addresses = settings.current().serverAddresses
        publish(addresses.mapNotNull { a -> settings.cachedInfo(a)?.let { Server.from(a, it) } })
    }

    /** Re-checks each saved server; keeps the cached info for one that can't be reached. */
    suspend fun refresh() {
        val addresses = settings.current().serverAddresses
        val fresh = addresses.mapNotNull { a ->
            when (val r = discovery.check(a)) {
                is CheckResult.Found -> {
                    settings.cacheInfo(a, r.server.info)
                    Server.from(a, r.server.info)
                }
                else -> settings.cachedInfo(a)?.let { Server.from(a, it) }
            }
        }
        mutex.withLock {
            // Keep the user's current order; ignore servers removed while checking.
            val now = settings.current().serverAddresses
            publish(now.mapNotNull { a -> fresh.firstOrNull { it.address == a } ?: _servers.value.firstOrNull { it.address == a } })
        }
    }

    suspend fun add(server: Server, makePrimary: Boolean) = mutex.withLock {
        settings.cacheInfo(server.address, server.info)
        settings.update { s ->
            val rest = s.serverAddresses.filterNot { it == server.address }
            s.copy(serverAddresses = if (makePrimary) listOf(server.address) + rest else rest + server.address)
        }
        val rest = _servers.value.filterNot { it.address == server.address }
        publish(if (makePrimary) listOf(server) + rest else rest + server)
    }

    suspend fun makePrimary(address: String) = mutex.withLock {
        val s = _servers.value.firstOrNull { it.address == address } ?: return@withLock
        settings.update { st -> st.copy(serverAddresses = listOf(address) + st.serverAddresses.filterNot { it == address }) }
        publish(listOf(s) + _servers.value.filterNot { it.address == address })
    }

    suspend fun remove(address: String) = mutex.withLock {
        settings.update { s -> s.copy(serverAddresses = s.serverAddresses.filterNot { it == address }) }
        settings.forgetInfo(address)
        publish(_servers.value.filterNot { it.address == address })
    }

    private fun publish(list: List<Server>) {
        allowlist.set(list.flatMap { it.hosts }.toSet())
        _servers.value = list
        _registry.value = ServerRegistry(list)
    }
}
