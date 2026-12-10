package net.kianouch.watchclaude;

import android.content.Context;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/** Lecture à voix haute des réponses (voix de la montre), en français. */
final class Speaker {
    private TextToSpeech tts;
    private boolean ready;

    Speaker(Context ctx) {
        tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
            ready = status == TextToSpeech.SUCCESS;
            if (ready) tts.setLanguage(Locale.FRANCE);
        });
    }

    boolean isSpeaking() {
        return ready && tts.isSpeaking();
    }

    void speak(String text) {
        if (!ready || text == null || text.isEmpty()) return;
        String t = text.replaceAll("https?://\\S+", " (lien) ")
                .replaceAll("[*_`#>|~\\[\\]]", " ")
                .replaceAll("\\s+", " ").trim();
        // Limite du moteur de synthèse : on découpe en morceaux.
        int max = Math.max(200, TextToSpeech.getMaxSpeechInputLength() - 10);
        boolean first = true;
        while (!t.isEmpty()) {
            int end = Math.min(max, t.length());
            if (end < t.length()) {
                int cut = t.lastIndexOf(". ", end);
                if (cut > max / 2) end = cut + 1;
            }
            tts.speak(t.substring(0, end), first ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
                    null, "wc" + t.length());
            first = false;
            t = t.substring(end).trim();
        }
    }

    void stop() {
        if (ready) tts.stop();
    }

    void shutdown() {
        tts.shutdown();
    }
}
