package com.gathin.tvhome;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileBrowserTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void listSortedPlacesDirectoriesFirstAlphabetically() throws Exception {
        File root = tmp.newFolder("root");
        assertTrue(new File(root, "z_file.txt").createNewFile());
        assertTrue(new File(root, "a_file.apk").createNewFile());
        assertTrue(new File(root, "Beta").mkdir());
        assertTrue(new File(root, "alpha").mkdir());

        List<File> sorted = FileBrowser.listSorted(root);
        assertEquals(4, sorted.size());
        assertEquals("alpha", sorted.get(0).getName());
        assertEquals("Beta", sorted.get(1).getName());
        assertEquals("a_file.apk", sorted.get(2).getName());
        assertEquals("z_file.txt", sorted.get(3).getName());
    }

    @Test
    public void formatSizeAndMimeTypes() {
        assertEquals("512 B", FileBrowser.formatSize(512));
        assertEquals("2.0 KB", FileBrowser.formatSize(2048));
        assertEquals("1.5 MB", FileBrowser.formatSize(1572864));
        assertEquals("application/vnd.android.package-archive", FileBrowser.mimeType("app.APK"));
        assertTrue(FileBrowser.isApk("my-app.apk"));
        assertTrue(FileBrowser.isTextFile("notes.json"));
        assertTrue(FileBrowser.isImageFile("photo.webp"));
    }

    @Test
    public void validNameRejectsTraversalAndSeparators() {
        assertFalse(FileBrowser.isValidName(""));
        assertFalse(FileBrowser.isValidName("."));
        assertFalse(FileBrowser.isValidName(".."));
        assertFalse(FileBrowser.isValidName("a/b"));
        assertFalse(FileBrowser.isValidName("a\\b"));
        assertTrue(FileBrowser.isValidName("Movies"));
    }

    @Test
    public void createRenameCopyMoveAndDeleteLifecycle() throws Exception {
        File root = tmp.newFolder("store");
        assertTrue(FileBrowser.createFolder(root, "Downloads"));
        File downloads = new File(root, "Downloads");
        assertTrue(downloads.isDirectory());

        File file = new File(downloads, "hello.txt");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write("hello tv".getBytes(StandardCharsets.UTF_8));
        }

        assertTrue(FileBrowser.rename(file, "greeting.txt"));
        File renamed = new File(downloads, "greeting.txt");
        assertTrue(renamed.isFile());
        assertEquals("hello tv", FileBrowser.readTextPreview(renamed));

        assertTrue(FileBrowser.createFolder(root, "Backup"));
        File backup = new File(root, "Backup");
        assertTrue(FileBrowser.copy(renamed, backup));
        assertTrue(new File(backup, "greeting.txt").isFile());
        assertTrue(renamed.isFile());

        assertTrue(FileBrowser.createFolder(root, "Archive"));
        File archive = new File(root, "Archive");
        assertTrue(FileBrowser.move(renamed, archive));
        assertFalse(renamed.exists());
        assertTrue(new File(archive, "greeting.txt").isFile());

        // Prevent copying a directory into itself.
        assertFalse(FileBrowser.copy(archive, archive));

        assertTrue(FileBrowser.deleteRecursively(backup));
        assertFalse(backup.exists());
    }
}
