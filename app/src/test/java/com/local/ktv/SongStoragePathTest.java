package com.local.ktv;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertEquals;

/**
 * 「歌曲存储位置」可切换（设置里选 U 盘/自定义路径）后的歌曲路径解析回归测试。
 *
 * 曲库 DB 的 songs.path 是相对目录，歌曲文件既可能在当前歌曲根目录（songRoot），
 * 也可能在切换位置之前下载的默认根目录（appRoot），解析必须两边都找。
 */
public final class SongStoragePathTest {
    @Test
    public void resolvesUnderSongRootFirst() throws IOException {
        File appRoot = tempDir("md-app-");
        File songRoot = tempDir("md-song-");
        try {
            File file = new File(songRoot, "video/cloud-song/7303235.ts");
            writeEmpty(file);
            assertEquals(file.getAbsolutePath(),
                    MuseDatabase.resolveSongFilePath(catalogSong("video/cloud-song", "7303235.ts"),
                            songRoot, appRoot));
        } finally {
            deleteRecursively(appRoot);
            deleteRecursively(songRoot);
        }
    }

    @Test
    public void fallsBackToDefaultRootForLegacyDownload() throws IOException {
        File appRoot = tempDir("md-app-");
        File songRoot = tempDir("md-song-");
        try {
            File legacy = new File(appRoot, "video/cloud-song/7303235.ts");
            writeEmpty(legacy);
            assertEquals(legacy.getAbsolutePath(),
                    MuseDatabase.resolveSongFilePath(catalogSong("video/cloud-song", "7303235.ts"),
                            songRoot, appRoot));
        } finally {
            deleteRecursively(appRoot);
            deleteRecursively(songRoot);
        }
    }

    @Test
    public void pointsToSongRootWhenMissingEverywhere() throws IOException {
        File appRoot = tempDir("md-app-");
        File songRoot = tempDir("md-song-");
        try {
            File expected = new File(songRoot, "video/cloud-song/7303235.ts");
            assertEquals(expected.getAbsolutePath(),
                    MuseDatabase.resolveSongFilePath(catalogSong("video/cloud-song", "7303235.ts"),
                            songRoot, appRoot));
        } finally {
            deleteRecursively(appRoot);
            deleteRecursively(songRoot);
        }
    }

    @Test
    public void resolvesFilenameWithoutDbPathUnderSongRoot() throws IOException {
        File appRoot = tempDir("md-app-");
        File songRoot = tempDir("md-song-");
        try {
            File expected = new File(songRoot, "video/cloud-song/7303235.ts");
            assertEquals(expected.getAbsolutePath(),
                    MuseDatabase.resolveSongFilePath(catalogSong(null, "7303235.ts"),
                            songRoot, appRoot));
        } finally {
            deleteRecursively(appRoot);
            deleteRecursively(songRoot);
        }
    }

    private static Song catalogSong(String dbPath, String filename) {
        Song song = new Song();
        song.dbPath = dbPath;
        song.filename = filename;
        return song;
    }

    private static File tempDir(String prefix) throws IOException {
        File dir = File.createTempFile(prefix, "");
        if (!dir.delete() || !dir.mkdirs()) throw new IOException("cannot create " + dir);
        return dir;
    }

    private static void writeEmpty(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(0);
        }
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
