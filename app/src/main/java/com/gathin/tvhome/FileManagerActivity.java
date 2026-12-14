package com.gathin.tvhome;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TV-friendly built-in File Manager supporting internal/USB browsing, file operations
 * (open, view, rename, move, copy, delete, new folder), and APK installation.
 */
public class FileManagerActivity extends Activity {

    private static final int REQ_STORAGE = 101;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout rootView;
    private TextView currentPathView;
    private LinearLayout storageRootsBar;
    private View storagePermissionBanner;
    private TextView btnPaste;
    private TextView btnCancelClipboard;
    private RecyclerView fileList;
    private TextView emptyFolder;
    private FileAdapter adapter;

    private List<FileBrowser.Root> roots = new ArrayList<>();
    private File currentRoot;
    private File currentDir;
    private final List<File> entries = new ArrayList<>();

    private File clipboardFile;
    private boolean clipboardMove;
    private File pendingApkInstall;
    private PopupWindow openPopup;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_manager);

        rootView = findViewById(R.id.fileManagerRoot);
        currentPathView = findViewById(R.id.currentPath);
        storageRootsBar = findViewById(R.id.storageRootsBar);
        storagePermissionBanner = findViewById(R.id.storagePermissionBanner);
        btnPaste = findViewById(R.id.btnPaste);
        btnCancelClipboard = findViewById(R.id.btnCancelClipboard);
        fileList = findViewById(R.id.fileList);
        emptyFolder = findViewById(R.id.emptyFolder);

        findViewById(R.id.btnUp).setOnClickListener(v -> navigateUp());
        findViewById(R.id.btnNewFolder).setOnClickListener(v -> promptNewFolder());
        findViewById(R.id.btnGrantStorage).setOnClickListener(v -> requestStorageAccess());
        btnPaste.setOnClickListener(v -> pasteClipboard());
        btnCancelClipboard.setOnClickListener(v -> clearClipboard());

        adapter = new FileAdapter();
        fileList.setLayoutManager(new LinearLayoutManager(this));
        fileList.setAdapter(adapter);

        loadRoots();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionBanner();
        if (currentDir != null) {
            refreshDirectory();
        }
        if (pendingApkInstall != null && canInstallPackages()) {
            File apk = pendingApkInstall;
            pendingApkInstall = null;
            launchApkInstaller(apk);
        }
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (openPopup != null && openPopup.isShowing()) {
                openPopup.dismiss();
                return true;
            }
            if (navigateUp()) return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void loadRoots() {
        roots = FileBrowser.storageRoots(this);
        storageRootsBar.removeAllViews();
        for (int i = 0; i < roots.size(); i++) {
            FileBrowser.Root r = roots.get(i);
            TextView pill = new TextView(new android.view.ContextThemeWrapper(this, R.style.TopButton), null, 0);
            pill.setText(r.label);
            pill.setSingleLine(true);
            float density = getResources().getDisplayMetrics().density;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(42 * density));
            lp.setMarginStart(i == 0 ? 0 : Math.round(10 * density));
            pill.setLayoutParams(lp);
            pill.setOnClickListener(v -> openRoot(r));
            storageRootsBar.addView(pill);
        }
        if (!roots.isEmpty()) {
            openRoot(roots.get(0));
        } else {
            openDirectory(Environment.getExternalStorageDirectory());
        }
    }

    private void openRoot(FileBrowser.Root root) {
        currentRoot = root.dir;
        openDirectory(root.dir);
    }

    private void openDirectory(File dir) {
        if (dir == null) return;
        currentDir = dir;
        currentPathView.setText(dir.getAbsolutePath());
        refreshDirectory();
    }

    private boolean navigateUp() {
        if (currentDir == null) return false;
        if (currentRoot != null && currentDir.equals(currentRoot)) return false;
        File parent = currentDir.getParentFile();
        if (parent != null && parent.isDirectory() && parent.canRead()) {
            openDirectory(parent);
            return true;
        }
        return false;
    }

    private void refreshDirectory() {
        File target = currentDir;
        if (target == null) return;
        IO.execute(() -> {
            List<File> listed = FileBrowser.listSorted(target);
            main.post(() -> {
                if (!target.equals(currentDir)) return;
                entries.clear();
                entries.addAll(listed);
                adapter.notifyDataSetChanged();
                boolean empty = entries.isEmpty();
                fileList.setVisibility(empty ? View.GONE : View.VISIBLE);
                emptyFolder.setVisibility(empty ? View.VISIBLE : View.GONE);
                if (!empty && !fileList.hasFocus()) {
                    fileList.post(() -> {
                        View first = fileList.getChildAt(0);
                        if (first != null) first.requestFocus();
                    });
                }
            });
        });
    }

    private void updatePermissionBanner() {
        boolean granted = hasStoragePermission();
        storagePermissionBanner.setVisibility(granted ? View.GONE : View.VISIBLE);
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                return;
            } catch (ActivityNotFoundException ignored) {
            }
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            updatePermissionBanner();
            refreshDirectory();
        }
    }

    private void onEntryClicked(File file) {
        if (file.isDirectory()) {
            openDirectory(file);
            return;
        }
        if (FileBrowser.isApk(file.getName())) {
            installApk(file);
            return;
        }
        if (FileBrowser.isTextFile(file.getName())) {
            showTextPreview(file);
            return;
        }
        if (FileBrowser.isImageFile(file.getName())) {
            showImagePreview(file);
            return;
        }
        openExternally(file);
    }

    private boolean canInstallPackages() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return getPackageManager().canRequestPackageInstalls();
        }
        return true;
    }

    private void installApk(File apk) {
        if (!canInstallPackages()) {
            pendingApkInstall = apk;
            Toast.makeText(this, R.string.file_manager_install_permission, Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        launchApkInstaller(apk);
    }

    private void launchApkInstaller(File apk) {
        Uri uri = TvFileProvider.uriFor(this, apk);
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void openExternally(File file) {
        Uri uri = TvFileProvider.uriFor(this, file);
        String mime = FileBrowser.mimeType(file.getName());
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.file_manager_no_viewer, Toast.LENGTH_SHORT).show();
        }
    }

    private void showTextPreview(File file) {
        IO.execute(() -> {
            String text;
            try {
                text = FileBrowser.readTextPreview(file);
            } catch (IOException e) {
                main.post(() -> Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show());
                return;
            }
            main.post(() -> {
                ScrollView scroll = new ScrollView(this);
                int pad = Math.round(18 * getResources().getDisplayMetrics().density);
                scroll.setPadding(pad, pad, pad, pad);
                TextView tv = new TextView(this);
                tv.setText(text);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(14f);
                scroll.addView(tv);
                new AlertDialog.Builder(this)
                        .setTitle(file.getName())
                        .setView(scroll)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private void showImagePreview(File file) {
        IO.execute(() -> {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 2;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bmp == null) {
                main.post(() -> openExternally(file));
                return;
            }
            main.post(() -> {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                int pad = Math.round(12 * getResources().getDisplayMetrics().density);
                iv.setPadding(pad, pad, pad, pad);
                new AlertDialog.Builder(this)
                        .setTitle(file.getName())
                        .setView(iv)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private void showContextMenu(File file, View anchor) {
        if (openPopup != null && openPopup.isShowing()) openPopup.dismiss();
        View panel = LayoutInflater.from(this).inflate(R.layout.popup_inputs, rootView, false);
        LinearLayout rows = panel.findViewById(R.id.rows);

        TextView header = new TextView(this);
        header.setText(file.getName());
        header.setTextColor(0x8CFFFFFF);
        header.setTextSize(12f);
        header.setSingleLine(true);
        int hPad = Math.round(12 * getResources().getDisplayMetrics().density);
        int vPad = Math.round(8 * getResources().getDisplayMetrics().density);
        header.setPadding(hPad, vPad, hPad, vPad);
        rows.addView(header);

        Runnable dismiss = () -> {
            if (openPopup != null) openPopup.dismiss();
        };

        if (FileBrowser.isApk(file.getName())) {
            addMenuRow(rows, getString(R.string.file_manager_install), () -> {
                dismiss.run();
                installApk(file);
            });
        } else {
            addMenuRow(rows, getString(R.string.file_manager_open), () -> {
                dismiss.run();
                onEntryClicked(file);
            });
            if (!file.isDirectory() && FileBrowser.isTextFile(file.getName())) {
                addMenuRow(rows, getString(R.string.file_manager_view_text), () -> {
                    dismiss.run();
                    showTextPreview(file);
                });
            }
        }
        addMenuRow(rows, getString(R.string.file_manager_rename), () -> {
            dismiss.run();
            promptRename(file);
        });
        addMenuRow(rows, getString(R.string.file_manager_move), () -> {
            dismiss.run();
            setClipboard(file, true);
        });
        addMenuRow(rows, getString(R.string.file_manager_copy), () -> {
            dismiss.run();
            setClipboard(file, false);
        });
        addMenuRow(rows, getString(R.string.file_manager_delete), () -> {
            dismiss.run();
            confirmDelete(file);
        });

        int width = Math.round(280 * getResources().getDisplayMetrics().density);
        openPopup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        openPopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        openPopup.setOutsideTouchable(true);
        openPopup.showAtLocation(rootView, Gravity.CENTER, 0, 0);
        if (rows.getChildCount() > 1) rows.getChildAt(1).requestFocus();
    }

    private void addMenuRow(LinearLayout rows, String label, Runnable action) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_input, rows, false);
        row.findViewById(R.id.icon).setVisibility(View.GONE);
        row.findViewById(R.id.dot).setVisibility(View.GONE);
        row.findViewById(R.id.status).setVisibility(View.GONE);
        TextView title = row.findViewById(R.id.title);
        title.setText(label);
        ((LinearLayout.LayoutParams) title.getLayoutParams()).setMarginStart(0);
        row.setOnClickListener(v -> action.run());
        rows.addView(row);
    }

    private void setClipboard(File file, boolean move) {
        clipboardFile = file;
        clipboardMove = move;
        btnPaste.setVisibility(View.VISIBLE);
        btnCancelClipboard.setVisibility(View.VISIBLE);
    }

    private void clearClipboard() {
        clipboardFile = null;
        clipboardMove = false;
        btnPaste.setVisibility(View.GONE);
        btnCancelClipboard.setVisibility(View.GONE);
    }

    private void pasteClipboard() {
        File src = clipboardFile;
        File destDir = currentDir;
        boolean move = clipboardMove;
        if (src == null || destDir == null) return;
        IO.execute(() -> {
            boolean ok = move ? FileBrowser.move(src, destDir) : FileBrowser.copy(src, destDir);
            main.post(() -> {
                if (ok) {
                    clearClipboard();
                    Toast.makeText(this, getString(move ? R.string.file_manager_moved : R.string.file_manager_copied, src.getName()), Toast.LENGTH_SHORT).show();
                    refreshDirectory();
                } else {
                    Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void promptNewFolder() {
        EditText input = new EditText(this);
        input.setHint(R.string.file_manager_name_hint);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.file_manager_new_folder)
                .setView(input)
                .setPositiveButton(R.string.file_manager_create, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (FileBrowser.createFolder(currentDir, name)) {
                        Toast.makeText(this, getString(R.string.file_manager_created, name), Toast.LENGTH_SHORT).show();
                        refreshDirectory();
                    } else {
                        Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void promptRename(File file) {
        EditText input = new EditText(this);
        input.setText(file.getName());
        input.setSelection(file.getName().length());
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.file_manager_rename)
                .setView(input)
                .setPositiveButton(R.string.file_manager_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (FileBrowser.rename(file, name)) {
                        Toast.makeText(this, getString(R.string.file_manager_renamed, name), Toast.LENGTH_SHORT).show();
                        refreshDirectory();
                    } else {
                        Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDelete(File file) {
        int msgRes = file.isDirectory() ? R.string.file_manager_delete_folder_confirm : R.string.file_manager_delete_confirm;
        new AlertDialog.Builder(this)
                .setTitle(R.string.file_manager_delete)
                .setMessage(getString(msgRes, file.getName()))
                .setPositiveButton(R.string.file_manager_confirm, (d, w) -> IO.execute(() -> {
                    boolean ok = FileBrowser.deleteRecursively(file);
                    main.post(() -> {
                        if (ok) {
                            Toast.makeText(this, getString(R.string.file_manager_deleted, file.getName()), Toast.LENGTH_SHORT).show();
                            refreshDirectory();
                        } else {
                            Toast.makeText(this, R.string.file_manager_failed, Toast.LENGTH_SHORT).show();
                        }
                    });
                }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private final class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            File file = entries.get(position);
            h.name.setText(file.getName());
            if (file.isDirectory()) {
                h.icon.setImageResource(R.drawable.ic_folder);
                h.meta.setText(R.string.file_manager_folder_meta);
            } else if (FileBrowser.isApk(file.getName())) {
                h.icon.setImageResource(R.drawable.ic_apk);
                h.meta.setText(getString(R.string.file_manager_apk_meta) + " · " + FileBrowser.formatSize(file.length()));
            } else {
                h.icon.setImageResource(R.drawable.ic_file);
                CharSequence date = DateFormat.format("MMM d", new Date(file.lastModified()));
                h.meta.setText(FileBrowser.formatSize(file.length()) + " · " + date);
            }
            h.itemView.setOnClickListener(v -> onEntryClicked(file));
            h.itemView.setOnLongClickListener(v -> {
                showContextMenu(file, v);
                return true;
            });
            h.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_MENU) {
                    showContextMenu(file, v);
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return entries.size();
        }

        final class VH extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView name;
            final TextView meta;

            VH(@NonNull View itemView) {
                super(itemView);
                icon = itemView.findViewById(R.id.fileIcon);
                name = itemView.findViewById(R.id.fileName);
                meta = itemView.findViewById(R.id.fileMeta);
            }
        }
    }
}
