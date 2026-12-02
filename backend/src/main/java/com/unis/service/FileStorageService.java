package com.unis.service;
//multipartfile
import org.springframework.web.multipart.MultipartFile;

public interface FileStorageService {
    String storeFile(MultipartFile file);
    void deleteFile(String fileUrl);

    /**
     * Stores a file Unis made itself (a motion cover the server encoded), under
     * folder/<random>.<extension>, and returns its public URL. The caller
     * vouches for the content type: nothing a user uploaded goes through here
     * unchanged. Served with a one-year cache: each name is used only once.
     */
    default String storeGenerated(java.nio.file.Path file, String folder, String extension, String contentType) {
        throw new UnsupportedOperationException("This storage can't keep server-made files");
    }

    // ── Hiding a removed song's files (MediaService.removeSong) ──────────────
    // Two steps so the database and storage can't disagree: the new, hidden
    // address is decided inside the transaction and saved with the song, and
    // the file is only moved there after the transaction commits.

    /**
     * The unguessable address a file will be hidden at. No I/O. Returns the
     * URL unchanged if this storage doesn't hide files.
     * Default (local development): files stay where they are.
     */
    default String hiddenLocationFor(String fileUrl) {
        return fileUrl;
    }

    /** Moves a file from one address to another. Default: nothing to move. */
    default void moveFile(String fromUrl, String toUrl) {
    }
}