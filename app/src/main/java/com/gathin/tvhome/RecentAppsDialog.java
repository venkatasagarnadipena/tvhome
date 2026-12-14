package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TV-friendly Recent Apps & RAM Management popup opened from the top-bar memory pill.
 * Dynamically polls RAM usage while open, lists recently used apps (UsageStatsManager when
 * granted, plus LastOpened), and lets the user close background apps or clear recent entries.
 */
final class RecentAppsDialog {

    private static final long RAM_POLL_MS = 2000L;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private final Activity activity;
    private final Runnable onDismissed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private PopupWindow popup;
    private TextView ramSummary;
    private ProgressBar ramBar;
    private TextView usageHint;
    private TextView btnUsageAccess;
    private RecyclerView listView;
    private TextView emptyView;
    private RecentAdapter adapter;
    private boolean closed;
    private final List<Row> rows = new ArrayList<>();

    private final Runnable ramTick = new Runnable() {
        @Override
        public void run() {
            if (closed) return;
            refreshRam();
            main.postDelayed(this, RAM_POLL_MS);
        }
    };

    private static final class Row {
        final RecentApps.UsageEntry entry;
        final String label;
        final Drawable icon;
        final Intent launchIntent;

        Row(RecentApps.UsageEntry entry, String label, Drawable icon, Intent launchIntent) {
            this.entry = entry;
            this.label = label;
            this.icon = icon;
            this.launchIntent = launchIntent;
        }
    }

    RecentAppsDialog(Activity activity, Runnable onDismissed) {
        this.activity = activity;
        this.onDismissed = onDismissed;
    }

    void show(View anchor, boolean animations, boolean reducedMotion) {
        View root = LayoutInflater.from(activity).inflate(R.layout.dialog_recent_apps, null, false);
        ramSummary = root.findViewById(R.id.ramSummary);
        ramBar = root.findViewById(R.id.ramBar);
        usageHint = root.findViewById(R.id.usageHint);
        btnUsageAccess = root.findViewById(R.id.btnUsageAccess);
        listView = root.findViewById(R.id.recentList);
        emptyView = root.findViewById(R.id.emptyRecent);

        TextView btnCloseBg = root.findViewById(R.id.btnCloseBackground);
        TextView btnClearAll = root.findViewById(R.id.btnClearRecent);

        adapter = new RecentAdapter();
        listView.setLayoutManager(new LinearLayoutManager(activity));
        listView.setAdapter(adapter);

        btnCloseBg.setOnClickListener(v -> closeAllBackground());
        btnClearAll.setOnClickListener(v -> clearAllRecent());
        btnUsageAccess.setOnClickListener(v -> openUsageAccessSettings());

        float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(390 * density);
        popup = new PopupWindow(root, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        popup.setOnDismissListener(() -> {
            closed = true;
            main.removeCallbacks(ramTick);
            if (onDismissed != null) onDismissed.run();
        });

        if (animations) {
            root.setAlpha(0f);
            root.setPivotY(0f);
            root.setScaleY(0.92f);
            root.setTranslationY(-8 * density);
            popup.showAsDropDown(anchor, 0, Math.round(10 * density), Gravity.END);
            root.animate().alpha(1f).scaleY(1f).translationY(0f)
                    .setDuration(reducedMotion ? Motion.REDUCED_MS : 220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                    .start();
        } else {
            popup.showAsDropDown(anchor, 0, Math.round(10 * density), Gravity.END);
        }

        btnCloseBg.requestFocus();
        main.post(ramTick);
        loadApps();
    }

    void dismiss() {
        if (popup != null && popup.isShowing()) {
            popup.dismiss();
        }
    }

    private void refreshRam() {
        IO.execute(() -> {
            RecentApps.RamSnapshot snap = RecentApps.readRam(activity);
            main.post(() -> {
                if (closed) return;
                if (snap == null) {
                    ramSummary.setText(R.string.recent_apps_ram_unavailable);
                    ramBar.setProgress(0);
                } else {
                    ramSummary.setText(activity.getString(
                            R.string.recent_apps_ram_summary,
                            snap.usedMb, snap.availableMb, snap.totalMb, snap.percent));
                    ramBar.setProgress(snap.percent);
                }
            });
        });
    }

    private void loadApps() {
        IO.execute(() -> {
            PackageManager pm = activity.getPackageManager();
            Map<String, Intent> launchIntents = new HashMap<>();
            collectLaunchables(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, launchIntents);
            collectLaunchables(pm, Intent.CATEGORY_LAUNCHER, launchIntents);

            Set<String> allowed = new HashSet<>(launchIntents.keySet());
            Map<String, Long> usage = RecentApps.queryUsageStats(activity);
            Map<String, Long> lastOpened = RecentApps.readLastOpened(activity, allowed);
            Map<String, Long> cleared = RecentApps.readClearedCutoffs(activity);
            boolean hasUsage = RecentApps.hasUsageAccess(activity);

            List<RecentApps.UsageEntry> entries = RecentApps.mergeEntries(
                    usage, lastOpened, cleared, allowed, activity.getPackageName());

            List<Row> loaded = new ArrayList<>(entries.size());
            for (RecentApps.UsageEntry entry : entries) {
                Intent launch = launchIntents.get(entry.packageName);
                if (launch == null) continue;
                String label = entry.packageName;
                Drawable icon = null;
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(entry.packageName, 0);
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null && cs.length() > 0) label = cs.toString();
                    icon = pm.getApplicationIcon(ai);
                } catch (PackageManager.NameNotFoundException ignored) {
                    continue;
                }
                loaded.add(new Row(entry, label, icon, launch));
            }

            main.post(() -> {
                if (closed) return;
                rows.clear();
                rows.addAll(loaded);
                adapter.notifyDataSetChanged();
                updateEmptyAndHint(hasUsage);
            });
        });
    }

