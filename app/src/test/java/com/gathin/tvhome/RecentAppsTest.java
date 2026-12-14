package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class RecentAppsTest {

    @Test
    public void snapshotFromBytesComputesUsedAvailableAndPercent() {
        long mb = 1024L * 1024L;
        RecentApps.RamSnapshot snap = RecentApps.snapshotFromBytes(2000L * mb, 500L * mb);
        assertNotNull(snap);
        assertEquals(1500L, snap.usedMb);
        assertEquals(500L, snap.availableMb);
        assertEquals(2000L, snap.totalMb);
        assertEquals(75, snap.percent);
    }

    @Test
    public void snapshotFromBytesRejectsInvalidInputs() {
        assertNull(RecentApps.snapshotFromBytes(0L, 100L));
        assertNull(RecentApps.snapshotFromBytes(1000L, -1L));
    }

    @Test
    public void snapshotFromMemInfoComputesAvailable() {
        RecentApps.RamSnapshot snap = RecentApps.snapshotFromMemInfo(new long[]{935L, 1467L});
        assertNotNull(snap);
        assertEquals(935L, snap.usedMb);
        assertEquals(532L, snap.availableMb);
        assertEquals(1467L, snap.totalMb);
        assertEquals(64, snap.percent);
    }

    @Test
    public void mergeEntriesPrioritizesNewestExcludesSelfAndCleared() {
        Map<String, Long> primary = new HashMap<>();
        primary.put("com.google.android.youtube.tv", 5000L);
        primary.put("com.gathin.tvhome", 9000L); // own package: excluded
        primary.put("com.netflix.ninja", 3000L); // cleared at 3000L: excluded
        primary.put("com.uninstalled.app", 8000L); // not in allowed: excluded

        Map<String, Long> secondary = new HashMap<>();
        secondary.put("com.google.android.youtube.tv", 2000L); // older than primary
        secondary.put("org.xbmc.kodi", 7000L);

        Map<String, Long> cleared = new HashMap<>();
        cleared.put("com.netflix.ninja", 3000L);
        cleared.put("org.xbmc.kodi", 6000L); // re-opened after clear (7000 > 6000): included

        Set<String> allowed = new HashSet<>(Arrays.asList(
                "com.google.android.youtube.tv",
                "com.netflix.ninja",
                "org.xbmc.kodi",
                "com.gathin.tvhome"
        ));

        List<RecentApps.UsageEntry> merged = RecentApps.mergeEntries(
                primary, secondary, cleared, allowed, "com.gathin.tvhome");

        assertEquals(2, merged.size());
        assertEquals("org.xbmc.kodi", merged.get(0).packageName);
        assertEquals(7000L, merged.get(0).lastUsedMs);
        assertEquals("com.google.android.youtube.tv", merged.get(1).packageName);
        assertEquals(5000L, merged.get(1).lastUsedMs);
    }

    @Test
    public void mergeEntriesCapsAtMaxEntries() {
        Map<String, Long> primary = new HashMap<>();
        Set<String> allowed = new HashSet<>();
        for (int i = 0; i < RecentApps.MAX_ENTRIES + 10; i++) {
            String pkg = "com.example.app" + i;
            primary.put(pkg, 1000L + i);
            allowed.add(pkg);
        }

        List<RecentApps.UsageEntry> merged = RecentApps.mergeEntries(
                primary, Collections.emptyMap(), Collections.emptyMap(), allowed, "com.gathin.tvhome");

        assertEquals(RecentApps.MAX_ENTRIES, merged.size());
    }
}
