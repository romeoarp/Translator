package io.github.romeoarp.translator;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * Mikrofon untuk kuliah: terus mendengarkan sampai dihentikan.
 *
 * Pengenalan suara Android berakhir sendiri setiap kali ada jeda. Ada dua cara menyambungnya:
 *  - "fed" (Android 13+): aplikasi merekam sendiri tanpa henti dan mengalirkan suaranya ke pengenal.
 *    Suara selama pergantian sesi tersimpan di antrean, jadi tidak ada yang hilang.
 *  - "plain": pengenal memakai mikrofon langsung dan segera dinyalakan ulang. Ada celah sangat singkat.
 * Bila pengenal di HP ini tidak mendukung "fed", aplikasi pindah ke "plain" dan mengingatnya.
 * Semua metode dipanggil dari thread UI, kecuali isi Recorder dan Feeder.
 */
class Mic {
    private static final String TAG = "TigaBahasaMic";
    private static final int RATE = 16000, CHUNK = 3200;          // 0,1 detik, 16 bit mono
    private static final int QUEUE_MAX = 300, REPLAY_MAX = 50;    // 30 detik, 5 detik
    private static final int LOUD = 500, LOUD_CHUNKS = 120;       // 12 detik suara tanpa hasil = tidak didukung

    private final MainActivity app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final AudioManager audio;

    private int id;                       // 0 = mati
    private String lang, partial = "";
    private boolean fed, stopping, muted, heard;
    private int failures, networkFailures;
    private SpeechRecognizer recognizer;
    private Session session;
    private Recorder recorder;

    Mic(MainActivity app) {
        this.app = app;
        prefs = app.getSharedPreferences("mic", Context.MODE_PRIVATE);
        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    }

    /* ---------- Dari luar ---------- */

    void start(int newId, String newLang) {
        abort();
        id = newId;
        lang = newLang;
        partial = "";
        stopping = heard = false;
        failures = networkFailures = 0;
        if (!SpeechRecognizer.isRecognitionAvailable(app)) { fatal("service-not-allowed"); return; }
        fed = Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("plain", false);
        if (fed) {
            recorder = new Recorder();
            if (!recorder.open()) { recorder = null; fed = false; }
        }
        open();
    }

    /** Selesaikan kalimat terakhir, lalu berhenti. */
    void stop() {
        if (id == 0) return;
        stopping = true;
        if (recorder != null) recorder.close();
        // Pada mode "fed", pipa yang tertutup mengakhiri sesi setelah sisa antrean terkirim.
        if (!fed && recognizer != null) recognizer.stopListening();
        int now = id;
        ui.postDelayed(() -> { if (id == now) finish(); }, 2000);
    }

    /** Berhenti sekarang; teks sementara tetap disimpan. */
    void finish() {
        if (id == 0) return;
        int was = id;
        commit(partial);
        abort();
        app.emit("end", was, null);
    }

    void abort() {
        id = 0;
        closeSession();
        if (recorder != null) { recorder.close(); recorder = null; }
        mute(false);
    }

    private void fatal(String code) {
        int was = id;
        commit(partial);
        abort();
        app.emit("error", was, code);
        app.emit("end", was, null);
    }

    /* ---------- Sesi ---------- */

