package com.example.fcdownloader;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Konversi & kompresi video ke MP4 (H.264 + AAC) menggunakan Media3 Transformer.
 * - Format non-MP4 (.ts, .mkv, .webm, .flv, .3gp): langsung dikonversi/remux ke .mp4.
 * - Format MP4 berat (>720p atau bitrate tinggi >4.5 Mbps): diturunkan ke 720p H.264 + AAC agar ringan diputar.
 * - Jika efek skalasi 720p ditolak GPU/codec perangkat, otomatis dicoba ulang tanpa efek skalasi.
 */
final class VideoConverter {

    static final int MAX_LIGHT_SHORT_SIDE = 720;
    static final long HEAVY_BITRATE_BPS = 4_500_000L;
    static final long HEAVY_HD_BITRATE_BPS = 3_000_000L;
    static final long HEAVY_HD_BYTES = 80L * 1024 * 1024;
    static final long HEAVY_ANY_BYTES = 250L * 1024 * 1024;

    private VideoConverter() { }

    static final class Probe {
        int width;
        int height;
        int shortSide;
        long bitrate;
        boolean nonMp4;
        boolean heavy;
        boolean needsConvert;
    }

    interface Callback {
        void onProgress(int pct);
        void onDone(String newUri, String newName, long newBytes);
        void onError(String message);
    }

    static final class Job {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        Transformer transformer;
        File tempFile;
        Runnable pollTask;

        void cancel(Handler mainHandler) {
            cancelled.set(true);
            mainHandler.post(() -> {
                if (pollTask != null) {
                    mainHandler.removeCallbacks(pollTask);
                    pollTask = null;
                }
                if (transformer != null) {
                    try { transformer.cancel(); } catch (Throwable ignored) { }
                    transformer = null;
                }
                if (tempFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                }
            });
        }
    }

