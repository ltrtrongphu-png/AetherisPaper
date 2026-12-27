package com.legendary.addon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockGuardListenerTest {

    @Test
    void cancelledEventsDoNotMutateContainerTracking() {
        assertFalse(BlockGuardListener.shouldProcess(true),
                "a cancelled break/place/explosion must not change tracked container state");
    }

    @Test
    void committedEventsMayUpdateContainerTracking() {
        assertTrue(BlockGuardListener.shouldProcess(false),
                "a committed world change must update tracked container state");
    }
}
