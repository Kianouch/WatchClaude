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
import android.net.Uri;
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
 *   haute, écoute à l'ouverture, taille du texte, clé API, mises à jour.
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
    private static final String PREF_BACKEND = "backend";          // "web" (claude.ai) ou "api"
    private static final String PREF_WIFI_ASK = "wifi_ask_for_update";
    private static final String SHORT_SUFFIX = "\n\n(Réponds brièvement : je lis sur l'écran rond d'une montre.)";
    private static final long REPLY_TIMEOUT_MS = 90_000;
    private static final long BACKGROUND_CLOSE_MS = 30_000;
    static final String EXTRA_LOGIN_EMAIL = "login_email";
    static final String EXTRA_LOGIN_CODE = "login_code";
    static final String EXTRA_LOGIN_URL = "login_url";
    static final String EXTRA_LOGIN_COOKIE = "login_cookie";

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

    // Mode claude.ai : la page tourne sous l'interface ronde.
    private WebBackend web;
    private FrameLayout webContainer;
    private View watchView;
    private ImageButton btnBack, btnPageKeyboard;
    private boolean fullView, fullViewForLogin;
    private String lastQuestion;
    private boolean foreground;
    /** Appli en arrière-plan depuis un moment : on ferme claude.ai pour rendre la mémoire à la montre. */
    private final Runnable closeWebLater = () -> {
        // Jamais pendant une connexion en cours : la page du code serait perdue.
        if (!foreground && !waiting && !fullViewForLogin && web.isStarted()) stopWeb();
    };
    private final Runnable startWebLater = () -> {
        if (foreground && webMode()) startWeb();
    };
    private final Runnable replyTimeout = () -> {
        if (!waiting) return;
        setWaiting(false);
        setStatus("Pas de réponse pour l'instant. Menu ⋯ > Voir claude.ai");
    };

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        keys = new ApiKeyStore(prefs);
        setContentView(makeRoot());
        web = new WebBackend(this, prefs, new WebHost());
        speaker = new Speaker(this);
        voice = new VoiceInput(this, new VoiceCallbacks());
        current = this;

        String q = prefs.getString(PREF_LAST_Q, null);
        String a = prefs.getString(PREF_LAST_A, null);
        if (a != null && !claude.isEmpty()) showExchange(q, a);
        else showExchange(null, "Touche le micro et pose ta question.");
        if (!webMode() && !keys.has()) setStatus("Ajoute ta clé API : menu ⋯ > Clé API");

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
            // (Sauf ouverture depuis l'ordinateur : clé API, e-mail ou code de connexion.)
            Intent in = getIntent();
            boolean fromComputer = in != null && (in.hasExtra(EXTRA_API_KEY)
                    || in.hasExtra(EXTRA_LOGIN_EMAIL) || in.hasExtra(EXTRA_LOGIN_CODE) || in.hasExtra(EXTRA_LOGIN_URL)
                    || in.hasExtra(EXTRA_LOGIN_COOKIE));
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
        String key = intent.getStringExtra(EXTRA_API_KEY);
        if (key != null && !key.trim().isEmpty()) {
            intent.removeExtra(EXTRA_API_KEY);
            saveKey(key);
            return;
        }
        // Connexion depuis l'ordinateur (install.ps1) : adb shell am start ... --es login_email / --es login_code
        String link = intent.getStringExtra(EXTRA_LOGIN_URL);
        if (link != null && !link.trim().isEmpty()) {
            intent.removeExtra(EXTRA_LOGIN_URL);
            if (!webMode()) prefs.edit().putString(PREF_BACKEND, "web").apply();
            startWeb();
            fullViewForLogin = true;
            showFullView(true);
            if (web.openClaudeLink(link.trim())) setStatus("Ouverture du lien de connexion…");
            else toast("Ce lien ne mène pas à claude.ai");
            return;
        }
        String cookie = intent.getStringExtra(EXTRA_LOGIN_COOKIE);
        if (cookie != null && !cookie.trim().isEmpty()) {
            intent.removeExtra(EXTRA_LOGIN_COOKIE);
            if (!webMode()) prefs.edit().putString(PREF_BACKEND, "web").apply();
            startWeb();
            fullViewForLogin = true;
            showFullView(true);
            web.setSessionCookie(cookie.trim());
            setStatus("Connexion avec le cookie…");
            return;
        }
        String email = intent.getStringExtra(EXTRA_LOGIN_EMAIL);
        String code = intent.getStringExtra(EXTRA_LOGIN_CODE);
        if ((email != null && !email.trim().isEmpty()) || (code != null && !code.trim().isEmpty())) {
            intent.removeExtra(EXTRA_LOGIN_EMAIL);
            intent.removeExtra(EXTRA_LOGIN_CODE);
            if (!webMode()) prefs.edit().putString(PREF_BACKEND, "web").apply();
            startWeb();
            fullViewForLogin = true;
            showFullView(true);
            boolean isCode = code != null && !code.trim().isEmpty();
            web.loginFill(isCode ? "code" : "email", isCode ? code.trim() : email.trim());
            setStatus(isCode ? "Envoi du code…" : "Envoi de l'e-mail…");
            return;
        }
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
        foreground = true;
        handler.removeCallbacks(closeWebLater);
        // L'interface ronde s'affiche d'abord ; claude.ai démarre juste après, sans la bloquer.
        if (webMode() && !web.isStarted()) handler.postDelayed(startWebLater, 300);
        updateWebActivity();
    }

    @Override
    protected void onStop() {
        foreground = false;
        handler.removeCallbacks(startWebLater);
        updateWebActivity();
        handler.removeCallbacks(closeWebLater);
        handler.postDelayed(closeWebLater, BACKGROUND_CLOSE_MS);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updater != null) updater.checkDaily(prefs);
    }

    @Override
    public void onBackPressed() {
        // Vue complète de claude.ai -> retour à la montre ; sinon on met l'appli de côté (la conversation reste).
        if (fullView) {
            if (web.canGoBack() && !fullViewForLogin) web.goBack();
            else showFullView(false);
            return;
        }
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
        web.close();
        handler.removeCallbacksAndMessages(null);
        speaker.shutdown();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ interface ronde

    /** Page claude.ai (cachée) + interface ronde + bouton de retour de la vue complète. */
    private View makeRoot() {
        FrameLayout all = new FrameLayout(this);
        all.setBackgroundColor(Color.BLACK);
        webContainer = new FrameLayout(this);
        all.addView(webContainer, matchParent());
        watchView = makeWatchView();
        all.addView(watchView, matchParent());
        btnBack = roundButton(R.drawable.ic_back, R.drawable.btn_voice_bg, "Retour à la montre",
                v -> showFullView(false));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(6);
        all.addView(btnBack, lp);
        btnBack.setVisibility(View.GONE);
        // Clavier de l'appli pour écrire dans la page (e-mail, code), si celui de la page ne s'ouvre pas.
        btnPageKeyboard = roundButton(R.drawable.ic_keyboard, R.drawable.btn_small_bg, "Écrire dans la page",
                v -> typeIntoPage());
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(dp(40), dp(40),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        klp.bottomMargin = dp(6);
        klp.leftMargin = -dp(96);
        all.addView(btnPageKeyboard, klp);
        btnPageKeyboard.setVisibility(View.GONE);
        return all;
    }

    /**
     * La page claude.ai ne travaille que quand on en a besoin : vue complète, réponse en cours ou
     * premier chargement. Le reste du temps elle est cachée (aucun rendu) et mise en veille par le moteur.
     */
    private void updateWebActivity() {
        if (web == null || !web.isStarted()) return;
        boolean need = foreground && (fullView || waiting || !web.isReady());
        web.setActive(need);
        // Pendant une réponse la page reste rendue (sous l'écran rond) : certaines animations de texte
        // de claude.ai n'avancent que si la page s'affiche.
        webContainer.setVisibility(fullView || (waiting && foreground) ? View.VISIBLE : View.INVISIBLE);
    }

    private boolean webMode() {
        return "web".equals(prefs.getString(PREF_BACKEND, "web"));
    }

    /** Mode claude.ai : pas de clé nécessaire. Mode API : il faut la clé. */
    private boolean canAsk() {
        return webMode() || keys.has();
    }

    private void startWeb() {
        if (!web.isStarted()) {
            handler.removeCallbacks(startWebLater);
            webContainer.setVisibility(View.INVISIBLE);
            webContainer.addView(web.start(), matchParent());
            if (!waiting) setStatus("Chargement de claude.ai…");
            updateWebActivity();
        }
    }

    private void stopWeb() {
        showFullView(false);
        webContainer.removeAllViews();
        web.close();
        web = new WebBackend(this, prefs, new WebHost());
    }

    /** Vue complète de claude.ai (connexion, historique) ou interface de la montre. */
    private void showFullView(boolean full) {
        fullView = full && web.isStarted();
        if (!fullView) fullViewForLogin = false;
        watchView.setVisibility(fullView ? View.GONE : View.VISIBLE);
        btnBack.setVisibility(fullView ? View.VISIBLE : View.GONE);
        btnPageKeyboard.setVisibility(fullView ? View.VISIBLE : View.GONE);
        updateWebActivity();
        if (fullView) web.focusPage();
        else scroll.requestFocus();
    }

    private void askWeb(String question) {
        speaker.stop();
        startWeb();
        ++askId;
        lastQuestion = question;
        showExchange(question, "");
        scroll.scrollTo(0, 0);
        if (web.isLogin()) {
            setStatus("Connecte-toi d'abord à claude.ai");
            fullViewForLogin = true;
            showFullView(true);
            return;
        }
        setStatus("Claude réfléchit…");
        setWaiting(true);
        handler.removeCallbacks(replyTimeout);
        handler.postDelayed(replyTimeout, REPLY_TIMEOUT_MS);
        web.ask(question + SHORT_SUFFIX);
    }

    /** Saisie native (e-mail, code) envoyée dans le champ de la page, puis validée. */
    private void typeIntoPage() {
        promptText(web.isLogin() ? "E-mail ou code reçu" : "Texte à écrire dans la page", "", "Valider", t -> {
            if (t.isEmpty()) return;
            web.typeIntoPage(t, true);
            web.focusPage();
        });
    }

    /** On n'affiche pas la consigne « réponds brièvement » ajoutée à la question. */
    private static String cleanQuestion(String q) {
        int i = q.indexOf(SHORT_SUFFIX.trim());
        return (i >= 0 ? q.substring(0, i) : q).trim();
    }

    private class WebHost implements WebBackend.Host {
        @Override
        public void onPageState(boolean login, boolean ready) {
            updateWebActivity();
            if (login) {
                setStatus("Connecte-toi à claude.ai (une seule fois)");
                if (!fullView) {
                    fullViewForLogin = true;
                    showFullView(true);
                    toast("Connexion : « Continuer avec l'e-mail », puis le code reçu");
                }
            } else if (ready) {
                if (fullViewForLogin) {
                    showFullView(false);
                    toast("Connecté !");
                }
                CharSequence st = statusText.getText();
                if (!waiting && (st.toString().startsWith("Chargement") || st.toString().startsWith("Connecte")
                        || st.toString().startsWith("Pas de réseau"))) setStatus("");
            }
        }

        @Override
        public void onLoginFilled(String kind, boolean ok) {
            if (!ok) toast("Champ de connexion introuvable : utilise le bouton ⌨");
            else if ("code".equals(kind)) toast("Code envoyé");
            else toast("E-mail envoyé : le code arrive dans ta boîte mail");
        }

        @Override
        public void onLoginStatus(String kind, String stage, String detail) {
            switch (stage) {
                case "code_screen": setStatus("Code envoyé par mail"); break;
                case "captcha": setStatus("Vérification anti-robot sur la page"); break;
                case "error": setStatus(detail); break;
                case "set": setStatus("Cookie posé, chargement…"); break;
                default: break;
            }
        }

        @Override
        public void onSendFailed() {
            // Le champ de saisie n'a pas répondu : on repasse par une nouvelle conversation.
            if (waiting && lastQuestion != null) web.askInNewConversation(lastQuestion + SHORT_SUFFIX);
        }

        @Override
        public void onReply(String text, boolean streaming) {
            if (!waiting) return;
            if (streaming) {
                setStatus("");
                answerText.setText(text);
                answerText.setVisibility(View.VISIBLE);
                handler.removeCallbacks(replyTimeout);
                handler.postDelayed(replyTimeout, REPLY_TIMEOUT_MS);
            } else {
                showResult(lastQuestion, text, null);
            }
        }

        @Override
        public void onLast(String question, String answer) {
            if (waiting) return;
            String q = cleanQuestion(question);
            if (!answer.isEmpty() || !q.isEmpty()) {
                lastQuestion = q;
                showExchange(q, answer);
            }
        }

        @Override
        public void onOffline() {
            setStatus("Pas de réseau… nouvel essai dans 5 s");
        }

        @Override
        public void openExternally(Uri uri) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException e) {
                toast("Lien impossible à ouvrir sur la montre");
            }
        }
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
                .setMessage("La mise à jour pèse une centaine de Mo. Activer le Wi-Fi d'abord ?")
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
        root.setClickable(true);   // la page claude.ai en dessous ne reçoit rien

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
        updateWebActivity();
        // Réponse arrivée alors que l'appli est en arrière-plan : on libère claude.ai peu après.
        if (!on && !foreground) {
            handler.removeCallbacks(closeWebLater);
            handler.postDelayed(closeWebLater, BACKGROUND_CLOSE_MS);
        }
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
            if (webMode()) web.stop();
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
        if (webMode()) {
            askWeb(question);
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
        handler.removeCallbacks(replyTimeout);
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
        if (webMode()) web.newConversation();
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
        boolean webMode = webMode();
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add("＋ Nouvelle conversation");
        actions.add(this::newConversation);
        items.add("⚡ Questions rapides");
        actions.add(this::showPrompts);
        items.add("🔀 Mode : " + (webMode ? "claude.ai (ton compte)" : "API"));
        actions.add(this::chooseBackend);
        if (webMode) {
            items.add("🌐 Voir claude.ai (connexion, historique)");
            actions.add(() -> showFullView(true));
        } else {
            items.add("🧠 Modèle : " + modelName(model()));
            actions.add(this::chooseModel);
            items.add("🔑 Clé API : " + keys.hint());
            actions.add(this::editApiKey);
        }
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

    /** claude.ai (ton compte : mémoire, historique, connecteurs) ou API (clé, modèle au choix). */
    private void chooseBackend() {
        String[] names = {"claude.ai (ton compte)", "API (clé API)"};
        new AlertDialog.Builder(this)
                .setSingleChoiceItems(names, webMode() ? 0 : 1, (d, which) -> {
                    d.dismiss();
                    boolean toWeb = which == 0;
                    if (toWeb == webMode()) return;
                    newConversation();
                    prefs.edit().putString(PREF_BACKEND, toWeb ? "web" : "api").apply();
                    if (toWeb) {
                        startWeb();
                    } else {
                        stopWeb();
                        if (!keys.has()) setStatus("Ajoute ta clé API : menu ⋯ > Clé API");
                    }
                    toast(toWeb ? "Mode claude.ai" : "Mode API");
                })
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