    private void open() {
        if (id == 0) return;
        closeSession();
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.getPackageName())
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000);
        Session s = session = new Session();
        if (fed) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                s.read = pipe[0];
                s.feeder = new Feeder(recorder, pipe[1]);
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
            } catch (IOException e) { usePlain(false); return; }
        } else {
            mute(true); // bunyi "tut" setiap sesi baru akan mengganggu kelas
            if (Build.VERSION.SDK_INT >= 33)
                i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS);
        }
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(app);
            recognizer.setRecognitionListener(s);
            recognizer.startListening(i);
        } catch (RuntimeException e) {
            Log.w(TAG, "start", e);
            fatal("service-not-allowed");
            return;
        }
        if (s.feeder != null) s.feeder.start();
    }

    private void closeSession() {
        Session s = session;
        session = null;
        if (s != null) {
            if (s.feeder != null) s.feeder.close();
            if (s.read != null) try { s.read.close(); } catch (IOException ignored) { }
        }
        if (recognizer != null) { recognizer.destroy(); recognizer = null; }
    }

    private void again(long delay) {
        if (stopping) { finish(); return; }
        closeSession();
        int now = id;
        if (delay == 0) open();
        else ui.postDelayed(() -> { if (id == now && session == null) open(); }, delay);
    }

    private void usePlain(boolean remember) {
        Log.w(TAG, "fed audio unsupported, remember=" + remember);
        if (remember) prefs.edit().putBoolean("plain", true).apply();
        fed = false;
        failures = 0;
        closeSession();
        if (recorder != null) { recorder.close(); recorder = null; }
        if (id != 0) open();
    }

    private void commit(String text) {
        partial = "";
        if (id != 0 && text != null && !text.trim().isEmpty()) app.emit("final", id, text);
    }

    private void gotSpeech() {
        failures = networkFailures = 0;
        heard = true;
        if (recorder != null) recorder.loud = 0;
    }

    private void mute(boolean on) {
        if (on == muted) return;
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            muted = on;
        } catch (SecurityException ignored) { }
    }

    private class Session implements RecognitionListener {
        ParcelFileDescriptor read;
        Feeder feeder;

        private String first(Bundle b) {
            ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return l == null || l.isEmpty() || l.get(0) == null ? "" : l.get(0);
        }
        private boolean old() { return session != this || id == 0; }

        @Override public void onPartialResults(Bundle b) {
            String t = first(b);
            if (old() || t.isEmpty()) return;
            gotSpeech();
            if (feeder != null) feeder.unmark();
            partial = t;
            app.emit("partial", id, t);
        }
        @Override public void onSegmentResults(Bundle b) {
            if (old()) return;
            if (BuildConfig.DEBUG) Log.i(TAG, "segment " + first(b));
            String t = first(b);
            if (feeder != null) feeder.unmark();
            if (!t.isEmpty()) gotSpeech();
            commit(t.isEmpty() ? partial : t);
        }
        @Override public void onEndOfSegmentedSession() {
            if (old()) return;
            commit(partial);
            again(0);
        }
        @Override public void onResults(Bundle b) {
            if (old()) return;
            String t = first(b);
            if (BuildConfig.DEBUG) Log.i(TAG, "results " + t);
            if (!t.isEmpty()) gotSpeech();
            commit(t.isEmpty() ? partial : t);
            if (feeder != null) feeder.replay();
            again(0);
        }
        @Override public void onEndOfSpeech() { if (!old() && feeder != null) feeder.mark(); }

        @Override public void onError(int e) {
            if (old()) return;
            Log.w(TAG, "error " + e + " fed=" + fed);
            commit(partial);
            if (stopping) { finish(); return; }
            boolean silence = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            boolean network = e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                || e == SpeechRecognizer.ERROR_SERVER;
            if (silence) { again(0); return; }
            if (network) {
                if (++networkFailures > 20) fatal("network");
                else again(Math.min(500L * networkFailures, 3000));
                return;
            }
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { fatal("not-allowed"); return; }
            failures++;
            if (fed && !heard && failures >= 3) { usePlain(true); return; }
            boolean noLang = e == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                || e == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE;
            if (failures >= 8 || (!fed && noLang && failures >= 2)) {
                fatal(noLang ? "language-not-supported" : e == SpeechRecognizer.ERROR_AUDIO ? "audio-capture" : "kode " + e);
                return;
            }
            again(200L * failures);
        }
        @Override public void onReadyForSpeech(Bundle b) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEvent(int t, Bundle b) { }
    }

    /* ---------- Suara ---------- */

    /** Merekam tanpa henti ke antrean, apa pun yang terjadi pada sesi pengenal. */
    private class Recorder extends Thread {
        private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
        private AudioRecord rec;
        private java.io.InputStream test; // hanya build debug: rekaman pengganti mikrofon
        private volatile boolean on = true;
        volatile int loud;
        private double peak = LOUD;   // kerasnya suara pembicara, mengikuti ruangan
        private int hush;
        private boolean quiet;

        @SuppressLint("MissingPermission")
        boolean open() {
            java.io.File f = new java.io.File(app.getFilesDir(), "test.pcm");
            if (BuildConfig.DEBUG && f.exists()) {
                try { test = new java.io.FileInputStream(f); } catch (IOException e) { return false; }
                start();
                return true;
            }
            try {
                int size = Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT), CHUNK * 10);
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) { rec.release(); return false; }
                rec.startRecording();
            } catch (RuntimeException e) { Log.w(TAG, "record", e); return false; }
            start();
            return true;
        }

        @Override public void run() {
            while (on) {
                byte[] b = new byte[CHUNK];
                int n = 0;
                while (on && n < CHUNK) {
                    int r = test != null ? readTest(b) : rec.read(b, n, CHUNK - n);
                    if (r < 0) { on = false; ui.post(() -> { if (recorder == this) usePlain(false); }); break; }
                    n += r;
                }
                if (n < CHUNK) break;
                long sum = 0;
                for (int i = 0; i < CHUNK; i += 2) sum += Math.abs((short) ((b[i] & 255) | (b[i + 1] << 8)));
                level(sum / (CHUNK / 2));
                if (sum / (CHUNK / 2) > LOUD && ++loud == LOUD_CHUNKS)
                    ui.post(() -> { if (recorder == this && !heard && networkFailures == 0) usePlain(true); });
                synchronized (queue) {
                    if (queue.size() >= QUEUE_MAX) queue.poll();
                    queue.add(b);
                    queue.notifyAll();
                }
            }
            if (rec != null) {
                try { rec.stop(); } catch (RuntimeException ignored) { }
                rec.release();
            }
            synchronized (queue) { queue.notifyAll(); }
        }

        /** Memberi tahu halaman saat pembicara diam sekitar setengah detik, untuk memotong kalimat. */
        private void level(long v) {
            peak = Math.max(v, peak * 0.995);
            hush = v < peak * 0.12 ? hush + 1 : 0;
            boolean now = hush >= 5;
            if (now == quiet) return;
            quiet = now;
            ui.post(() -> { if (recorder == this && id != 0) app.emit("quiet", id, now ? "1" : "0"); });
        }

        private int readTest(byte[] b) {
            try { Thread.sleep(100); test.read(b); } catch (IOException | InterruptedException ignored) { }
            return b.length;
        }

        /** null bila perekaman selesai dan antrean kosong. */
        byte[] take(Feeder f) throws InterruptedException {
            synchronized (queue) {
                while (queue.isEmpty()) {
                    if (!on || f.closed) return null;
                    queue.wait(200);
                }
                return f.closed ? null : queue.poll();
            }
        }
        void putBack(ArrayDeque<byte[]> chunks) {
            synchronized (queue) { while (!chunks.isEmpty()) queue.addFirst(chunks.pollLast()); }
        }
        void close() { on = false; }
    }

    /** Mengalirkan antrean ke satu sesi pengenal. */
    private static class Feeder extends Thread {
        private final Recorder from;
        private final ParcelFileDescriptor pipe;
        private final ArrayDeque<byte[]> after = new ArrayDeque<>(); // dikirim setelah pengenal berhenti mendengar
        private boolean marked;
        volatile boolean closed;

        Feeder(Recorder from, ParcelFileDescriptor pipe) { this.from = from; this.pipe = pipe; }

        @Override public void run() {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe)) {
                byte[] b;
                while ((b = from.take(this)) != null) {
                    synchronized (after) {
                        if (marked) { if (after.size() >= REPLAY_MAX) after.poll(); after.add(b); }
                    }
                    out.write(b);
                }
            } catch (IOException | InterruptedException ignored) { }
        }
        void mark() { synchronized (after) { marked = true; } }
        void unmark() { synchronized (after) { marked = false; after.clear(); } }
        void replay() {
            closed = true;
            synchronized (after) { marked = false; from.putBack(after); }
        }
        void close() { closed = true; }
    }
}
