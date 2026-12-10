package net.kianouch.watchclaude;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.Base64;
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

import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * WatchClaude : Claude sur la Galaxy Watch Ultra 2 (version : voir app/build.gradle).
 *
 * Même principe que OttoClaude : claude.ai tourne dans un moteur Firefox (GeckoView) embarqué,
 * avec ton compte claude.ai. Par-dessus, une interface ronde faite pour la montre :
 * - gros bouton micro : dictée de la montre, la question part dans claude.ai ;
 * - la réponse s'affiche en gros et défile (doigt ou couronne), vibration à la fin ;
 * - menu ⋯ : nouvelle conversation, questions rapides, lecture à voix haute, taille du texte,
 *   vue complète de claude.ai (connexion, historique), mode vocal, mises à jour.
 */
public class MainActivity extends Activity {

    private static final String HOME_URL = "https://claude.ai/new";
    private static final String NATIVE_APP = "watchclaude";
    private static final String EXT_ID = "watchclaude@kianouch.net";
    private static final String EXT_URL = "resource://android/assets/ext/";
    private static final String PREFS = "watchclaude";
    private static final String PREF_LAST_URL = "last_url";
    private static final String PREF_TTS = "tts_enabled";
    private static final String PREF_SHORT = "short_answers";
    private static final String PREF_TEXT_SIZE = "text_size";
    private static final String PREF_PROMPTS = "quick_prompts";

    private static final String SHORT_SUFFIX = "\n\n(Réponds brièvement : je lis sur l'écran rond d'une montre.)";
    private static final String[] DEFAULT_PROMPTS = {
            "Quel temps fera-t-il aujourd'hui ?",
            "Quoi de neuf à la maison ? (Home Assistant)",
            "Résume mes derniers mails importants",
            "Rappelle-moi ce que j'ai à faire aujourd'hui"
    };
    private static final int[] TEXT_SIZES = {15, 18, 22};
    private static final String[] TEXT_SIZE_NAMES = {"normal", "grand", "très grand"};
    private static final long REPLY_TIMEOUT_MS = 90_000;

    private static final int REQ_SPEECH = 1;
    private static final int REQ_PERMS = 2;

    private static GeckoRuntime runtime;
    /** Écran en cours, pour l'avis de mise à jour en arrière-plan (voir Updater). */
    static volatile MainActivity current;

    private GeckoSession session;
    private GeckoView geckoView;
    private boolean pageLoaded;
    private String pendingUrl;
    private boolean canGoBack;
    private WebExtension.Port port;

    // État de la page claude.ai (envoyé par le script injecté).
    private boolean pageLogin;
    private boolean pageComposer;

    private SharedPreferences prefs;
    private Updater updater;
    private Speaker speaker;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Interface ronde
    private FrameLayout watchView;
    private ScrollView scroll;
    private TextView statusText, questionText, answerText;
    private ImageButton btnMic, btnKeyboard, btnMenu, btnBack;
    private boolean fullView;
    private boolean fullViewForLogin;
    private boolean waiting;
    private String lastQuestion;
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

        if (runtime == null) {
            GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    .remoteDebuggingEnabled(false)
                    .automaticFontSizeAdjustment(false)
                    .fontSizeFactor(1.15f)
                    // Écran OLED : thème sombre, toujours.
                    .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
                    .build();
            runtime = GeckoRuntime.create(getApplicationContext(), settings);
        }

        session = new GeckoSession();
        session.setNavigationDelegate(new Nav());
        session.setPermissionDelegate(new Perms());
        session.open(runtime);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        geckoView = new GeckoView(this);
        geckoView.setSession(session);
        root.addView(geckoView, matchParent());
        root.addView(makeWatchView(), matchParent());
        btnBack = roundButton(R.drawable.ic_back, R.drawable.btn_voice_bg, 40, "Retour à la montre",
                v -> showFullView(false));
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(dp(40), dp(40),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        backLp.bottomMargin = dp(6);
        root.addView(btnBack, backLp);
        setContentView(root);
        showFullView(false);

        speaker = new Speaker(this);
        current = this;

        pendingUrl = prefs.getString(PREF_LAST_URL, HOME_URL);
        setStatus("Chargement de claude.ai…");

        // On installe d'abord le petit module qui fait le pont avec claude.ai, puis on charge la page.
        runtime.getWebExtensionController()
                .ensureBuiltIn(EXT_URL, EXT_ID)
                .accept(ext -> {
                    session.getWebExtensionController().setMessageDelegate(ext, new Bridge(), NATIVE_APP);
                    loadPending();
                }, e -> {
                    setStatus("Module interne indisponible : " + e);
                    loadPending();
                });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
        }

