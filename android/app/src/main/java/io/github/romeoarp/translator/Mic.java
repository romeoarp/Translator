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
import android.os.SystemClock;
import android.system.Os;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Mikrofon untuk kuliah: terus mendengarkan sampai dihentikan.
 *
 * Pengenalan suara Android berakhir sendiri setiap kali ada jeda. Ada dua cara menyambungnya:
 *  - "fed" (Android 13+): aplikasi merekam sendiri tanpa henti dan mengalirkan suaranya ke pengenal.
 *    Suara selama pergantian sesi tersimpan di antrean, jadi tidak ada yang hilang. Sesi diganti
 *    tiap belasan detik di sela ucapan, karena pengenal sering macet pada ucapan yang sangat panjang.
 *  - "plain": pengenal memakai mikrofon langsung dan segera dinyalakan ulang. Ada celah sangat singkat.
 * Bila tidak ada teks baru padahal orang masih bicara, bagian audio itu dikirim ulang ke sesi baru.
 * Bila pengenal di HP ini tidak mendukung "fed", aplikasi pindah ke "plain" dan mengingatnya.
 * Semua metode dipanggil dari thread UI, kecuali isi Recorder dan Feeder.
 */
class Mic {
    private static final String TAG = "TigaBahasaMic";
    private static final int RATE = 16000, CHUNK = 3200;          // 0,1 detik, 16 bit mono
    private static final int QUEUE_MAX = 300, REPLAY_MAX = 50;    // 30 detik, 5 detik
    private static final int CUT_MIN = 100, CUT_SOON = 180, CUT_MAX = 250; // ganti sesi: 10, 18, 25 detik
    private static final int LOUD = 500, LOUD_CHUNKS = 120;       // 12 detik suara tanpa hasil = tidak didukung

    private final MainActivity app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final AudioManager audio;

