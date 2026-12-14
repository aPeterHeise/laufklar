package de.laufklar.app.community;

import de.pheise.vibemarket.SharedSpaceSession;
import de.pheise.vibemarket.VibeMarket;
import java.util.Map;
import java.util.Set;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function4;
import org.json.JSONObject;

// Test-only bridge to the Kotlin SDK's internal request fixture. No global URL or TLS overrides.
final class SpaceFixture {
    static SharedSpaceSession offline(VibeMarket sdk, String origin,
            Function4<String, Map<String, String>, JSONObject, Continuation<? super JSONObject>, Object> send) {
        return new SharedSpaceSession(sdk, Set.of(origin), send);
    }
}
