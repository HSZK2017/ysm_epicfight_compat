package com.ysmef.compat.network;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Locks the boundary validation of {@link ModelSyncClient}.
 *
 * <p>The model-sync packet is written by the connected server and applied on the
 * client; the value is later spent as a relative path on the render thread. The
 * registry therefore refuses a value that is not a legal model path when it arrives,
 * not when a filesystem call throws mid-frame. Regression for the audit finding
 * "network-supplied model id reaches Paths.get unvalidated".
 */
class ModelSyncClientTest {

    private static final UUID PLAYER = new UUID(0x1234L, 0x5678L);

    @AfterEach
    void clearRegistry() {
        // The registry is a static owned by the client; no test may leak into the next.
        ModelSyncClient.clear();
    }

    @Test
    void anEntryWhoseModelIdIsNotALegalPathIsNotStored() {
        ModelSyncClient.applySyncedModel(PLAYER, "a?b", "", false);

        assertNull(ModelSyncClient.getSyncedModel(PLAYER),
                "an id Windows cannot represent must be refused at the packet boundary, not stored "
                        + "and thrown out of Paths.get on the render thread");
    }

    @Test
    void anOrdinaryEntryIsStillStored() {
        ModelSyncClient.applySyncedModel(PLAYER, "group/model_a", "tex/skin", false);

        ModelSyncClient.SyncedModel stored = ModelSyncClient.getSyncedModel(PLAYER);
        assertNotNull(stored);
        assertEquals("group/model_a", stored.modelId());
        assertEquals("tex/skin", stored.textureName());
    }

    @Test
    void theNoModelSentinelIsUnaffected() {
        ModelSyncClient.applySyncedModel(PLAYER, "group/model_a", "", false);
        ModelSyncClient.applySyncedModel(PLAYER, "", "", true);

        ModelSyncClient.SyncedModel stored = ModelSyncClient.getSyncedModel(PLAYER);
        assertNotNull(stored);
        assertEquals("", stored.modelId());
    }
}