    private static void collectLaunchables(PackageManager pm, String category, Map<String, Intent> out) {
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(category);
        List<ResolveInfo> resolved = pm.queryIntentActivities(q, 0);
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (out.containsKey(pkg)) continue;
            Intent launch = new Intent(Intent.ACTION_MAIN)
                    .addCategory(category)
                    .setPackage(pkg)
                    .setClassName(pkg, ri.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            out.put(pkg, launch);
        }
    }

    private void updateEmptyAndHint(boolean hasUsage) {
        boolean isEmpty = rows.isEmpty();
        listView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        ViewGroup.LayoutParams lp = listView.getLayoutParams();
        float density = activity.getResources().getDisplayMetrics().density;
        lp.height = rows.size() > 4 ? Math.round(220 * density) : ViewGroup.LayoutParams.WRAP_CONTENT;
        listView.setLayoutParams(lp);
        int hintVis = hasUsage ? View.GONE : View.VISIBLE;
        usageHint.setVisibility(hintVis);
        btnUsageAccess.setVisibility(hintVis);
    }

    private void closeSingleApp(int position) {
        if (position < 0 || position >= rows.size()) return;
        Row row = rows.remove(position);
        adapter.notifyItemRemoved(position);
        updateEmptyAndHint(RecentApps.hasUsageAccess(activity));
        IO.execute(() -> {
            RecentApps.killBackgroundPackages(activity, Collections.singletonList(row.entry.packageName));
            RecentApps.markCleared(activity, row.entry.packageName, row.entry.lastUsedMs);
            main.post(() -> {
                if (closed) return;
                Toast.makeText(activity, activity.getString(R.string.recent_apps_closed_one, row.label), Toast.LENGTH_SHORT).show();
                refreshRam();
            });
        });
    }

    private void closeAllBackground() {
        List<String> targets = new ArrayList<>(rows.size());
        for (Row r : rows) targets.add(r.entry.packageName);
        IO.execute(() -> {
            RecentApps.RamSnapshot before = RecentApps.readRam(activity);
            RecentApps.killBackgroundPackages(activity, targets);
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            RecentApps.RamSnapshot after = RecentApps.readRam(activity);
            long freed = (before != null && after != null)
                    ? Math.max(0L, after.availableMb - before.availableMb)
                    : 0L;
            main.post(() -> {
                if (closed) return;
                String msg = freed > 0
                        ? activity.getString(R.string.recent_apps_freed_mb, freed)
                        : activity.getString(R.string.recent_apps_cleared);
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
                refreshRam();
            });
        });
    }

    private void clearAllRecent() {
        List<RecentApps.UsageEntry> entries = new ArrayList<>(rows.size());
        List<String> targets = new ArrayList<>(rows.size());
        for (Row r : rows) {
            entries.add(r.entry);
            targets.add(r.entry.packageName);
        }
        rows.clear();
        adapter.notifyDataSetChanged();
        updateEmptyAndHint(RecentApps.hasUsageAccess(activity));
        IO.execute(() -> {
            RecentApps.killBackgroundPackages(activity, targets);
            RecentApps.markAllCleared(activity, entries);
            main.post(() -> {
                if (closed) return;
                Toast.makeText(activity, R.string.recent_apps_cleared, Toast.LENGTH_SHORT).show();
                refreshRam();
            });
        });
    }

    private void openApp(Row row) {
        try {
            LastOpened.record(activity, row.entry.packageName);
            activity.startActivity(row.launchIntent);
            dismiss();
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, activity.getString(R.string.cant_open, row.label), Toast.LENGTH_SHORT).show();
        }
    }

    private void openUsageAccessSettings() {
        try {
            activity.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            dismiss();
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    private final class RecentAdapter extends RecyclerView.Adapter<RecentAdapter.VH> {

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_recent_app, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            Row row = rows.get(position);
            h.name.setText(row.label);
            h.icon.setImageDrawable(row.icon);
            h.meta.setText(row.entry.lastUsedMs > 0
                    ? LastOpened.describe(activity, row.entry.lastUsedMs)
                    : activity.getString(R.string.recent_apps_used_recently));
            h.rowOpen.setOnClickListener(v -> openApp(row));
            h.btnClose.setOnClickListener(v -> closeSingleApp(h.getBindingAdapterPosition()));
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class VH extends RecyclerView.ViewHolder {
            final View rowOpen;
            final ImageView icon;
            final TextView name;
            final TextView meta;
            final TextView btnClose;

            VH(@NonNull View itemView) {
                super(itemView);
                rowOpen = itemView.findViewById(R.id.rowOpen);
                icon = itemView.findViewById(R.id.appIcon);
                name = itemView.findViewById(R.id.appName);
                meta = itemView.findViewById(R.id.appMeta);
                btnClose = itemView.findViewById(R.id.btnCloseApp);
            }
        }
    }
}
