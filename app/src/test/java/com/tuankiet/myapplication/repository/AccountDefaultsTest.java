package com.tuankiet.myapplication.repository;

import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountDefaultsTest {
    @Test public void emptyInstallHasTwoDisconnectedZeroFollowerChannels() {
        List<SocialAccount> rows = MockDataRepository.withDisconnectedDefaults(Collections.emptyList());
        assertEquals(2, rows.size());
        assertEquals(SocialPlatform.FACEBOOK, rows.get(0).getPlatform());
        assertEquals(SocialPlatform.THREADS, rows.get(1).getPlatform());
        for (SocialAccount row : rows) {
            assertFalse(row.isConnected());
            assertEquals(0, row.getFollowerCount());
            assertEquals("", row.getHandle());
        }
    }
    @Test public void existingAccountsArePreservedWithoutDuplicatePlatformsOrMutation() {
        SocialAccount saved = new SocialAccount("real", SocialPlatform.FACEBOOK, "My page", "@page", true, 123, "M", "");
        List<SocialAccount> stored = Collections.singletonList(saved);
        List<SocialAccount> result = MockDataRepository.withDisconnectedDefaults(stored);
        assertEquals(1, stored.size());
        assertEquals(2, result.size());
        assertSame(saved, result.get(0));
        assertTrue(result.get(0).isConnected());
        assertEquals(123, result.get(0).getFollowerCount());
    }
}
