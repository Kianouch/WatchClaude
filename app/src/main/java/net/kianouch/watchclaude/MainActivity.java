package net.kianouch.watchclaude;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * WatchClaude : Claude sur la Galaxy Watch Ultra 2 (version : voir app/build.gradle).
 *
 * Depuis la 0.4, l'appli parle directement à l'API Anthropic (clé API stockée chiffrée sur la montre),
 * sans moteur web : appli légère, réponses plus rapides, moins de batterie.
 * - gros bouton micro : dictée de la montre, réponse affichée en direct, vibration à la fin ;
 * - ouverture par l'assistant de la montre (si elle le permet) ou par le double appui sur une touche :
 *   la dictée démarre tout de suite ;
 * - menu ⋯ : nouvelle conversation, questions rapides, modèle (Opus / Sonnet / Haiku), lecture à voix
 *   haute, écoute à l'ouverture, taille du texte, mémoire, clé API, mises à jour.
 * Le mode claude.ai (moteur web, 0.9 à 0.14) a été retiré en 0.15 : trop lourd pour la montre.
 */
public class MainActivity extends Activity {

    private static final String PREFS = "watchclaude";
    private static final String PREF_MODEL = "model";
    private static final String PREF_TTS = "tts_enabled";
    private static final String PREF_AUTO_LISTEN = "auto_listen";
    private static final String PREF_TEXT_SIZE = "text_size";
    private static final String PREF_PROMPTS = "quick_prompts";
    private static final String PREF_LAST_Q = "last_question";
    private static final String PREF_LAST_A = "last_answer";

    /** Clé API envoyée depuis l'ordinateur : adb shell am start … --es api_key sk-ant-… */
    static final String EXTRA_API_KEY = "api_key";

    private static final String[] DEFAULT_PROMPTS = {
            "Quel temps fera-t-il aujourd'hui ?",
            "Quoi de neuf dans l'actualité ce matin ?",
            "Donne-moi une idée de repas rapide pour ce soir",
            "Traduis en anglais : "
    };
    private static final int[] TEXT_SIZES = {15, 18, 22};
    private static final String[] TEXT_SIZE_NAMES = {"normal", "grand", "très grand"};

    private static final int REQ_SPEECH = 1;
    private static final int REQ_PERMS = 2;
    private static final int REQ_MIC = 3;
    private static final int REQ_ROLE = 4;
    private static final String PREF_ASSIST_NEVER = "assistant_never_ask";
    private static final String PREF_WIFI_ASK = "wifi_ask_for_update";

    /** Écran en cours, pour l'avis de mise à jour en arrière-plan (voir Updater). */
    static volatile MainActivity current;

    /** Conversation gardée tant que l'appli vit (remise à zéro après 30 min sans question). */
    private static final ClaudeClient claude = new ClaudeClient();
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private ApiKeyStore keys;
    private Updater updater;
    private Speaker speaker;
    private VoiceInput voice;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private ScrollView scroll;
    private TextView statusText, questionText, answerText;
    private ImageButton btnMic;
    private boolean waiting;
    private long askId;

    private Memory memory;
    private HomeAssistant home;

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        keys = new ApiKeyStore(prefs);
        memory = new Memory(this, prefs);
        claude.setMemory(memory.context());
        home = new HomeAssistant(prefs);
        applyHomeAssistant();
        setContentView(makeWatchView());
        speaker = new Speaker(this);
        voice = new VoiceInput(this, new VoiceCallbacks());
        current = this;

