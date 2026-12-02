package com.unis.service;

import com.unis.entity.Song;
import com.unis.repository.SongRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Motion covers: a short muted loop that plays in place of a song's cover art
 * while that song plays (web: MotionCover.jsx).
 *
 * The artist sends any short clip (a phone video is fine) plus where to start.
 * The server does all the editing, so artists need no tools:
 *   1. checks it is a real video, at most 30 MB and at least 3 seconds long;
 *   2. cuts up to 8 seconds from the chosen start;
 *   3. refuses it if it flashes more than 3 times a second (WCAG 2.3.1:
 *      flashing can trigger seizures), measured on the whole frame;
 *   4. crops the middle to vertical 9:16 and resizes to 720x1280, 30 fps;
 *   5. removes the sound;
 *   6. if asked, smooths the seam: the last half-second fades into the first,
 *      so the loop has no visible jump;
 *   7. encodes a small H.264 MP4 that starts playing before it finishes
 *      downloading (about 1-2 MB; re-encoded smaller once if over 3 MB).
 *
 * Only that small MP4 is stored (folder motion/). The upload itself is never
 * kept. One loop per song: replacing one deletes the old file, and a removed
 * song's loop is hidden and purged with its audio (MediaService.removeSong,
 * RemovedMediaPurgeScheduler). Free-tier guard rails: at most 2 clips are
 * processed at once and each artist can add 10 loops a day.
 *
 * Columns: songs.motion_url / motion_duration_ms / motion_updated_at
 * (sql/V2026_12a__motion_covers.sql).
 */
@Service
public class MotionCoverService {

    private static final Logger log = LoggerFactory.getLogger(MotionCoverService.class);

    static final long MAX_UPLOAD_BYTES = 30L * 1024 * 1024;
    static final long MAX_OUTPUT_BYTES = 3L * 1024 * 1024;
    static final double MIN_SECONDS = 3.0;
    static final double MAX_SECONDS = 8.0;
    static final double SEAM_SECONDS = 0.5;
    static final int DAILY_LIMIT = 10;
    /** More than 3 flashes in any second = more than 6 opposing brightness changes. */
    static final int MAX_CHANGES_PER_SECOND = 6;

    private final SongRepository songRepository;
    private final JdbcTemplate jdbc;
    private final FileStorageService storage;
    private final String ffmpeg;
    private final String ffprobe;
    private final long timeoutSec;

    private final Semaphore slots = new Semaphore(2);
    private final Map<UUID, int[]> perArtistToday = new ConcurrentHashMap<>();

    public MotionCoverService(SongRepository songRepository,
                              JdbcTemplate jdbc,
                              FileStorageService storage,
                              @Value("${unis.analysis.ffmpeg:ffmpeg}") String ffmpeg,
                              @Value("${unis.motion.ffprobe:ffprobe}") String ffprobe,
                              @Value("${unis.motion.timeout-seconds:90}") long timeoutSec) {
        this.songRepository = songRepository;
        this.jdbc = jdbc;
        this.storage = storage;
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
        this.timeoutSec = timeoutSec;
    }

