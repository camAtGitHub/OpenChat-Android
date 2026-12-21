package au.org.openchat.voice;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class SpeechOutput {
    private static final int LIMIT = 25 * 1024 * 1024;
    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    private final File cache;
    private final AudioManager audioManager;

    SpeechOutput(Context context) {
        cache = context.getCacheDir();
        audioManager = context.getSystemService(AudioManager.class);
    }

    static void checkFormat(String format, String mediaType) throws IOException {
        if ("pcm".equals(format)
                && (mediaType.contains("wav") || mediaType.contains("mpeg") || mediaType.contains("mp3"))) {
            throw new IOException("OpenRouter returned an encoded audio file instead of PCM.");
        }
    }

    void play(Router.RequestScope scope, InputStream input, String format, int rate, Runnable started)
            throws IOException {
        AtomicBoolean focusLost = new AtomicBoolean();
        AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(ATTRIBUTES)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) focusLost.set(true);
                }).build();
        // Let MP3/WAV buffer before taking audio focus.
        if ("pcm".equals(format)) {
            playPcm(scope, input, rate, focus, focusLost, started);
        } else {
            File file = File.createTempFile("speech-", "." + format, cache);
            try {
                download(scope, input, file);
                playFile(scope, file, focus, focusLost, started);
            } finally {
                file.delete();
            }
        }
    }

    private void playPcm(Router.RequestScope scope, InputStream input, int rate, AudioFocusRequest focus,
            AtomicBoolean focusLost, Runnable started) throws IOException {
        int minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("Android doesn't support PCM at " + rate + " Hz.");
        AudioTrack track = new AudioTrack.Builder().setAudioAttributes(ATTRIBUTES)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(minimum, rate / 5))
                .build();
        boolean playing = false;
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IOException("Android couldn't open an audio output.");
            }
            if (Build.VERSION.SDK_INT >= 31) {
                track.setStartThresholdInFrames(Math.max(1, rate / 30));
            }
            byte[] buffer = new byte[4096];
            int carry = 0;
            int total = 0;
            for (int count; (count = input.read(buffer, carry, buffer.length - carry)) != -1;) {
                check(scope, focusLost);
                int complete = (count + carry) & ~1;
                if (total + complete > LIMIT) throw new IOException("Speech exceeded the audio size limit.");
                if (complete > 0 && !playing) {
                    requestFocus(focus);
                    playing = true;
                    track.play();
                    started.run();
                }
                write(scope, focusLost, track, buffer, complete);
                total += complete;
                carry = (count + carry) - complete;
                if (carry > 0) buffer[0] = buffer[complete];
            }
            if (carry > 0 || total == 0) throw new IOException("OpenRouter returned incomplete or empty PCM audio.");
            int frames = total / 2;
            // A short utterance must still have enough queued data to start older AudioTracks.
            int padding = Math.max(0, track.getBufferSizeInFrames() - frames);
            if (padding > 0) write(scope, focusLost, track, new byte[padding * 2], padding * 2);
            long deadline = SystemClock.elapsedRealtime() + 1500
                    + (track.getBufferSizeInFrames() * 1000L / rate);
            while (Integer.toUnsignedLong(track.getPlaybackHeadPosition()) < frames) {
                check(scope, focusLost);
                if (SystemClock.elapsedRealtime() > deadline) throw new IOException("Android audio playback stalled.");
                SystemClock.sleep(15);
            }
        } finally {
            if (playing) {
                try { track.pause(); track.flush(); } catch (IllegalStateException ignored) {}
                audioManager.abandonAudioFocusRequest(focus);
            }
            track.release();
        }
    }

    private static void write(Router.RequestScope scope, AtomicBoolean focusLost, AudioTrack track,
            byte[] buffer, int count) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 3000;
        int offset = 0;
        while (offset < count) {
            check(scope, focusLost);
            int written = track.write(buffer, offset, count - offset, AudioTrack.WRITE_NON_BLOCKING);
            if (written < 0) throw new IOException("Android audio write failed (" + written + ").");
            if (written > 0) {
                offset += written;
                deadline = SystemClock.elapsedRealtime() + 3000;
            } else {
                if (SystemClock.elapsedRealtime() > deadline) throw new IOException("Android audio output stopped.");
                SystemClock.sleep(8);
            }
        }
    }

    private void playFile(Router.RequestScope scope, File file, AudioFocusRequest focus,
            AtomicBoolean focusLost, Runnable started) throws IOException {
        MediaPlayer player = new MediaPlayer();
        CountDownLatch finished = new CountDownLatch(1);
        AtomicBoolean failed = new AtomicBoolean();
        boolean focused = false;
        try {
            player.setAudioAttributes(ATTRIBUTES);
            player.setOnCompletionListener(ignored -> finished.countDown());
            player.setOnErrorListener((ignored, what, extra) -> {
                failed.set(true);
                finished.countDown();
                return true;
            });
            try (FileInputStream source = new FileInputStream(file)) {
                player.setDataSource(source.getFD());
            }
            player.prepare();
            scope.check();
            requestFocus(focus);
            focused = true;
            player.start();
            started.run();
            long deadline = SystemClock.elapsedRealtime() + Math.max(0, player.getDuration()) + 15_000;
            while (!finished.await(40, TimeUnit.MILLISECONDS)) {
                check(scope, focusLost);
                if (SystemClock.elapsedRealtime() > deadline) throw new IOException("Android audio playback stalled.");
            }
            check(scope, focusLost);
            if (failed.get()) throw new IOException("Android couldn't decode the speech audio.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Playback interrupted.", interrupted);
        } finally {
            player.release();
            if (focused) audioManager.abandonAudioFocusRequest(focus);
        }
    }

    private void requestFocus(AudioFocusRequest focus) throws IOException {
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw new IOException("Android audio output is busy. Try Replay.");
        }
    }

    private static void check(Router.RequestScope scope, AtomicBoolean focusLost) throws IOException {
        scope.check();
        if (focusLost.get()) throw new IOException("Android audio was interrupted. Try Replay.");
    }

    private static void download(Router.RequestScope scope, InputStream input, File file) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            byte[] buffer = new byte[8192];
            int total = 0;
            for (int count; (count = input.read(buffer)) != -1;) {
                scope.check();
                total += count;
                if (total > LIMIT) throw new IOException("Speech exceeded the audio size limit.");
                output.write(buffer, 0, count);
            }
            if (total == 0) throw new IOException("OpenRouter returned empty speech audio.");
        }
    }
}