        String q = prefs.getString(PREF_LAST_Q, null);
        String a = prefs.getString(PREF_LAST_A, null);
        if (a != null && !claude.isEmpty()) showExchange(q, a);
        else showExchange(null, "Touche le micro et pose ta question.");
        if (!keys.has()) setStatus("Ajoute ta clé API : menu ⋯ > Clé API");

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
        }

        updater = new Updater(this);
        Updater.schedule(this);
        if (getIntent().getBooleanExtra(Updater.EXTRA_OFFER, false)) updater.check(true);
        else updater.checkDaily(prefs);

        if (savedInstanceState == null) {
            // Au démarrage : proposer de devenir l'assistant par défaut (sinon, écoute directe).
            // (Sauf ouverture depuis l'ordinateur : clé API ou mémoire.)
            Intent in = getIntent();
            boolean fromComputer = in != null && (in.hasExtra(EXTRA_API_KEY)
                    || in.hasExtra(Memory.EXTRA_URL) || in.hasExtra(Memory.EXTRA_TOKEN)
                    || in.hasExtra(HomeAssistant.EXTRA_URL) || in.hasExtra(HomeAssistant.EXTRA_TOKEN));
            if (fromComputer || !maybeOfferDefaultAssistant()) handleIntent(in);
        }
    }

    void offerUpdateNow() {
        if (updater != null) updater.check(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(Updater.EXTRA_OFFER, false)) {
            updater.check(true);
            return;
        }
        handleIntent(intent);
    }

    /** Clé API reçue de l'ordinateur ; ouverture par l'assistant ou le lanceur : on écoute tout de suite. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        // Depuis l'ordinateur (install.ps1) : clé API, adresse et jeton de la mémoire importée.
        boolean fromComputer = false;
        String key = intent.getStringExtra(EXTRA_API_KEY);
        if (key != null && !key.trim().isEmpty()) {
            intent.removeExtra(EXTRA_API_KEY);
            saveKey(key);
            fromComputer = true;
        }
        if (intent.hasExtra(Memory.EXTRA_URL) || intent.hasExtra(Memory.EXTRA_TOKEN)) {
            String url = intent.getStringExtra(Memory.EXTRA_URL);
            String tok = intent.getStringExtra(Memory.EXTRA_TOKEN);
            intent.removeExtra(Memory.EXTRA_URL);
            intent.removeExtra(Memory.EXTRA_TOKEN);
            try {
                memory.configure(url, tok);
                syncMemory(true);
            } catch (Exception e) {
                toast("Mémoire : " + e.getMessage());
            }
            fromComputer = true;
        }
        if (intent.hasExtra(HomeAssistant.EXTRA_URL) || intent.hasExtra(HomeAssistant.EXTRA_TOKEN)) {
            String url = intent.getStringExtra(HomeAssistant.EXTRA_URL);
            String tok = intent.getStringExtra(HomeAssistant.EXTRA_TOKEN);
            intent.removeExtra(HomeAssistant.EXTRA_URL);
            intent.removeExtra(HomeAssistant.EXTRA_TOKEN);
            try {
                home.configure(url, tok);
                applyHomeAssistant();
                toast(home.enabled() ? "Home Assistant connecté" : "Home Assistant retiré");
            } catch (Exception e) {
                toast("Home Assistant : " + e.getMessage());
            }
            fromComputer = true;
        }
        if (fromComputer) return;
        String action = intent.getAction();
        boolean assist = Intent.ACTION_ASSIST.equals(action) || Intent.ACTION_VOICE_COMMAND.equals(action)
                || "android.intent.action.VOICE_ASSIST".equals(action);
        boolean launch = Intent.ACTION_MAIN.equals(action);
        if (!canAsk() || waiting) return;
        if (assist || (launch && prefs.getBoolean(PREF_AUTO_LISTEN, true))) {
            // Petit délai : laisser l'écran s'afficher avant d'écouter.
            handler.postDelayed(this::dictate, 250);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        syncMemory(false);   // au plus une fois par heure, seulement si le fichier a changé
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updater != null) updater.checkDaily(prefs);
    }

    @Override
    public void onBackPressed() {
        // On met l'appli de côté (la conversation reste).
        speaker.stop();
        moveTaskToBack(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (voice.isListening()) {
            voice.cancel();
            endListeningUi();
        }
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        voice.destroy();
        handler.removeCallbacksAndMessages(null);
        speaker.shutdown();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ interface ronde

    /** Clé API enregistrée : on peut poser des questions. */
    private boolean canAsk() {
        return keys.has();
    }

    // ------------------------------------------------------------------ mise à jour et Wi-Fi

    private boolean onWifi() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
        return c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    /** Mise à jour : l'APK pèse ~100 Mo, on propose d'abord le Wi-Fi s'il est coupé. */
    private void checkUpdateWithWifi() {
        if (!prefs.getBoolean(PREF_WIFI_ASK, true) || onWifi()) {
            updater.check(true);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Activer le Wi-Fi ?")
                .setMessage("La mise à jour pèse une cinquantaine de Mo. Activer le Wi-Fi d'abord ?")
                .setPositiveButton("Oui", (d, w) -> openWifiThenUpdate())
                .setNegativeButton("Continuer sans", (d, w) -> updater.check(true))
                .show();
    }

    private ConnectivityManager.NetworkCallback wifiWait;

    /** Android ne laisse plus une appli allumer le Wi-Fi : on ouvre le réglage et on reprend une fois connecté. */
    private void openWifiThenUpdate() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm != null && wifiWait == null) {
            wifiWait = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    handler.post(() -> {
                        if (wifiWait != null) {
                            try {
                                cm.unregisterNetworkCallback(wifiWait);
                            } catch (Exception ignored) {
                            }
                            wifiWait = null;
                        }
                        toast("Wi-Fi connecté : recherche de la mise à jour");
                        updater.check(true);
                    });
                }
            };
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), wifiWait);
        }
        try {
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            toast("Active le Wi-Fi, la mise à jour reprendra toute seule");
        } catch (ActivityNotFoundException e) {
            toast("Réglage Wi-Fi introuvable : active-le dans les paramètres");
        }
    }

    private View makeWatchView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        int w = getResources().getDisplayMetrics().widthPixels;
        int side = Math.round(w * 0.12f);           // marges pour l'écran rond

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(side, Math.round(w * 0.16f), side, dp(96));

        statusText = text(13, 0xFFD97757, true);
        questionText = text(13, 0xFFA39E94, true);
        answerText = text(textSize(), 0xFFECE7DE, false);
        answerText.setLineSpacing(0, 1.15f);
        col.addView(statusText);
        col.addView(questionText);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(6);
        col.addView(answerText, alp);
        scroll.addView(col);
        root.addView(scroll, matchParent());

        // Couronne / lunette rotative : fait défiler la réponse.
        scroll.setOnGenericMotionListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_SCROLL
                    && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                float delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
                        * ViewConfiguration.get(this).getScaledVerticalScrollFactor();
                scroll.smoothScrollBy(0, Math.round(delta));
                return true;
            }
            return false;
        });

        // Dégradé noir en bas, pour que les boutons restent lisibles au-dessus du texte.
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xFF000000, 0xE6000000, 0x00000000}));
        root.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(92),
                Gravity.BOTTOM));

        // Boutons : clavier, micro (gros), menu.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton btnKeyboard = roundButton(R.drawable.ic_keyboard, R.drawable.btn_small_bg,
                "Écrire une question", v -> typeQuestion());
        btnMic = roundButton(R.drawable.ic_mic, R.drawable.btn_voice_bg,
                "Poser une question à voix haute", v -> onMicPressed());
        ImageButton btnMenu = roundButton(R.drawable.ic_more, R.drawable.btn_small_bg, "Menu", v -> showMenu());
        bar.addView(btnKeyboard, sized(44, 0, 8));
        bar.addView(btnMic, sized(64, 0, 0));
        bar.addView(btnMenu, sized(44, 8, 0));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = dp(10);
        root.addView(bar, blp);
        scroll.requestFocus();
        return root;
    }

    private TextView text(int sp, int color, boolean center) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (center) t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setVisibility(View.GONE);
        return t;
    }

    private ImageButton roundButton(int icon, int bg, String description, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setBackgroundResource(bg);
        b.setContentDescription(description);
        b.setOnClickListener(click);
        b.setElevation(dp(3));
        return b;
    }

    private LinearLayout.LayoutParams sized(int sizeDp, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.leftMargin = dp(leftDp);
        lp.rightMargin = dp(rightDp);
        return lp;
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void setStatus(String s) {
        statusText.setText(s == null ? "" : s);
        statusText.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showExchange(String question, String answer) {
        questionText.setText(question == null ? "" : "« " + question + " »");
        questionText.setVisibility(question == null || question.isEmpty() ? View.GONE : View.VISIBLE);
        answerText.setText(answer == null ? "" : answer);
        answerText.setVisibility(answer == null || answer.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void setWaiting(boolean on) {
        waiting = on;
        if (on) {
            // L'écran reste allumé le temps que Claude réponde.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            btnMic.setImageResource(R.drawable.ic_stop);
            btnMic.setContentDescription("Arrêter la réponse");
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            btnMic.setImageResource(R.drawable.ic_mic);
            btnMic.setContentDescription("Poser une question à voix haute");
        }
    }

    private int textSize() {
        int i = prefs.getInt(PREF_TEXT_SIZE, 1);
        return TEXT_SIZES[Math.max(0, Math.min(TEXT_SIZES.length - 1, i))];
    }

    private String model() {
        return prefs.getString(PREF_MODEL, ClaudeClient.DEFAULT_MODEL);
    }

    private static String modelName(String id) {
        for (String[] m : ClaudeClient.MODELS) if (m[0].equals(id)) return m[1];
        return id;
    }

    // ------------------------------------------------------------------ poser une question

    private void onMicPressed() {
        if (voice.isListening()) {
            voice.finish();          // j'ai fini de parler : on envoie
            return;
        }
        if (speaker.isSpeaking()) {
            speaker.stop();
            return;
        }
        if (waiting) {
            askId++;                 // on ignore la fin de la réponse en cours
            claude.cancel();
            setWaiting(false);
            setStatus("Réponse interrompue");
            return;
        }
        dictate();
    }

    /** Écoute dans l'appli : pas d'écran plein de Google, le texte s'affiche en direct sur l'écran rond. */
    private void dictate() {
        if (!canAsk()) {
            editApiKey();
            return;
        }
        if (waiting || voice.isListening()) return;
        if (!VoiceInput.available(this)) {
            dictateWithSystemScreen();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        speaker.stop();
        setStatus("Je t'écoute…");
        showExchange("", "");
        questionText.setVisibility(View.VISIBLE);
        questionText.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize());
        questionText.setTextColor(0xFFECE7DE);
        btnMic.setImageResource(R.drawable.ic_mic);
        btnMic.setContentDescription("J'ai fini de parler");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        voice.start();
    }

    private void endListeningUi() {
        btnMic.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
        questionText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        questionText.setTextColor(0xFFA39E94);
        if (!waiting) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private class VoiceCallbacks implements VoiceInput.Listener {
        @Override
        public void onReady() {
            setStatus("Je t'écoute…");
        }

        @Override
        public void onLevel(float rms) {
            // Le bouton micro « respire » avec la voix.
            float s = 1f + Math.max(0f, Math.min(10f, rms)) / 28f;
            btnMic.setScaleX(s);
            btnMic.setScaleY(s);
        }

        @Override
        public void onPartial(String text) {
            questionText.setText(text);
            questionText.setVisibility(View.VISIBLE);
        }

        @Override
        public void onFinal(String text) {
            endListeningUi();
            ask(text);
        }

        @Override
        public void onFailed(String message, boolean permission) {
            endListeningUi();
            showExchange(null, null);
            setStatus(message == null ? "" : message);
            if (permission) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
    }

    /** Secours si la montre n'offre pas la reconnaissance vocale aux applis : écran de dictée du système. */
    private void dictateWithSystemScreen() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Ta question pour Claude");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            toast("Pas de dictée sur cette montre : utilise le clavier");
            typeQuestion();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_MIC) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) dictate();
        else setStatus("Sans le micro, utilise le clavier (ou autorise-le dans les paramètres).");
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_ROLE) {
            if (isDefaultAssistant()) toast("WatchClaude est ton assistant par défaut");
            else openAssistantSettings();
            return;
        }
        if (code != REQ_SPEECH || result != RESULT_OK || data == null) return;
        ArrayList<String> heard = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (heard != null && !heard.isEmpty() && !heard.get(0).trim().isEmpty()) ask(heard.get(0).trim());
    }

    /** Clavier de la montre (qui propose aussi sa propre dictée). */
    private void typeQuestion() {
        promptText("Ta question", "", "Envoyer", q -> {
            if (!q.isEmpty()) ask(q);
        });
    }

    private void ask(String question) {
        String fact = Memory.rememberRequest(question);
        if (fact != null) {
            remember(question, fact);
            return;
        }
        String key = keys.load();
        if (key == null) {
            editApiKey();
            return;
        }
        speaker.stop();
        final long id = ++askId;
        showExchange(question, "");
        scroll.scrollTo(0, 0);
        setStatus(modelName(model()) + " réfléchit…");
        setWaiting(true);
        final String model = model();
        claude.setMemory(memory.context());
        worker.execute(() -> {
            try {
                claude.ask(key, model, question, new ClaudeClient.Listener() {
                    @Override
                    public void onText(String soFar) {
                        handler.post(() -> {
                            if (id != askId) return;
                            setStatus("");
                            answerText.setText(soFar);
                            answerText.setVisibility(View.VISIBLE);
                        });
                    }

                    @Override
                    public void onDone(String text) {
                        handler.post(() -> {
                            if (id != askId) return;
                            showResult(question, text, null);
                        });
                    }

                    @Override
                    public void onError(String message) {
                        handler.post(() -> {
                            if (id != askId) return;
                            showResult(question, null, message);
                        });
                    }
                });
            } catch (Throwable t) {
                // Problème inattendu (bibliothèque, mémoire…) : on l'affiche au lieu de planter.
                handler.post(() -> {
                    if (id == askId) showResult(question, null, "Erreur interne : " + t);
                });
            }
        });
    }

    private void showResult(String question, String answer, String error) {
        setWaiting(false);
        if (error != null) {
            setStatus(error);
            return;
        }
        setStatus("");
        showExchange(question, answer);
        prefs.edit().putString(PREF_LAST_Q, question).putString(PREF_LAST_A, answer).apply();
        // Petite vibration : la réponse est là.
        getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        if (prefs.getBoolean(PREF_TTS, true)) speaker.speak(answer);
    }

    private void newConversation() {
        speaker.stop();
        askId++;
        claude.cancel();
        claude.reset();
        setWaiting(false);
        prefs.edit().remove(PREF_LAST_Q).remove(PREF_LAST_A).apply();
        showExchange(null, "Nouvelle conversation. Touche le micro.");
        setStatus("");
    }

    // ------------------------------------------------------------------ clé API

    private void editApiKey() {
        promptText("Clé API (sk-ant-…)", "", "Enregistrer", this::saveKey);
        toast("Plus simple depuis l'ordinateur : voir le README");
    }

    private void saveKey(String key) {
        key = key.trim();
        if (!key.startsWith("sk-ant-")) {
            toast("Ce n'est pas une clé API Anthropic (sk-ant-…)");
            return;
        }
        try {
            keys.save(key);
            claude.reset();
            setStatus("");
            showExchange(null, "Clé API enregistrée (" + keys.hint() + "). Touche le micro.");
        } catch (Exception e) {
            toast("Impossible d'enregistrer la clé : " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ assistant par défaut

    private RoleManager roles() {
        return getSystemService(RoleManager.class);
    }

    private boolean isDefaultAssistant() {
        try {
            RoleManager rm = roles();
            return rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)
                    && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT);
        } catch (Exception e) {
            return false;
        }
    }

    /** Au démarrage, tant que WatchClaude n'est pas l'assistant : on propose. true si la question est posée. */
    private boolean maybeOfferDefaultAssistant() {
        if (isDefaultAssistant() || prefs.getBoolean(PREF_ASSIST_NEVER, false)) return false;
        new AlertDialog.Builder(this)
                .setTitle("Assistant par défaut ?")
                .setMessage("Faire de WatchClaude l'assistant vocal de la montre, à la place de Gemini ou Bixby ?")
                .setPositiveButton("Oui", (d, w) -> becomeDefaultAssistant())
                .setNegativeButton("Plus tard", null)
                .setNeutralButton("Ne plus demander", (d, w) -> {
                    prefs.edit().putBoolean(PREF_ASSIST_NEVER, true).apply();
                    toast("C'est noté. Menu ⋯ > Assistant par défaut, si tu changes d'avis.");
                })
                .show();
        return true;
    }

    /** Demande à Android le rôle d'assistant ; s'il refuse ou ne sait pas, on ouvre le réglage. */
    private void becomeDefaultAssistant() {
        try {
            RoleManager rm = roles();
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), REQ_ROLE);
                return;
            }
        } catch (Exception ignored) {
            // Rôle non demandable sur cette montre : réglage manuel.
        }
        openAssistantSettings();
    }

    /** Écran des applis par défaut / de l'assistant, selon ce que la montre propose. */
    private void openAssistantSettings() {
        String[] actions = {
                Settings.ACTION_VOICE_INPUT_SETTINGS,
                Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                Settings.ACTION_SETTINGS
        };
        for (String a : actions) {
            try {
                startActivity(new Intent(a));
                toast("Choisis WatchClaude comme assistant (appli d'assistance)");
                return;
            } catch (ActivityNotFoundException ignored) {
                // Écran absent sur cette montre : on essaie le suivant.
            }
        }
        toast("Réglage introuvable sur cette montre");
    }

    // ------------------------------------------------------------------ menu

    private List<String> prompts() {
        String saved = prefs.getString(PREF_PROMPTS, null);
        List<String> list = new ArrayList<>();
        for (String s : (saved == null ? String.join("\n", DEFAULT_PROMPTS) : saved).split("\n")) {
            if (!s.trim().isEmpty()) list.add(s.trim());
        }
        return list;
    }

    private void showMenu() {
        boolean tts = prefs.getBoolean(PREF_TTS, true);
        boolean auto = prefs.getBoolean(PREF_AUTO_LISTEN, true);
        boolean wifiAsk = prefs.getBoolean(PREF_WIFI_ASK, true);
        int size = prefs.getInt(PREF_TEXT_SIZE, 1);
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add("＋ Nouvelle conversation");
        actions.add(this::newConversation);
        items.add("⚡ Questions rapides");
        actions.add(this::showPrompts);
        items.add("🧠 Modèle : " + modelName(model()));
        actions.add(this::chooseModel);
        items.add("📒 Mémoire (" + memory.facts().size() + (memory.hasSource() ? " + importée" : "") + ")");
        actions.add(this::showMemory);
        items.add("🏠 Home Assistant : " + (!home.configured() ? "non configuré" : home.enabled() ? "activé" : "désactivé"));
        actions.add(this::toggleHomeAssistant);
        items.add("🔑 Clé API : " + keys.hint());
        actions.add(this::editApiKey);
        items.add("🔊 Lecture à voix haute : " + (tts ? "oui" : "non"));
        actions.add(() -> {
            prefs.edit().putBoolean(PREF_TTS, !tts).apply();
            if (tts) speaker.stop();
            toast(!tts ? "Réponses lues à voix haute" : "Lecture coupée");
        });
        items.add("🎙 Écoute dès l'ouverture : " + (auto ? "oui" : "non"));
        actions.add(() -> {
            prefs.edit().putBoolean(PREF_AUTO_LISTEN, !auto).apply();
            toast(!auto ? "L'écoute démarre à l'ouverture" : "Plus d'écoute à l'ouverture");
        });
        items.add("🔠 Texte : " + TEXT_SIZE_NAMES[size]);
        actions.add(() -> {
            int next = (size + 1) % TEXT_SIZES.length;
            prefs.edit().putInt(PREF_TEXT_SIZE, next).apply();
            answerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZES[next]);
        });
        items.add("🤖 Assistant par défaut : " + (isDefaultAssistant() ? "oui" : "non"));
        actions.add(() -> {
            if (isDefaultAssistant()) openAssistantSettings();
            else becomeDefaultAssistant();
        });
        items.add("⬇ Mises à jour (version " + Updater.installedVersion(this) + ")");
        actions.add(this::checkUpdateWithWifi);
        items.add("📶 Proposer le Wi-Fi pour les mises à jour : " + (wifiAsk ? "oui" : "non"));
        actions.add(() -> prefs.edit().putBoolean(PREF_WIFI_ASK, !wifiAsk).apply());
        new AlertDialog.Builder(this)
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    // ------------------------------------------------------------------ mémoire

    /** « Retiens que… » : noté sur la montre, sans appel à l'API. Pris en compte dès la prochaine conversation. */
    private void remember(String question, String fact) {
        speaker.stop();
        memory.addFact(fact);
        String answer = "C'est noté : " + fact + ".";
        showExchange(question, answer);
        setStatus("");
        getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        if (prefs.getBoolean(PREF_TTS, true)) speaker.speak("C'est noté.");
    }

    private void applyHomeAssistant() {
        String[] c = home.connection();
        if (c == null) claude.setHomeAssistant(null, null);
        else claude.setHomeAssistant(c[0], c[1]);
    }

    private void toggleHomeAssistant() {
        if (!home.configured()) {
            new AlertDialog.Builder(this)
                    .setMessage("Home Assistant se configure depuis l'ordinateur : relance install.ps1 (étape Home Assistant).")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        home.setEnabled(!home.enabled());
        applyHomeAssistant();
        toast(home.enabled() ? "Home Assistant activé" : "Home Assistant désactivé");
    }

    /** Vérifie la mémoire importée hors du fil principal ; au plus une fois par heure sauf force. */
    private void syncMemory(boolean force) {
        if (!memory.hasSource()) return;
        worker.execute(() -> {
            boolean changed = memory.sync(force);
            String ctx = memory.context();
            handler.post(() -> {
                claude.setMemory(ctx);
                if (force) toast(changed ? "Mémoire importée : " + memory.imported().length() + " caractères"
                        : "Mémoire : " + memory.importStatus());
            });
        });
    }

    private void showMemory() {
        List<String> facts = memory.facts();
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (int i = 0; i < facts.size(); i++) {
            final int index = i;
            items.add("• " + facts.get(i));
            actions.add(() -> new AlertDialog.Builder(this)
                    .setMessage("Oublier : « " + facts.get(index) + " » ?")
                    .setPositiveButton("Oublier", (d, w) -> {
                        memory.removeFact(index);
                        toast("Oublié");
                    })
                    .setNegativeButton("Garder", null)
                    .show());
        }
        items.add("＋ Ajouter quelque chose à retenir");
        actions.add(() -> promptText("À retenir", "", "Retenir", t -> {
            if (!t.isEmpty()) {
                memory.addFact(t);
                toast("C'est noté");
            }
        }));
        items.add("🔄 Recharger la mémoire importée (" + memory.importStatus() + ")");
        actions.add(() -> {
            if (memory.hasSource()) syncMemory(true);
            else toast("À configurer depuis l'ordinateur (install.ps1)");
        });
        items.add("🩺 Diagnostic de la mémoire importée");
        actions.add(() -> new AlertDialog.Builder(this)
                .setMessage(memory.diagnostic())
                .setPositiveButton("Recharger", (d, w) -> {
                    if (memory.hasSource()) syncMemory(true);
                    else toast("À configurer depuis l'ordinateur (install.ps1)");
                })
                .setNegativeButton("Fermer", null)
                .show());
        items.add("👁 Voir la mémoire importée");
        actions.add(() -> {
            String imp = memory.imported();
            new AlertDialog.Builder(this)
                    .setMessage(imp.isEmpty() ? "Aucune mémoire importée." : imp)
                    .setPositiveButton("OK", null)
                    .show();
        });
        if (!facts.isEmpty()) {
            items.add("🗑 Tout oublier (mémoire de la montre)");
            actions.add(() -> new AlertDialog.Builder(this)
                    .setMessage("Effacer tout ce que tu as demandé de retenir ?")
                    .setPositiveButton("Effacer", (d, w) -> {
                        memory.clearFacts();
                        toast("Mémoire de la montre effacée");
                    })
                    .setNegativeButton("Annuler", null)
                    .show());
        }
        if (memory.hasSource()) {
            items.add("✖ Ne plus importer de mémoire");
            actions.add(() -> {
                memory.forget();
                toast("Mémoire importée retirée de la montre");
            });
        }
        new AlertDialog.Builder(this)
                .setTitle("Mémoire (nouvelles conversations)")
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void chooseModel() {
        String[] names = new String[ClaudeClient.MODELS.length];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = ClaudeClient.MODELS[i][1];
            if (ClaudeClient.MODELS[i][0].equals(model())) checked = i;
        }
        new AlertDialog.Builder(this)
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    prefs.edit().putString(PREF_MODEL, ClaudeClient.MODELS[which][0]).apply();
                    toast("Modèle : " + names[which]);
                    d.dismiss();
                })
                .show();
    }

    private void showPrompts() {
        List<String> p = prompts();
        List<String> items = new ArrayList<>(p);
        items.add("✏ Modifier la liste");
        new AlertDialog.Builder(this)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == p.size()) editPrompts();
                    else ask(p.get(which));
                })
                .show();
    }

    private void editPrompts() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setText(String.join("\n", prompts()));
        new AlertDialog.Builder(this)
                .setTitle("Une question par ligne")
                .setView(input)
                .setPositiveButton("OK", (d, w) ->
                        prefs.edit().putString(PREF_PROMPTS, input.getText().toString().trim()).apply())
                .setNeutralButton("Défaut", (d, w) -> prefs.edit().remove(PREF_PROMPTS).apply())
                .show();
    }

    // ------------------------------------------------------------------ outils

    private interface TextResult {
        void accept(String text);
    }

    /** Petite fenêtre de saisie (clavier de la montre). */
    private void promptText(String hint, String initial, String ok, TextResult result) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setHint(hint);
        input.setText(initial);
        AlertDialog d = new AlertDialog.Builder(this)
                .setView(input)
                .setPositiveButton(ok, (dd, w) -> result.accept(input.getText().toString().trim()))
                .setNegativeButton("Annuler", null)
                .create();
        input.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEND) {
                d.dismiss();
                result.accept(input.getText().toString().trim());
                return true;
            }
            return false;
        });
        d.show();
        input.requestFocus();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
