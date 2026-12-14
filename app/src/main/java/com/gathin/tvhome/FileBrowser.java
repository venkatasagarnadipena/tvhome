package com.gathin.tvhome;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure file-system operations, sorting, MIME-type mapping, and storage-root discovery for the
 * built-in TV File Manager.
 */
final class FileBrowser {

    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    static final int TEXT_PREVIEW_MAX_BYTES = 64 * 1024;

    private FileBrowser() {}

    /** Represents a browsable storage root (e.g., Internal Storage or an attached USB drive). */
    static final class Root {
        final String label;
        final File dir;

        Root(String label, File dir) {
            this.label = label;
            this.dir = dir;
        }
    }

    /** Discovers available storage roots on the device. */
    static List<Root> storageRoots(Context ctx) {
        List<Root> roots = new ArrayList<>();
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null && primary.isDirectory()) {
            roots.add(new Root(ctx.getString(R.string.file_manager_internal), primary));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            StorageManager sm = (StorageManager) ctx.getSystemService(Context.STORAGE_SERVICE);
            if (sm != null) {
                for (StorageVolume vol : sm.getStorageVolumes()) {
                    File dir = vol.getDirectory();
                    if (dir == null || !dir.isDirectory() || dir.equals(primary)) continue;
                    String desc = vol.getDescription(ctx);
                    String label = (desc != null && !desc.trim().isEmpty()) ? desc.trim() : dir.getName();
                    roots.add(new Root(label, dir));
                }
            }
        }
        return roots;
    }

    /** Lists children of {@code dir} sorted with directories first, then case-insensitive name. */
    static List<File> listSorted(File dir) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        File[] children = dir.listFiles();
        if (children == null || children.length == 0) return Collections.emptyList();
        List<File> list = new ArrayList<>(Arrays.asList(children));
        list.sort((a, b) -> {
            boolean ad = a.isDirectory();
            boolean bd = b.isDirectory();
            if (ad != bd) return ad ? -1 : 1;
            int cmp = a.getName().compareToIgnoreCase(b.getName());
            return cmp != 0 ? cmp : a.getName().compareTo(b.getName());
        });
        return list;
    }

    /** Formats a byte count into a human-readable size string (B, KB, MB, GB). */
    static String formatSize(long bytes) {
        if (bytes < 0) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    /** Validates a single file or folder name (rejects empty, ".", "..", and path separators). */
    static boolean isValidName(String name) {
        if (name == null) return false;
        String trimmed = name.trim();
        if (trimmed.isEmpty() || ".".equals(trimmed) || "..".equals(trimmed)) return false;
        return trimmed.indexOf('/') < 0 && trimmed.indexOf('\\') < 0;
    }

    static boolean isApk(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".apk");
    }

    static boolean isTextFile(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".json")
                || lower.endsWith(".xml") || lower.endsWith(".md") || lower.endsWith(".csv")
                || lower.endsWith(".ini") || lower.endsWith(".conf") || lower.endsWith(".properties");
    }

    static boolean isImageFile(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".bmp") || lower.endsWith(".gif");
    }

    static String mimeType(String name) {
        if (name == null) return "application/octet-stream";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".bmp")) return "image/bmp";
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".flac")) return "audio/flac";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (isTextFile(lower)) return "text/plain";
        if (lower.endsWith(".zip")) return "application/zip";
        return "*/*";
    }

    static boolean createFolder(File parent, String name) {
        if (parent == null || !parent.isDirectory() || !isValidName(name)) return false;
        File target = new File(parent, name.trim());
        return !target.exists() && target.mkdir();
    }

    static boolean rename(File file, String newName) {
        if (file == null || !file.exists() || !isValidName(newName)) return false;
        File parent = file.getParentFile();
        if (parent == null) return false;
        File dest = new File(parent, newName.trim());
        if (dest.exists()) return false;
        return file.renameTo(dest);
    }

    static boolean deleteRecursively(File target) {
        if (target == null || !target.exists()) return false;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursively(child)) return false;
                }
            }
        }
        return target.delete();
    }

    static boolean copy(File src, File destDir) {
        if (src == null || !src.exists() || destDir == null || !destDir.isDirectory()) return false;
        File dest = new File(destDir, src.getName());
        if (dest.exists() || isSameOrChild(src, destDir)) return false;
        if (src.isDirectory()) {
            if (!dest.mkdirs()) return false;
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!copy(child, dest)) return false;
                }
            }
            return true;
        }
        return copyFile(src, dest);
    }

    static boolean move(File src, File destDir) {
        if (src == null || !src.exists() || destDir == null || !destDir.isDirectory()) return false;
        File dest = new File(destDir, src.getName());
        if (dest.exists() || isSameOrChild(src, destDir)) return false;
        if (src.renameTo(dest)) return true;
        return copy(src, destDir) && deleteRecursively(src);
    }

    static String readTextPreview(File file) throws IOException {
        if (file == null || !file.isFile()) return "";
        int len = (int) Math.min(file.length(), TEXT_PREVIEW_MAX_BYTES);
        byte[] buf = new byte[len];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < len) {
                int read = in.read(buf, offset, len - offset);
                if (read <= 0) break;
                offset += read;
            }
            return new String(buf, 0, offset, StandardCharsets.UTF_8);
        }
    }

    private static boolean isSameOrChild(File dir, File candidate) {
        if (!dir.isDirectory()) return false;
        try {
            String dirPath = dir.getCanonicalPath();
            String candPath = candidate.getCanonicalPath();
            return candPath.equals(dirPath) || candPath.startsWith(dirPath + File.separator);
        } catch (IOException e) {
            return true;
        }
    }

    private static boolean copyFile(File src, File dest) {
        byte[] buf = new byte[COPY_BUFFER_BYTES];
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dest)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return true;
        } catch (IOException e) {
            // Clean up partial destination on failure.
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            return false;
        }
    }
}