    private int id;                       // 0 = mati
    private String lang, partial = "", tail; // tail: teks sebelum audio yang dikirim ulang
    private boolean fed, stopping, muted, heard;
    private volatile int maxGain = 12;    // batas penguatan suara, 1 = tanpa penguatan
    private long plainTrial;              // saat pindah ke "plain" karena "fed" tidak memberi hasil
    private int failures, networkFailures;
    private SpeechRecognizer recognizer;
    private Session session;
    private String lastText = "";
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
        tail = null;
        stopping = heard = false;
        plainTrial = 0;
        failures = networkFailures = 0;
        if (!SpeechRecognizer.isRecognitionAvailable(app)) { fatal("service-not-allowed"); return; }
        fed = Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("plain3", false);
        if (fed) {
            recorder = new Recorder();
            if (!recorder.open()) { recorder = null; fed = false; }
        }
        app.emit("mode", id, fed ? "fed" : "plain");
        open();
    }

    static volatile int mode = 7; // uji: 1 ganti sesi, 2 kirim ulang, 4 pipa kecil

    void setGain(int max) { if (BuildConfig.DEBUG && max >= 100) { mode = max - 100; return; } maxGain = Math.max(1, Math.min(max, 60)); }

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
        mute(true); // bunyi "tut" setiap sesi baru akan mengganggu kelas
        if (fed) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                s.read = pipe[0];
                // Pipa kecil, supaya audio yang belum dibaca pengenal tidak dianggap sudah diproses.
                if ((mode & 4) != 0) try { Os.fcntlInt(pipe[1].getFileDescriptor(), 1031, 8192); } catch (Exception ignored) { }
                s.feeder = new Feeder(recorder, pipe[1], () -> ui.post(() -> { s.cutAt = s.lastEvent = SystemClock.elapsedRealtime(); }));
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
            } catch (IOException e) { usePlain(false); return; }
        } else {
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
        s.lastEvent = SystemClock.elapsedRealtime();
        if (s.feeder != null) { s.feeder.start(); ui.postDelayed(() -> watch(s), 500); }
    }

    /** Mengakhiri sesi yang macet: ada suara orang tetapi tidak ada teks baru, atau tidak mau selesai. */
    private void watch(Session s) {
        if (session != s || id == 0 || stopping) return;
        long now = SystemClock.elapsedRealtime(), silent = now - s.lastEvent;
        boolean stuck = (mode & 2) == 0 ? s.cutAt != 0 && now - s.cutAt > 4000 : s.cutAt != 0 ? silent > 4000 || now - s.cutAt > 20000
            : silent > (s.spoke ? 4000 : 8000) && s.feeder.voiced() >= 40;
        if (!stuck) { ui.postDelayed(() -> watch(s), 500); return; }
        Log.w(TAG, "stuck, cut=" + (s.cutAt != 0) + " voiced=" + s.feeder.voiced());
        commit(partial);
        next(0);
    }

    /** Sesi berikutnya, dengan mengirim ulang suara yang belum menjadi teks. */
    private void next(long delay) {
        Feeder f = session == null ? null : session.feeder;
        if ((mode & 2) != 0 && !stopping && f != null && f.voiced() >= 20 && f.salvage()) tail = lastText;
        again(delay);
    }

    /** Membuang kata di awal yang mengulang akhir teks sebelumnya, akibat audio yang dikirim ulang. */
    private String clean(String t) {
        if (tail == null) return t;
        boolean zh = lang.startsWith("zh");
        String split = zh ? "(?<=.)" : "\\s+";
        String[] a = tail.trim().split(split), b = t.trim().split(split);
        for (int k = Math.min(8, Math.min(a.length, b.length)); k >= (zh ? 2 : 1); k--) {
            boolean same = true;
            for (int i = 0; i < k && same; i++) same = a[a.length - k + i].equalsIgnoreCase(b[i]);
            if (same) return String.join(zh ? "" : " ", Arrays.copyOfRange(b, k, b.length));
        }
        return t;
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
        // Baru diingat bila "plain" terbukti mendengar; ruangan bising tanpa orang bicara bukan bukti.
        plainTrial = remember ? System.currentTimeMillis() : 0;
        fed = false;
        failures = 0;
        closeSession();
        if (recorder != null) { recorder.close(); recorder = null; }
        if (id != 0) { app.emit("mode", id, "plain"); open(); }
    }

    private void commit(String text) {
        partial = "";
        if (id == 0 || text == null || text.trim().isEmpty()) return;
        String t = clean(text);
        tail = null;
        lastText = text;
        if (!t.trim().isEmpty()) app.emit("final", id, t);
    }

    private void gotSpeech() {
        failures = networkFailures = 0;
        heard = true;
        if (plainTrial != 0) {
            if (System.currentTimeMillis() - plainTrial < 10000) prefs.edit().putBoolean("plain3", true).apply();
            plainTrial = 0;
        }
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
        long cutAt, lastEvent;
        boolean spoke;

        private String first(Bundle b) {
            ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return l == null || l.isEmpty() || l.get(0) == null ? "" : l.get(0);
        }
        private boolean old() { return session != this || id == 0; }

        @Override public void onPartialResults(Bundle b) {
            String t = first(b);
            if (old() || t.isEmpty()) return;
            gotSpeech();
            if (!t.equals(partial)) {
                lastEvent = SystemClock.elapsedRealtime();
                spoke = true;
                if (feeder != null) feeder.progress();
            }
            if (feeder != null) feeder.unmark();
            partial = t;
            String shown = clean(t);
            if (!shown.trim().isEmpty()) app.emit("partial", id, shown);
        }
        @Override public void onSegmentResults(Bundle b) {
            if (old()) return;
            lastEvent = SystemClock.elapsedRealtime();
            if (BuildConfig.DEBUG) Log.i(TAG, "segment " + first(b));
            String t = first(b);
            if (feeder != null) feeder.unmark();
            if (feeder != null && t.length() > partial.length()) feeder.progress();
            if (!t.isEmpty()) gotSpeech();
            commit(t.isEmpty() ? partial : t);
        }
        @Override public void onEndOfSegmentedSession() {
            if (old()) return;
            commit(partial);
            next(0);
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
            if (silence) { next(0); return; }
            if (network) {
                if (++networkFailures > 20) fatal("network");
                else next(Math.min(500L * networkFailures, 3000));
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
        private final ArrayDeque<Chunk> queue = new ArrayDeque<>();
        private AudioRecord rec;
        private java.io.InputStream test; // hanya build debug: rekaman pengganti mikrofon
        private volatile boolean on = true;
        volatile int loud;
        private double peak = 20;     // kerasnya suara pembicara, mengikuti ruangan
        private final Gain gain = new Gain();
        private int ticks;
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
                // CAMCORDER disetel pabrik untuk suara dari jauh, VOICE_RECOGNITION untuk suara dekat.
                int[] sources = maxGain > 20
                    ? new int[] { MediaRecorder.AudioSource.CAMCORDER, MediaRecorder.AudioSource.VOICE_RECOGNITION }
                    : new int[] { MediaRecorder.AudioSource.VOICE_RECOGNITION };
                for (int source : sources) {
                    if (rec != null) rec.release();
                    rec = new AudioRecord(source, RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                    if (rec.getState() == AudioRecord.STATE_INITIALIZED) break;
                }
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
                double v = gain.apply(b, maxGain);
                level(v);
                if (v > LOUD && ++loud == LOUD_CHUNKS)
                    ui.post(() -> { if (recorder == this && !heard && networkFailures == 0) usePlain(true); });
                synchronized (queue) {
                    if (queue.size() >= QUEUE_MAX) queue.poll();
                    queue.add(new Chunk(b, gain.speech == 0 ? 1 : v / gain.speech));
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
        private void level(double v) {
            peak = Math.max(Math.max(v, 20), peak * 0.99);
            // Di ruangan bising, jeda tidak pernah benar-benar sunyi: bandingkan dengan derau ruangan.
            hush = v < Math.max(peak * 0.12, Math.min(gain.noise * 1.6, peak * 0.4)) ? hush + 1 : 0;
            if (++ticks % 2 == 0) {
                String out = String.valueOf(Math.round(v * gain.now));
                ui.post(() -> { if (recorder == this && id != 0) app.emit("level", id, out); });
            }
            boolean now = hush >= 5;
            if (now == quiet) return;
            quiet = now;
            ui.post(() -> { if (recorder == this && id != 0) app.emit("quiet", id, now ? "1" : "0"); });
        }

        private int readTest(byte[] b) {
            // Emulator lebih lambat dari HP: tunggu pengenal supaya tidak ada audio yang terbuang.
            try { do Thread.sleep(100); while (on && queue.size() > 10); test.read(b); } catch (IOException | InterruptedException ignored) { }
            return b.length;
        }

        /** null bila perekaman selesai dan antrean kosong. */
        Chunk take(Feeder f) throws InterruptedException {
            synchronized (queue) {
                while (queue.isEmpty()) {
                    if (!on || f.closed) return null;
                    queue.wait(200);
                }
                return f.closed ? null : queue.poll();
            }
        }
        void putBack(ArrayDeque<Chunk> chunks) {
            synchronized (queue) { while (!chunks.isEmpty()) queue.addFirst(chunks.pollLast()); }
        }
        void close() { on = false; }
    }

    private static class Chunk {
        final byte[] pcm;
        final double loud;   // dibanding suara pembicara: 1 = sedang bicara, mendekati 0 = diam
        boolean resent;
        Chunk(byte[] pcm, double loud) { this.pcm = pcm; this.loud = loud; }
    }

    /**
     * Penguat otomatis. Sumber VOICE_RECOGNITION tidak memperkuat suara sama sekali, jadi pembicara
     * yang jauh terlalu pelan untuk dikenali. Penguatan mengikuti suara orang, bukan derau ruangan.
     */
    private static class Gain {
        private static final double TARGET = 2500; // rata-rata amplitudo suara yang dituju
        private double lastIn, lastOut;
        double speech;
        double noise = 200;
        volatile double now = 1;

        /** Memperkuat di tempat; mengembalikan kerasnya suara asli. */
        double apply(byte[] b, int max) {
            int n = b.length / 2;
            double[] x = new double[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double in = (short) ((b[2 * i] & 255) | (b[2 * i + 1] << 8));
                lastOut = 0.96 * (lastOut + in - lastIn); // buang dengung AC dan getaran di bawah ~100 Hz
                lastIn = in;
                x[i] = lastOut;
                sum += Math.abs(lastOut);
            }
            double v = sum / n;
            noise = v < noise ? Math.max(1, noise * 0.7 + v * 0.3) : Math.min(noise * 1.004, 3000);
            if (v > noise * 1.7) speech = v > speech ? speech * 0.5 + v * 0.5 : speech * 0.985 + v * 0.015;
            double want = speech == 0 ? Math.min(max, 4) : Math.max(1, Math.min(max, TARGET / speech));
            double from = now, to = want < from ? want : Math.min(want, from * 1.25);
            for (int i = 0; i < n; i++) {
                double y = x[i] * (from + (to - from) * Math.min(1, i / (n * 0.2)));
                double a = Math.abs(y);
                if (a > 24000) y = Math.signum(y) * (24000 + 8000 * Math.tanh((a - 24000) / 8000)); // tanpa pecah
                int s = (int) y;
                b[2 * i] = (byte) s;
                b[2 * i + 1] = (byte) (s >> 8);
            }
            now = to;
            return v;
        }
    }

    /** Mengalirkan antrean ke satu sesi pengenal. */
    private static class Feeder extends Thread {
        private final Recorder from;
        private final ParcelFileDescriptor pipe;
        private final Runnable onCut;
        private final ArrayDeque<Chunk> after = new ArrayDeque<>(); // dikirim setelah pengenal berhenti mendengar
        private final ArrayDeque<Chunk> pending = new ArrayDeque<>(); // terkirim, belum tampak sebagai teks
        private boolean marked;
        volatile boolean closed;

        Feeder(Recorder from, ParcelFileDescriptor pipe, Runnable onCut) { this.from = from; this.pipe = pipe; this.onCut = onCut; }

        @Override public void run() {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe)) {
                Chunk b;
                int sent = 0, calm = 0;
                while ((b = from.take(this)) != null) {
                    synchronized (after) {
                        if (marked) { if (after.size() >= REPLAY_MAX) after.poll(); after.add(b); }
                    }
                    synchronized (pending) { if (pending.size() >= CUT_MAX) pending.poll(); pending.add(b); }
                    long t = SystemClock.elapsedRealtime();
                    out.write(b.pcm);
                    // Saat mengejar antrean, paling cepat dua kali kecepatan bicara.
                    long rest = 50 - (SystemClock.elapsedRealtime() - t);
                    if ((mode & 4) != 0 && rest > 0) Thread.sleep(rest);
                    sent++;
                    calm = b.loud < 0.35 ? calm + 1 : 0;
                    if ((mode & 1) != 0 && (sent >= CUT_MIN && calm >= 3 || sent >= CUT_SOON && b.loud < 0.5 || sent >= CUT_MAX)) {
                        onCut.run(); // pipa tertutup di bawah; sisa suara menunggu sesi berikutnya
                        break;
                    }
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

        /** Teks baru datang: semua kecuali sekitar satu detik terakhir sudah diproses. */
        void progress() { synchronized (pending) { while (pending.size() > 10) pending.poll(); } }
        int voiced() {
            int n = 0;
            synchronized (pending) { for (Chunk c : pending) if (c.loud >= 0.35 && !c.resent) n++; }
            return n;
        }
        /** Mengembalikan audio ke antrean, paling banyak sekali untuk setiap potongan. */
        boolean salvage() {
            closed = true;
            synchronized (pending) {
                ArrayDeque<Chunk> again = new ArrayDeque<>();
                for (Chunk c : pending) if (!c.resent) { c.resent = true; again.add(c); }
                pending.clear();
                Log.w(TAG, "resend " + again.size());
                if (again.isEmpty()) return false;
                from.putBack(again);
                return true;
            }
        }
    }
}
