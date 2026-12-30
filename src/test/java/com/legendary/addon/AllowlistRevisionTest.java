package com.legendary.addon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllowlistRevisionTest {

    @Test
    void reloadSnapshotIsApplicableWhenNoMutationOccurred() {
        assertTrue(AllowlistManager.isSnapshotCurrent(4L, 4L));
    }

    @Test
    void staleReloadSnapshotCannotReplaceNewerAllowOrDisallowMutation() {
        assertFalse(AllowlistManager.isSnapshotCurrent(4L, 5L));
        assertFalse(AllowlistManager.isSnapshotCurrent(0L, 1L));
    }
}
