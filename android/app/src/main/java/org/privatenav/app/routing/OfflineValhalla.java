package org.privatenav.app.routing;

import com.valhalla.valhalla.ValhallaActor;
import com.valhalla.valhalla.ValhallaActorProviding;
import com.valhalla.valhalla.http.ValhallaHttpClient;
import com.valhalla.valhalla.http.ValhallaHttpResponse;

/**
 * Opens valhalla-mobile's actor with an HTTP client that never connects (spec §4, §15.2). The actor and its client
 * are Kotlin-internal in the AAR (public in bytecode), so this small part is Java; the rest of the app sees only
 * {@link ValhallaEngine}.
 */
final class OfflineValhalla implements ValhallaEngine {
    private final ValhallaActorProviding actor;

    /** The actor for a config file (no tile_url), given {@link Offline} as its tile client: never the app's OkHttp. */
    OfflineValhalla(String configPath) {
        actor = new ValhallaActor(configPath, new Offline());
    }

    @Override
    public String route(String requestJson) {
        return actor.route(requestJson);
    }

    @Override
    public void close() throws java.io.IOException {
        actor.close();
    }

    /** For tests: whether a call of the client handed to Valhalla can succeed (it can't, and it never connects). */
    static boolean clientCanFetch(String url) {
        Offline c = new Offline();
        return c.get(url, 0L, 0L, false).success || c.head(url, 0).success;
    }

    /** Valhalla's tile client, refusing every call at once without opening a connection. */
    static final class Offline extends ValhallaHttpClient {
        Offline() {
            super(0, 0);
        }

        @Override
        public ValhallaHttpResponse get(String url, long rangeOffset, long rangeSize, boolean gzipped) {
            return refused();
        }

        @Override
        public ValhallaHttpResponse head(String url, int header) {
            return refused();
        }

        private static ValhallaHttpResponse refused() {
            return new ValhallaHttpResponse(false, 0, 0L, new byte[0]);
        }
    }
}