    static boolean isMp4Name(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).endsWith(".mp4");
    }

    static String mp4FileName(String name) {
        String base = name == null ? "video" : name.trim();
        if (base.isEmpty()) base = "video";
        int dot = base.lastIndexOf('.');
        if (dot > 0 && dot >= base.length() - 6) base = base.substring(0, dot);
        return base + ".mp4";
    }

    /** Periksa apakah video perlu dikonversi (bukan MP4, atau MP4 berat). Dipanggil di thread latar belakang. */
    static Probe inspect(Context ctx, String uriStr, String name, long size) {
        Probe p = new Probe();
        p.nonMp4 = !isMp4Name(name);
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            Uri u = Uri.parse(uriStr);
            if ("file".equals(u.getScheme()) && u.getPath() != null) {
                mmr.setDataSource(u.getPath());
            } else {
                mmr.setDataSource(ctx, u);
            }
            p.width = parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            p.height = parseInt(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            p.bitrate = parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE));
        } catch (Throwable ignored) {
        } finally {
            try { mmr.release(); } catch (Throwable ignored) { }
        }
        p.shortSide = (p.width > 0 && p.height > 0) ? Math.min(p.width, p.height) : Math.max(p.width, p.height);
        boolean over720 = p.shortSide > MAX_LIGHT_SHORT_SIDE;
        p.heavy = (over720 && (p.bitrate <= 0 || p.bitrate > HEAVY_HD_BITRATE_BPS || size > HEAVY_HD_BYTES))
                || p.bitrate > HEAVY_BITRATE_BPS
                || size > HEAVY_ANY_BYTES;
        p.needsConvert = p.nonMp4 || p.heavy;
        return p;
    }

    static int parseInt(String s) {
        if (s == null) return 0;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    static long parseLong(String s) {
        if (s == null) return 0;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }

    /**
     * Mulai konversi ke MP4 (H.264 + AAC). Dipanggil dari main thread.
     * Jika downscale720 = true, video diturunkan ke tinggi 720p agar lebih ringan;
     * bila GPU/codec gagal, otomatis dicoba ulang tanpa efek skalasi.
     */
    static Job start(
            final Context ctx,
            final String srcUriStr,
            final String srcName,
            final boolean downscale720,
            final String baseDir,
            final String sub,
            final Handler mainHandler,
            final ExecutorService ioPool,
            final Callback cb
    ) {
        final Job job = new Job();
        runAttempt(job, ctx, srcUriStr, srcName, downscale720, baseDir, sub, mainHandler, ioPool, cb);
        return job;
    }

    private static void runAttempt(
            final Job job,
            final Context ctx,
            final String srcUriStr,
            final String srcName,
            final boolean downscale720,
            final String baseDir,
            final String sub,
            final Handler mainHandler,
            final ExecutorService ioPool,
            final Callback cb
    ) {
        final File cacheDir = ctx.getCacheDir();
        if (cacheDir != null && !cacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cacheDir.mkdirs();
        }
        final File tmpOut = new File(cacheDir, "fc_conv_" + System.currentTimeMillis() + ".mp4");
        job.tempFile = tmpOut;
        final String outName = mp4FileName(srcName);
        final ProgressHolder ph = new ProgressHolder();

        final Runnable pollTask = new Runnable() {
            @Override
            public void run() {
                if (job.cancelled.get() || job.transformer == null) return;
                try {
                    int st = job.transformer.getProgress(ph);
                    if (st == Transformer.PROGRESS_STATE_AVAILABLE && ph.progress >= 0) {
                        cb.onProgress(ph.progress);
                    }
                    mainHandler.postDelayed(this, 500);
                } catch (Throwable ignored) { }
            }
        };
        job.pollTask = pollTask;

        Transformer.Listener listener = new Transformer.Listener() {
            @Override
            public void onCompleted(Composition composition, ExportResult exportResult) {
                mainHandler.removeCallbacks(pollTask);
                job.pollTask = null;
                job.transformer = null;
                if (job.cancelled.get()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmpOut.delete();
                    return;
                }
                ioPool.execute(() -> {
                    HlsDownloader.Out out = null;
                    boolean ok = false;
                    long totalBytes = 0;
                    try {
                        out = HlsDownloader.Out.open(ctx, baseDir, sub, outName, "video/mp4");
                        byte[] buf = new byte[65536];
                        try (InputStream in = new FileInputStream(tmpOut)) {
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                if (job.cancelled.get()) throw new IOException("dibatalkan");
                                out.os.write(buf, 0, n);
                                totalBytes += n;
                            }
                        }
                        out.commit(ctx);
                        ok = true;
                        final String newUri = out.uri != null ? out.uri.toString()
                                : (out.file != null ? Uri.fromFile(out.file).toString() : null);
                        final long fBytes = totalBytes;
                        mainHandler.post(() -> {
                            if (!job.cancelled.get()) cb.onDone(newUri, outName, fBytes);
                        });
                    } catch (Throwable e) {
                        if (out != null && !ok) out.abort(ctx);
                        final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                        mainHandler.post(() -> {
                            if (!job.cancelled.get()) cb.onError(msg);
                        });
                    } finally {
                        //noinspection ResultOfMethodCallIgnored
                        tmpOut.delete();
                    }
                });
            }

            @Override
            public void onError(Composition composition, ExportResult exportResult, ExportException exportException) {
                mainHandler.removeCallbacks(pollTask);
                job.pollTask = null;
                job.transformer = null;
                //noinspection ResultOfMethodCallIgnored
                tmpOut.delete();
                if (job.cancelled.get()) return;
                if (downscale720) {
                    // Coba ulang tanpa efek skalasi 720p bila GPU/codec perangkat menolak Presentation effect.
                    mainHandler.post(() -> {
                        if (!job.cancelled.get()) {
                            runAttempt(job, ctx, srcUriStr, srcName, false, baseDir, sub, mainHandler, ioPool, cb);
                        }
                    });
                    return;
                }
                final String msg = exportException.getMessage() == null || exportException.getMessage().isEmpty()
                        ? exportException.getErrorCodeName()
                        : exportException.getMessage();
                mainHandler.post(() -> {
                    if (!job.cancelled.get()) cb.onError(msg);
                });
            }
        };

        try {
            Transformer transformer = new Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(listener)
                    .build();
            job.transformer = transformer;

            EditedMediaItem.Builder eb = new EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(srcUriStr)));
            if (downscale720) {
                Effects fx = new Effects(
                        Collections.emptyList(),
                        Collections.singletonList(Presentation.createForHeight(MAX_LIGHT_SHORT_SIDE))
                );
                eb.setEffects(fx);
            }
            transformer.start(eb.build(), tmpOut.getAbsolutePath());
            mainHandler.postDelayed(pollTask, 500);
        } catch (Throwable e) {
            mainHandler.removeCallbacks(pollTask);
            job.pollTask = null;
            job.transformer = null;
            //noinspection ResultOfMethodCallIgnored
            tmpOut.delete();
            if (downscale720 && !job.cancelled.get()) {
                mainHandler.post(() -> {
                    if (!job.cancelled.get()) {
                        runAttempt(job, ctx, srcUriStr, srcName, false, baseDir, sub, mainHandler, ioPool, cb);
                    }
                });
                return;
            }
            final String msg = e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage());
            mainHandler.post(() -> {
                if (!job.cancelled.get()) cb.onError(msg);
            });
        }
    }
}