        // Mise à jour intégrée depuis les releases GitHub (comme OttoClaude).
        updater = new Updater(this);
        Updater.schedule(this);
        if (getIntent().getBooleanExtra(Updater.EXTRA_OFFER, false)) updater.check(true);
        else updater.checkDaily(prefs);
    }

    void offerUpdateNow() {
        if (updater != null) updater.check(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(Updater.EXTRA_OFFER, false)) updater.check(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (updater != null) updater.checkDaily(prefs);
    }

    @Override
    public void onBackPressed() {
        // Bouton retour / balayage : vue complète -> montre ; montre -> on cache l'appli sans la fermer.
        if (fullView) {
            if (canGoBack && !fullViewForLogin) session.goBack();
            else showFullView(false);
            return;
        }
        speaker.stop();
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        handler.removeCallbacksAndMessages(null);
        speaker.shutdown();
        if (session != null) session.close();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ chargement

    private void loadPending() {
        if (pageLoaded || pendingUrl == null) return;
        pageLoaded = true;
        session.loadUri(pendingUrl);
        pendingUrl = null;
    }

    private void load(String url) {
        if (pageLoaded) session.loadUri(url);
        else pendingUrl = url;
    }

    private static String askUrl(String question) {
        return HOME_URL + "?q=" + Uri.encode(question);
    }

    // ------------------------------------------------------------------ interface ronde

    private View makeWatchView() {
        watchView = new FrameLayout(this);
        watchView.setBackgroundColor(Color.BLACK);
        watchView.setClickable(true);   // la page claude.ai en dessous ne reçoit rien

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
        answerText.setTextIsSelectable(false);
        col.addView(statusText);
        col.addView(questionText);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(6);
        col.addView(answerText, alp);
        scroll.addView(col);
        watchView.addView(scroll, matchParent());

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
        watchView.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(92),
                Gravity.BOTTOM));

        // Boutons : clavier, micro (gros), menu.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        btnKeyboard = roundButton(R.drawable.ic_keyboard, R.drawable.btn_small_bg, 44, "Écrire une question",
                v -> typeQuestion());
        btnMic = roundButton(R.drawable.ic_mic, R.drawable.btn_voice_bg, 64, "Poser une question à voix haute",
                v -> onMicPressed());
        btnMenu = roundButton(R.drawable.ic_more, R.drawable.btn_small_bg, 44, "Menu", v -> showMenu());
        bar.addView(btnKeyboard, sized(44, 0, 8));
        bar.addView(btnMic, sized(64, 0, 0));
        bar.addView(btnMenu, sized(44, 8, 0));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = dp(10);
        watchView.addView(bar, blp);

        showExchange(null, "Touche le micro et pose ta question.");
        return watchView;
    }

    private TextView text(int sp, int color, boolean center) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (center) t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setVisibility(View.GONE);
        return t;
    }

    private ImageButton roundButton(int icon, int bg, int sizeDp, String description, View.OnClickListener click) {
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

    /** Vue complète de claude.ai (connexion, historique) ou interface de la montre. */
    private void showFullView(boolean full) {
        fullView = full;
        if (!full) fullViewForLogin = false;
        watchView.setVisibility(full ? View.GONE : View.VISIBLE);
        btnBack.setVisibility(full ? View.VISIBLE : View.GONE);
        if (full) geckoView.requestFocus();
        else scroll.requestFocus();
    }

    private void setWaiting(boolean on) {
        waiting = on;
        handler.removeCallbacks(replyTimeout);
        if (on) {
            // L'écran reste allumé le temps que Claude réponde.
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            handler.postDelayed(replyTimeout, REPLY_TIMEOUT_MS);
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

    // ------------------------------------------------------------------ poser une question

    private void onMicPressed() {
        if (speaker.isSpeaking()) {
            speaker.stop();
            return;
        }
        if (waiting) {
            send(new JSONObjectBuilder().put("type", "stop").build());
            setWaiting(false);
            setStatus("Réponse interrompue");
            return;
        }
        dictate();
    }

    /** Dictée de la montre (reconnaissance vocale de Samsung ou Google). */
    private void dictate() {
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
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_SPEECH || result != RESULT_OK || data == null) return;
        ArrayList<String> heard = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (heard != null && !heard.isEmpty() && !heard.get(0).trim().isEmpty()) ask(heard.get(0).trim());
    }

    /** Clavier de la montre (qui propose aussi sa propre dictée). */
    private void typeQuestion() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setHint("Ta question");
        AlertDialog d = new AlertDialog.Builder(this)
                .setView(input)
                .setPositiveButton("Envoyer", (dd, w) -> {
                    String q = input.getText().toString().trim();
                    if (!q.isEmpty()) ask(q);
                })
                .setNegativeButton("Annuler", null)
                .create();
        input.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                String q = input.getText().toString().trim();
                d.dismiss();
                if (!q.isEmpty()) ask(q);
                return true;
            }
            return false;
        });
        d.show();
        input.requestFocus();
    }

    private void ask(String question) {
        speaker.stop();
        lastQuestion = question;
        String full = prefs.getBoolean(PREF_SHORT, true) ? question + SHORT_SUFFIX : question;
        showExchange(question, "");
        scroll.scrollTo(0, 0);
        setWaiting(true);
        if (pageLogin) {
            setStatus("Connecte-toi d'abord à claude.ai");
            setWaiting(false);
            fullViewForLogin = true;
            showFullView(true);
            return;
        }
        setStatus("Envoi…");
        if (port != null && pageComposer) {
            send(new JSONObjectBuilder().put("type", "ask").put("text", full).build());
        } else {
            // Page pas encore prête : nouvelle conversation avec la question dans l'adresse.
            load(askUrl(full));
        }
    }

    private void newConversation() {
        speaker.stop();
        setWaiting(false);
        lastQuestion = null;
        showExchange(null, "Nouvelle conversation. Touche le micro.");
        setStatus("");
        load(HOME_URL);
    }

    private void send(JSONObject msg) {
        if (port != null) port.postMessage(msg);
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
        boolean tts = prefs.getBoolean(PREF_TTS, false);
        boolean shortA = prefs.getBoolean(PREF_SHORT, true);
        int size = prefs.getInt(PREF_TEXT_SIZE, 1);
        String[] items = {
                "＋ Nouvelle conversation",
                "⚡ Questions rapides",
                "🔊 Lecture à voix haute : " + (tts ? "oui" : "non"),
                "✂ Réponses courtes : " + (shortA ? "oui" : "non"),
                "🔠 Texte : " + TEXT_SIZE_NAMES[size],
                "🌐 Voir claude.ai (connexion, historique)",
                "🎙 Mode vocal de claude.ai (essai)",
                "⬇ Mises à jour (version " + Updater.installedVersion(this) + ")"
        };
        new AlertDialog.Builder(this)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: newConversation(); break;
                        case 1: showPrompts(); break;
                        case 2:
                            prefs.edit().putBoolean(PREF_TTS, !tts).apply();
                            if (tts) speaker.stop();
                            toast(!tts ? "Réponses lues à voix haute" : "Lecture coupée");
                            break;
                        case 3:
                            prefs.edit().putBoolean(PREF_SHORT, !shortA).apply();
                            toast(!shortA ? "Claude répondra brièvement" : "Réponses complètes");
                            break;
                        case 4:
                            int next = (size + 1) % TEXT_SIZES.length;
                            prefs.edit().putInt(PREF_TEXT_SIZE, next).apply();
                            answerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZES[next]);
                            break;
                        case 5: showFullView(true); break;
                        case 6: startVoiceMode(); break;
                        case 7: updater.check(true); break;
                        default: break;
                    }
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

    /** Mode vocal de claude.ai : on affiche la page et on clique sur son bouton. */
    private void startVoiceMode() {
        if (port == null) {
            toast("claude.ai n'est pas encore chargé");
            return;
        }
        showFullView(true);
        send(new JSONObjectBuilder().put("type", "voice").build());
    }

    // ------------------------------------------------------------------ pont avec claude.ai

    private class Bridge implements WebExtension.MessageDelegate {
        @Override
        public void onConnect(WebExtension.Port p) {
            port = p;
            p.setDelegate(new WebExtension.PortDelegate() {
                @Override
                public void onPortMessage(Object message, WebExtension.Port from) {
                    if (message instanceof JSONObject) handleBridgeMessage((JSONObject) message);
                }

                @Override
                public void onDisconnect(WebExtension.Port from) {
                    if (port == from) port = null;
                }
            });
        }
    }

    private void handleBridgeMessage(JSONObject msg) {
        switch (msg.optString("type")) {
            case "state":
                onPageState(msg.optString("href"), msg.optBoolean("login"), msg.optBoolean("composer"));
                break;
            case "sent":
                if (msg.optBoolean("ok")) {
                    setStatus("Claude réfléchit…");
                } else if (waiting && lastQuestion != null) {
                    // Le champ de saisie n'a pas répondu : on repasse par une nouvelle conversation.
                    String full = prefs.getBoolean(PREF_SHORT, true) ? lastQuestion + SHORT_SUFFIX : lastQuestion;
                    load(askUrl(full));
                }
                break;
            case "reply": {
                boolean streaming = msg.optBoolean("streaming");
                showExchange(lastQuestion, msg.optString("text"));
                if (streaming) {
                    setStatus("Claude écrit…");
                    handler.removeCallbacks(replyTimeout);
                    handler.postDelayed(replyTimeout, REPLY_TIMEOUT_MS);
                } else {
                    setStatus("");
                    setWaiting(false);
                    // Petite vibration : la réponse est là.
                    getWindow().getDecorView().performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                    if (prefs.getBoolean(PREF_TTS, false)) speaker.speak(msg.optString("text"));
                }
                break;
            }
            case "last":
                // Conversation rouverte : on affiche son dernier échange (sauf si une question est en cours).
                if (!waiting) {
                    String q = cleanQuestion(msg.optString("question"));
                    String a = msg.optString("answer");
                    if (!a.isEmpty() || !q.isEmpty()) {
                        lastQuestion = q;
                        showExchange(q, a);
                    }
                    if (!pageLogin) setStatus("");
                }
                break;
            case "voice":
                if (!msg.optBoolean("found")) toast("Bouton du mode vocal introuvable sur cette page");
                break;
            default:
                break;
        }
    }

    /** On n'affiche pas la consigne « réponds brièvement » ajoutée à la question. */
    private static String cleanQuestion(String q) {
        String marker = SHORT_SUFFIX.trim();
        int i = q.indexOf(marker);
        return (i >= 0 ? q.substring(0, i) : q).trim();
    }

    private void onPageState(String href, boolean login, boolean composer) {
        pageLogin = login;
        pageComposer = composer;
        Uri u = Uri.parse(href);
        String path = u.getPath() == null ? "" : u.getPath();
        if ("https".equals(u.getScheme()) && isInternal(u) && path.startsWith("/chat/")) {
            prefs.edit().putString(PREF_LAST_URL, u.toString()).apply();
        }
        if (login) {
            // Première fois : il faut se connecter sur la page elle-même.
            setStatus("Connecte-toi à claude.ai");
            if (!fullView) {
                fullViewForLogin = true;
                showFullView(true);
                toast("Connexion : « Continuer avec l'e-mail », puis le code reçu");
            }
        } else if (composer) {
            if (fullViewForLogin) {
                showFullView(false);
                toast("Connecté !");
            }
            if (!waiting && statusText.getText().toString().startsWith("C")) setStatus("");
        }
    }

    // ------------------------------------------------------------------ navigation

    private static boolean isInternal(Uri uri) {
        String host = uri.getHost();
        if (host == null) return false;
        host = host.toLowerCase();
        return host.equals("claude.ai") || host.endsWith(".claude.ai");
    }

    private static boolean isClaudeOrigin(String url) {
        Uri u = Uri.parse(url);
        return "https".equals(u.getScheme()) && isInternal(u);
    }

    private void openExternally(Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            toast("Lien impossible à ouvrir sur la montre");
        }
    }

    private class Nav implements GeckoSession.NavigationDelegate {
        @Override
        public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest request) {
            Uri uri = Uri.parse(request.uri);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            if (scheme.equals("about") || scheme.equals("data") || scheme.equals("blob")) {
                return GeckoResult.allow();
            }
            if (isInternal(uri)) {
                if (!scheme.equals("https")) return GeckoResult.deny(); // jamais en clair
                if (request.target == TARGET_WINDOW_NEW) {
                    s.loadUri(request.uri);
                    return GeckoResult.deny();
                }
                return GeckoResult.allow();
            }
            // Seul claude.ai s'ouvre dans l'appli.
            openExternally(uri);
            return GeckoResult.deny();
        }

        @Override
        public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String uri) {
            Uri u = Uri.parse(uri);
            if (isInternal(u) && "https".equals(u.getScheme())) s.loadUri(uri);
            else openExternally(u);
            return null;
        }

        @Override
        public GeckoResult<String> onLoadError(GeckoSession s, String uri, WebRequestError error) {
            // Pas de réseau : message sur la montre et nouvel essai toutes les 5 s
            // (la question éventuelle est dans l'adresse, elle partira au retour du réseau).
            String target = (uri != null && isClaudeOrigin(uri)) ? uri : HOME_URL;
            setStatus("Pas de réseau… nouvel essai dans 5 s");
            handler.postDelayed(() -> {
                if (!isFinishing()) session.loadUri(target);
            }, 5000);
            String html = "<!doctype html><meta name='viewport' content='width=device-width'>"
                    + "<body style='background:#000;color:#a39e94;font:16px sans-serif;text-align:center;"
                    + "padding-top:40%'>Pas de réseau…</body>";
            return GeckoResult.fromValue("data:text/html;charset=utf-8;base64,"
                    + Base64.encodeToString(html.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        }

        @Override
        public void onCanGoBack(GeckoSession s, boolean value) {
            canGoBack = value;
        }
    }

    // ------------------------------------------------------------------ autorisations

    private GeckoSession.PermissionDelegate.Callback pendingAndroidPerms;

    private class Perms implements GeckoSession.PermissionDelegate {
        @Override
        public void onAndroidPermissionsRequest(GeckoSession s, String[] permissions, Callback callback) {
            if (permissions == null || permissions.length == 0) {
                callback.grant();
                return;
            }
            boolean all = true;
            for (String p : permissions) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) all = false;
            }
            if (all) {
                callback.grant();
                return;
            }
            pendingAndroidPerms = callback;
            requestPermissions(permissions, REQ_PERMS);
        }

        @Override
        public void onMediaPermissionRequest(GeckoSession s, String uri, MediaSource[] video,
                                             MediaSource[] audio, MediaCallback callback) {
            // Micro seulement (mode vocal), et seulement pour claude.ai en HTTPS. Jamais la caméra.
            if (!isClaudeOrigin(uri) || audio == null || audio.length == 0
                    || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                callback.reject();
                return;
            }
            MediaSource mic = audio[0];
            for (MediaSource m : audio) {
                if (m.source == MediaSource.SOURCE_MICROPHONE) {
                    mic = m;
                    break;
                }
            }
            callback.grant((MediaSource) null, mic);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_PERMS || pendingAndroidPerms == null) return;
        boolean ok = results.length > 0;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) pendingAndroidPerms.grant();
        else pendingAndroidPerms.reject();
        pendingAndroidPerms = null;
    }

    // ------------------------------------------------------------------ outils

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** JSONObject sans try/catch partout. */
    private static final class JSONObjectBuilder {
        private final JSONObject o = new JSONObject();

        JSONObjectBuilder put(String k, Object v) {
            try {
                o.put(k, v);
            } catch (JSONException ignored) {
            }
            return this;
        }

        JSONObject build() {
            return o;
        }
    }
}
