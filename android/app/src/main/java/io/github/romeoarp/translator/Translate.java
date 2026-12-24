package io.github.romeoarp.translator;

import android.icu.text.Transliterator;
import android.os.Build;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Penerjemah ML Kit yang berjalan di HP. Pasangan bahasa ditulis "zh>id". Dipanggil dari thread UI. */
class Translate {
    private final MainActivity app;
    private final Map<String, Translator> ready = new HashMap<>();
    private final Set<String> loading = new HashSet<>();
    private Transliterator toSimplified, toTraditional;

    Translate(MainActivity app) {
        this.app = app;
        // ML Kit memakai aksara Sederhana, sedangkan Taiwan memakai aksara Tradisional.
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                toSimplified = Transliterator.getInstance("Traditional-Simplified");
                toTraditional = Transliterator.getInstance("Simplified-Traditional");
            } catch (RuntimeException ignored) { }
        }
    }

    void prepare(String pair, boolean download) {
        if (ready.containsKey(pair)) { app.emit("mtReady", 0, pair); return; }
        if (loading.contains(pair)) { app.emit("mtLoading", 0, pair); return; }
        String[] l = pair.split(">");
        // Tanpa pengubah aksara (Android 9 ke bawah), terjemahan ke Mandarin tetap lewat MyMemory.
        if (l[1].equals("zh") && toTraditional == null) return;
        if (download) { fetch(pair, l); return; }
        RemoteModelManager m = RemoteModelManager.getInstance();
        Tasks.whenAllSuccess(m.isModelDownloaded(model(l[0])), m.isModelDownloaded(model(l[1])))
            .addOnSuccessListener(app, r -> {
                if (r.contains(Boolean.FALSE)) app.emit("mtNeed", 0, pair);
                else fetch(pair, l);
            });
    }

    private static TranslateRemoteModel model(String lang) { return new TranslateRemoteModel.Builder(lang).build(); }

    private void fetch(String pair, String[] l) {
        loading.add(pair);
        app.emit("mtLoading", 0, pair);
        Translator t = Translation.getClient(new TranslatorOptions.Builder()
            .setSourceLanguage(l[0]).setTargetLanguage(l[1]).build());
        t.downloadModelIfNeeded(new DownloadConditions.Builder().build())
            .addOnSuccessListener(v -> {
                loading.remove(pair);
                ready.put(pair, t);
                app.emit("mtReady", 0, pair);
            })
            .addOnFailureListener(e -> {
                loading.remove(pair);
                t.close();
                app.emit("mtError", 0, pair);
            });
    }

    void run(int id, String pair, String text) {
        Translator t = ready.get(pair);
        if (t == null) { app.emit("mtFail", id, null); return; }
        if (pair.startsWith("zh") && toSimplified != null) text = toSimplified.transliterate(text);
        boolean traditional = pair.endsWith("zh");
        t.translate(text)
            .addOnSuccessListener(s -> app.emit("mtText", id, traditional ? toTraditional.transliterate(s) : s))
            .addOnFailureListener(e -> app.emit("mtFail", id, null));
    }

    void close() {
        for (Translator t : ready.values()) t.close();
        ready.clear();
    }
}
