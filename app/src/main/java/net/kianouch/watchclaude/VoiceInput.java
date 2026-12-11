package net.kianouch.watchclaude;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/**
 * Écoute dans l'appli elle-même (sans l'écran plein de Google) : reconnaissance vocale de la montre,
 * en français, texte partiel en direct, fin automatique quand on se tait.
 */
final class VoiceInput {

    interface Listener {
        void onReady();

        /** Volume de la voix (pour animer le bouton), environ de -2 à 10. */
        void onLevel(float rms);

        void onPartial(String text);

        void onFinal(String text);

        /** Rien entendu ou erreur : message court à afficher (null si annulé par l'utilisateur). */
        void onFailed(String message, boolean permission);
    }

    private final Context ctx;
    private final Listener listener;
    private SpeechRecognizer recognizer;
    private boolean listening;
    private String lastPartial = "";

    VoiceInput(Context ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
    }

    static boolean available(Context ctx) {
        return SpeechRecognizer.isRecognitionAvailable(ctx);
    }

    boolean isListening() {
        return listening;
    }

    void start() {
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
            recognizer.setRecognitionListener(new Callbacks());
        }
        lastPartial = "";
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        listening = true;
        recognizer.startListening(i);
    }

    /** Fin de la phrase demandée par l'utilisateur : on garde ce qui a été entendu. */
    void finish() {
        if (recognizer != null && listening) recognizer.stopListening();
    }

    void cancel() {
        listening = false;
        if (recognizer != null) recognizer.cancel();
    }

    void destroy() {
        listening = false;
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (r == null || r.isEmpty() || r.get(0) == null) ? "" : r.get(0).trim();
    }

    private class Callbacks implements RecognitionListener {
        @Override
        public void onReadyForSpeech(Bundle params) {
            listener.onReady();
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
            listener.onLevel(rmsdB);
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onError(int error) {
            if (!listening) return;
            listening = false;
            // Fin de phrase sans résultat final, mais on avait du texte partiel : on l'envoie.
            if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                    && !lastPartial.isEmpty()) {
                listener.onFinal(lastPartial);
                return;
            }
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    listener.onFailed("Je n'ai rien entendu. Touche le micro pour réessayer.", false);
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    listener.onFailed("Autorise le micro pour WatchClaude.", true);
                    break;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    listener.onFailed("Reconnaissance vocale indisponible (réseau).", false);
                    break;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                    listener.onFailed("Micro occupé, réessaie.", false);
                    break;
                case SpeechRecognizer.ERROR_CLIENT:
                    listener.onFailed(null, false);
                    break;
                default:
                    listener.onFailed("Erreur de reconnaissance vocale (" + error + ").", false);
                    break;
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (!listening) return;
            listening = false;
            String text = first(results);
            if (text.isEmpty()) text = lastPartial;
            if (text.isEmpty()) listener.onFailed("Je n'ai rien entendu. Touche le micro pour réessayer.", false);
            else listener.onFinal(text);
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            String t = first(partialResults);
            if (!t.isEmpty()) {
                lastPartial = t;
                listener.onPartial(t);
            }
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    }
}
