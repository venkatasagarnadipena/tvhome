package com.gathin.tvhome;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.text.format.DateUtils;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure logic and Android helpers for the Recent Apps & RAM Management dialog.
 *
 * Reads live RAM usage (preferring {@link ActivityManager.MemoryInfo} and falling back to
 * {@link MemInfo}), merges recent app timestamps from {@link UsageStatsManager} (when Usage Access
 * is granted) and {@link LastOpened} (always available), tracks dismissed/cleared entries in
 * {@code SharedPreferences}, and closes cached background apps via {@link ActivityManager#killBackgroundProcesses}.
 */
final class RecentApps {

    private static final String PREFS = "recent_apps_state";
    private static final String KEY_CLEARED_PREFIX = "cleared_";
    private static final long USAGE_WINDOW_MS = 7L * DateUtils.DAY_IN_MILLIS;
    static final int MAX_ENTRIES = 32;

    private RecentApps() {}

    /** Snapshot of device RAM in megabytes. */
    static final class RamSnapshot {
        final long usedMb;
        final long availableMb;
        final long totalMb;
        final int percent;

        RamSnapshot(long usedMb, long availableMb, long totalMb, int percent) {
            this.usedMb = usedMb;
            this.availableMb = availableMb;
            this.totalMb = totalMb;
            this.percent = percent;
        }
    }

    /** Recent app entry ordered by {@code lastUsedMs} descending. */
    static final class UsageEntry {
        final String packageName;
        final long lastUsedMs;

        UsageEntry(String packageName, long lastUsedMs) {
            this.packageName = packageName;
            this.lastUsedMs = lastUsedMs;
        }
    }

    /** Computes a {@link RamSnapshot} from total and available byte counts. */
    static RamSnapshot snapshotFromBytes(long totalBytes, long availBytes) {
        if (totalBytes <= 0 || availBytes < 0) return null;
        long totalMb = totalBytes / (1024L * 1024L);
        long availableMb = Math.min(totalMb, availBytes / (1024L * 1024L));
        long usedMb = Math.max(0L, totalMb - availableMb);
        int percent = totalMb > 0 ? (int) Math.min(100L, Math.round((usedMb * 100.0) / totalMb)) : 0;
        return new RamSnapshot(usedMb, availableMb, totalMb, percent);
    }

    /** Computes a {@link RamSnapshot} from {@link MemInfo#usedOfTotalMb(Iterable)} output. */
    static RamSnapshot snapshotFromMemInfo(long[] usedTotalMb) {
        if (usedTotalMb == null || usedTotalMb.length < 2 || usedTotalMb[1] <= 0) return null;
        long usedMb = Math.max(0L, usedTotalMb[0]);
        long totalMb = usedTotalMb[1];
        long availableMb = Math.max(0L, totalMb - usedMb);
        int percent = (int) Math.min(100L, Math.round((usedMb * 100.0) / totalMb));
        return new RamSnapshot(usedMb, availableMb, totalMb, percent);
    }

    /**
     * Merges usage timestamps from multiple sources (e.g. UsageStats + LastOpened), keeps the newest
     * timestamp per package, filters out {@code ownPackage} and any entry whose timestamp is not
     * newer than its cleared cutoff, and sorts newest-first up to {@link #MAX_ENTRIES}.
     */
    static List<UsageEntry> mergeEntries(
            Map<String, Long> primaryTimestamps,
            Map<String, Long> secondaryTimestamps,
            Map<String, Long> clearedCutoffs,
            Set<String> allowedPackages,
            String ownPackage) {
        Map<String, Long> merged = new HashMap<>();
        collectTimestamps(merged, secondaryTimestamps);
        collectTimestamps(merged, primaryTimestamps);

        List<UsageEntry> result = new ArrayList<>();
        for (Map.Entry<String, Long> e : merged.entrySet()) {
            String pkg = e.getKey();
            long when = e.getValue() != null ? e.getValue() : 0L;
            if (pkg == null || pkg.isEmpty() || pkg.equals(ownPackage) || when <= 0L) continue;
            if (allowedPackages != null && !allowedPackages.contains(pkg)) continue;
            Long cutoff = clearedCutoffs != null ? clearedCutoffs.get(pkg) : null;
            if (cutoff != null && when <= cutoff) continue;
            result.add(new UsageEntry(pkg, when));
        }

        Collections.sort(result, (a, b) -> {
            int cmp = Long.compare(b.lastUsedMs, a.lastUsedMs);
            return cmp != 0 ? cmp : a.packageName.compareTo(b.packageName);
        });
        if (result.size() > MAX_ENTRIES) {
            return new ArrayList<>(result.subList(0, MAX_ENTRIES));
        }
        return result;
    }

    private static void collectTimestamps(Map<String, Long> target, Map<String, Long> source) {
        if (source == null) return;
        for (Map.Entry<String, Long> e : source.entrySet()) {
            String pkg = e.getKey();
            Long when = e.getValue();
            if (pkg == null || when == null || when <= 0L) continue;
            Long prev = target.get(pkg);
            if (prev == null || when > prev) {
                target.put(pkg, when);
            }
        }
    }

    /** Reads live RAM usage from {@link ActivityManager} or falls back to {@code /proc/meminfo}. */
    static RamSnapshot readRam(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            RamSnapshot snap = snapshotFromBytes(mi.totalMem, mi.availMem);
            if (snap != null) return snap;
        }
        List<String> lines = new ArrayList<>(12);
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null && lines.size() < 20) {
                lines.add(line);
            }
            return snapshotFromMemInfo(MemInfo.usedOfTotalMb(lines));
        } catch (IOException e) {
            return null;
        }
    }

    /** Returns true if Usage Access ({@code PACKAGE_USAGE_STATS}) is currently granted to this app. */
    static boolean hasUsageAccess(Context ctx) {
        AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;
        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
        } else {
            mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
        }
        if (mode == AppOpsManager.MODE_DEFAULT) {
            return ctx.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    /** Queries recent app timestamps from {@link UsageStatsManager} when Usage Access is granted. */
    static Map<String, Long> queryUsageStats(Context ctx) {
        if (!hasUsageAccess(ctx)) return Collections.emptyMap();
        UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return Collections.emptyMap();
        long now = System.currentTimeMillis();
        List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - USAGE_WINDOW_MS, now);
        if (stats == null || stats.isEmpty()) return Collections.emptyMap();
        Map<String, Long> out = new HashMap<>();
        for (UsageStats s : stats) {
            if (s == null || s.getPackageName() == null) continue;
            long lastUsed = s.getLastTimeUsed();
            if (lastUsed <= 0L) continue;
            Long prev = out.get(s.getPackageName());
            if (prev == null || lastUsed > prev) {
                out.put(s.getPackageName(), lastUsed);
            }
        }
        return out;
    }

    /** Reads {@link LastOpened} timestamps for a given set of installed packages. */
    static Map<String, Long> readLastOpened(Context ctx, Set<String> packages) {
        Map<String, Long> out = new HashMap<>();
        if (packages == null) return out;
        for (String pkg : packages) {
            long when = LastOpened.get(ctx, pkg);
            if (when > 0L) out.put(pkg, when);
        }
        return out;
    }

    /** Returns the per-package cleared cutoff timestamps stored in {@code SharedPreferences}. */
    static Map<String, Long> readClearedCutoffs(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Map<String, ?> all = p.getAll();
        Map<String, Long> out = new HashMap<>();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            if (e.getKey().startsWith(KEY_CLEARED_PREFIX) && e.getValue() instanceof Long) {
                out.put(e.getKey().substring(KEY_CLEARED_PREFIX.length()), (Long) e.getValue());
            }
        }
        return out;
    }

    /** Marks a single package as cleared up to {@code lastUsedMs} (or now if higher). */
    static void markCleared(Context ctx, String pkg, long lastUsedMs) {
        long cutoff = Math.max(lastUsedMs, System.currentTimeMillis());
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_CLEARED_PREFIX + pkg, cutoff)
                .apply();
    }

    /** Marks all provided entries as cleared. */
    static void markAllCleared(Context ctx, List<UsageEntry> entries) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        long now = System.currentTimeMillis();
        for (UsageEntry entry : entries) {
            ed.putLong(KEY_CLEARED_PREFIX + entry.packageName, Math.max(entry.lastUsedMs, now));
        }
        ed.apply();
    }

    /** Kills cached/background processes for the given packages. */
    static void killBackgroundPackages(Context ctx, List<String> packages) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null || packages == null) return;
        for (String pkg : packages) {
            if (pkg != null && !pkg.isEmpty() && !pkg.equals(ctx.getPackageName())) {
                am.killBackgroundProcesses(pkg);
            }
        }
    }
}