    /** What the app gets back after a loop is added. */
    public record Result(String motionUrl, int motionDurationMs, int clipMs, boolean smoothed, long sizeBytes) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("motionUrl", motionUrl);
            m.put("motionDurationMs", motionDurationMs);
            m.put("clipMs", clipMs);
            m.put("smoothed", smoothed);
            m.put("sizeBytes", sizeBytes);
            m.put("width", 720);
            m.put("height", 1280);
            return m;
        }
    }

    // ------------------------------------------------------------------ add / replace

    @CacheEvict(value = {"songs", "artists", "trending"}, allEntries = true)
    public Result attach(UUID songId, UUID requesterId, boolean requesterIsAdmin,
                         MultipartFile file, double startSeconds, boolean smooth) {
        Song song = ownedSong(songId, requesterId, requesterIsAdmin);
        UUID artistId = song.getArtist().getUserId();

        UploadValidator.Detected detected = UploadValidator.require(file, UploadValidator.Kind.VIDEO, MAX_UPLOAD_BYTES);
        countToday(artistId, requesterIsAdmin);

        boolean gotSlot;
        try {
            gotSlot = slots.tryAcquire(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            gotSlot = false;
        }
        if (!gotSlot) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Unis is busy making other motion covers. Try again in a minute.");
        }

        Path in = null, out = null;
        long t0 = System.currentTimeMillis();
        try {
            in = Files.createTempFile("unis-motion-in-", "." + detected.extension());
            try (InputStream s = file.getInputStream()) {
                Files.copy(s, in, StandardCopyOption.REPLACE_EXISTING);
            }

            double clipSeconds = probeDuration(in);
            if (clipSeconds <= 0) {
                throw bad("That file isn't a video Unis can use. Choose an MP4, MOV or WEBM clip.");
            }
            if (clipSeconds < MIN_SECONDS) {
                throw bad(String.format(Locale.US,
                    "That clip is %.1f seconds. A motion cover needs at least 3 seconds so it doesn't stutter.", clipSeconds));
            }

            double start = Math.max(0, Math.min(Double.isFinite(startSeconds) ? startSeconds : 0, clipSeconds - MIN_SECONDS));
            double length = Math.min(MAX_SECONDS, clipSeconds - start);

            checkFlashes(in, start, length);

            boolean doSmooth = smooth && length >= MIN_SECONDS + SEAM_SECONDS;
            out = Files.createTempFile("unis-motion-out-", ".mp4");
            encode(in, out, start, length, doSmooth, 26, 1500);
            if (Files.size(out) > MAX_OUTPUT_BYTES) {
                encode(in, out, start, length, doSmooth, 31, 900);
            }
            long size = Files.size(out);
            if (size > MAX_OUTPUT_BYTES) {
                throw bad("Unis couldn't make that clip small enough. Try a calmer clip with less movement.");
            }

            int storedMs = (int) Math.round(probeDuration(out) * 1000);
            if (storedMs <= 0) storedMs = (int) Math.round((length - (doSmooth ? SEAM_SECONDS : 0)) * 1000);

            String url = storage.storeGenerated(out, "motion", "mp4", "video/mp4");
            String old = song.storedMotionUrl();

            int updated = jdbc.update("""
                UPDATE songs SET motion_url = ?, motion_duration_ms = ?, motion_updated_at = NOW()
                 WHERE song_id = ? AND deleted_at IS NULL
                """, url, storedMs, songId);
            if (updated == 0) {
                deleteQuietly(url, songId);   // removed while we worked: don't keep the new file
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Song not found");
            }
            if (old != null && !old.equals(url)) deleteQuietly(old, songId);

            log.info("[MotionCover] action=attach status=ok song={} artist={} clipMs={} storedMs={} smooth={} bytes={} ms={}",
                songId, artistId, Math.round(length * 1000), storedMs, doSmooth, size, System.currentTimeMillis() - t0);
            return new Result(url, storedMs, (int) Math.round(length * 1000), doSmooth, size);
        } catch (ResponseStatusException e) {
            log.info("[MotionCover] action=attach status=refused song={} reason={}", songId, e.getReason());
            throw e;
        } catch (Exception e) {
            log.error("[MotionCover] action=attach status=error song={} err={}", songId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Unis couldn't read that clip. Try exporting it again from your phone as an MP4.");
        } finally {
            slots.release();
            if (in != null) deleteTemp(in);
            if (out != null) deleteTemp(out);
        }
    }

    // ------------------------------------------------------------------ remove

    @CacheEvict(value = {"songs", "artists", "trending"}, allEntries = true)
    public void remove(UUID songId, UUID requesterId, boolean requesterIsAdmin) {
        Song song = ownedSong(songId, requesterId, requesterIsAdmin);
        String old = song.storedMotionUrl();
        jdbc.update("UPDATE songs SET motion_url = NULL, motion_duration_ms = NULL, motion_updated_at = NULL WHERE song_id = ?", songId);
        if (old != null) deleteQuietly(old, songId);
        log.info("[MotionCover] action=remove status=ok song={} requester={}", songId, requesterId);
    }

    // ------------------------------------------------------------------ checks

    private Song ownedSong(UUID songId, UUID requesterId, boolean requesterIsAdmin) {
        Song song = songRepository.findById(songId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Song not found"));
        if (song.isRemoved()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Song not found");
        boolean owner = song.getArtist() != null && song.getArtist().getUserId().equals(requesterId);
        if (!owner && !requesterIsAdmin) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can only change your own songs.");
        }
        return song;
    }

    /** 10 loops a day per artist (resets at New York midnight, and on restart). */
    private void countToday(UUID artistId, boolean admin) {
        if (admin) return;
        int today = LocalDate.now(RaceClockService.DEFAULT_ZONE).getDayOfYear();
        int[] slot = perArtistToday.compute(artistId, (k, v) -> (v == null || v[0] != today) ? new int[]{today, 0} : v);
        synchronized (slot) {
            if (slot[1] >= DAILY_LIMIT) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "That's 10 motion covers today. You can add more tomorrow.");
            }
            slot[1]++;
        }
    }

    /**
     * Flash check (WCAG 2.3.1). Reads the average brightness of every frame
     * in the chosen section, turns it into relative luminance, and counts
     * opposing changes of 10% or more where the darker side is below 0.8.
     * More than 6 changes in any one second (more than 3 flashes) is refused.
     * Whole-frame average: catches full-screen strobes and big flashes, which
     * are the dangerous ones; small flashing areas are allowed by WCAG anyway.
     */
    private void checkFlashes(Path in, double start, double length) throws Exception {
        String out = new String(run(List.of(ffmpeg, "-hide_banner", "-nostats",
                "-ss", fmt(start), "-t", fmt(length), "-i", in.toString(),
                "-an", "-vf", "scale=64:-2,signalstats,metadata=print:key=lavfi.signalstats.YAVG:file=-",
                "-f", "null", "-"), false), StandardCharsets.UTF_8);

        List<double[]> frames = new ArrayList<>();   // [seconds, luminance]
        Matcher pts = Pattern.compile("pts_time:([0-9.]+)").matcher("");
        double t = -1;
        for (String line : out.split("\\R")) {
            if (line.contains("pts_time:")) {
                pts.reset(line);
                if (pts.find()) t = Double.parseDouble(pts.group(1));
            } else if (line.startsWith("lavfi.signalstats.YAVG=") && t >= 0) {
                double y = Double.parseDouble(line.substring(line.indexOf('=') + 1));
                double v = Math.max(0, Math.min(1, (y - 16) / 219.0));   // video range to 0..1
                frames.add(new double[]{t, Math.pow(v, 2.2)});           // approximate relative luminance
            }
        }
        if (frames.size() < 3) return;

        // Zig-zag: follow the brightness, and count a change each time it
        // turns around by 10% or more from the last peak or trough.
        List<Double> changes = new ArrayList<>();
        double ext = frames.get(0)[1];   // brightest (rising) or darkest (falling) point so far
        int dir = 0;                     // +1 rising, -1 falling, 0 not moving yet
        for (int i = 1; i < frames.size(); i++) {
            double l = frames.get(i)[1];
            double sec = frames.get(i)[0];
            if (dir == 0) {
                if (Math.abs(l - ext) >= 0.10 && Math.min(l, ext) < 0.8) {
                    dir = l > ext ? 1 : -1;
                    changes.add(sec);
                    ext = l;
                }
            } else if (dir > 0) {
                if (l > ext) ext = l;
                else if (ext - l >= 0.10 && l < 0.8) { changes.add(sec); dir = -1; ext = l; }
            } else {
                if (l < ext) ext = l;
                else if (l - ext >= 0.10 && ext < 0.8) { changes.add(sec); dir = 1; ext = l; }
            }
        }
        for (int i = 0, j = 0; i < changes.size(); i++) {
            while (changes.get(i) - changes.get(j) > 1.0) j++;
            if (i - j + 1 > MAX_CHANGES_PER_SECOND) {
                throw bad("This clip flashes more than 3 times a second, which can trigger seizures. Pick a calmer 8 seconds or slow the cuts.");
            }
        }
    }

    // ------------------------------------------------------------------ ffmpeg

    /**
     * Crop the middle to 9:16, 720x1280, 30 fps, no sound. With smooth, the
     * last half-second cross-fades into the first: the output is half a
     * second shorter and its last frame leads straight into its first.
     */
    private void encode(Path in, Path out, double start, double length, boolean smooth, int crf, int maxKbps) throws Exception {
        String base = "crop=w=trunc(min(iw\\,ih*9/16)/2)*2:h=trunc(min(ih\\,iw*16/9)/2)*2,"
                + "scale=720:1280:flags=lanczos,fps=30,setsar=1,format=yuv420p";
        List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-nostats", "-y",
                "-ss", fmt(start), "-t", fmt(length), "-i", in.toString()));
        if (smooth) {
            double offset = length - 2 * SEAM_SECONDS;
            cmd.addAll(List.of("-filter_complex",
                "[0:v]" + base + ",split[a][b];"
                + "[a]trim=start=" + fmt(SEAM_SECONDS) + ",setpts=PTS-STARTPTS[main];"
                + "[b]trim=end=" + fmt(SEAM_SECONDS) + ",setpts=PTS-STARTPTS[head];"
                + "[main][head]xfade=transition=fade:duration=" + fmt(SEAM_SECONDS) + ":offset=" + fmt(offset) + ",format=yuv420p[v]",
                "-map", "[v]"));
        } else {
            cmd.addAll(List.of("-vf", base));
        }
        cmd.addAll(List.of("-an", "-sn", "-dn", "-map_metadata", "-1",
                "-c:v", "libx264", "-profile:v", "main", "-preset", "veryfast",
                "-crf", String.valueOf(crf), "-maxrate", maxKbps + "k", "-bufsize", (maxKbps * 2) + "k",
                "-pix_fmt", "yuv420p", "-movflags", "+faststart", out.toString()));
        run(cmd, true);
    }

    /** The file's length in seconds, or 0 if it has no readable video. */
    private double probeDuration(Path file) throws Exception {
        String s = new String(run(List.of(ffprobe, "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=codec_type:format=duration",
                "-of", "default=noprint_wrappers=1", file.toString()), false), StandardCharsets.UTF_8);
        if (!s.contains("codec_type=video")) return 0;
        Matcher m = Pattern.compile("duration=([0-9.]+)").matcher(s);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    /** Runs a command and returns stdout (stdout+stderr when mergeErr). Killed after the timeout. */
    private byte[] run(List<String> cmd, boolean mergeErr) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (mergeErr) pb.redirectErrorStream(true);
        else pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread th = new Thread(r, "motion-watchdog");
            th.setDaemon(true);
            return th;
        });
        watchdog.schedule(p::destroyForcibly, timeoutSec, TimeUnit.SECONDS);
        try (InputStream s = p.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 16);
            s.transferTo(bos);
            int code = p.waitFor();
            if (code != 0) {
                String tail = mergeErr ? bos.toString(StandardCharsets.UTF_8) : "";
                if (tail.length() > 240) tail = tail.substring(tail.length() - 240);
                throw new IOException("ffmpeg exit " + code + (tail.isBlank() ? "" : ": " + tail.trim()));
            }
            return bos.toByteArray();
        } finally {
            watchdog.shutdownNow();
            p.destroy();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static String fmt(double seconds) {
        return String.format(Locale.US, "%.3f", seconds);
    }

    private void deleteQuietly(String url, UUID songId) {
        try {
            storage.deleteFile(url);
        } catch (Exception e) {
            log.error("[MotionCover] action=delete_file status=error song={} url={} err={}", songId, url, e.getMessage());
        }
    }

    private static void deleteTemp(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // the OS cleans temp files eventually
        }
    }
}
