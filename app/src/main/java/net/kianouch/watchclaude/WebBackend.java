package net.kianouch.watchclaude;

import android.app.Activity;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebRequestError;

import java.nio.charset.StandardCharsets;

/**
 * Mode « claude.ai » : ton compte claude.ai (mémoire, historique, projets, connecteurs) dans le moteur
 * Firefox embarqué (GeckoView), comme OttoClaude. La page reste cachée sous l'interface ronde ;
 * un petit module interne (extension limitée à claude.ai) tape la question et renvoie la réponse.
 */
final class WebBackend {

    interface Host {
        void onPageState(boolean login, boolean ready);

        void onSendFailed();

        void onReply(String text, boolean streaming);

        void onLast(String question, String answer);

        void onOffline();

        void openExternally(Uri uri);

        /** E-mail ou code de connexion placé dans la page (ou champ introuvable). */
        void onLoginFilled(String kind, boolean ok);

        /** Étape de la connexion (reçu, rempli, envoyé, écran du code, erreur, captcha…). */
        void onLoginStatus(String kind, String stage, String detail);
    }

    /** Journal lu par install.ps1 (adb logcat -s WatchClaude). Jamais le code ni le cookie dedans. */
    static final String TAG = "WatchClaude";

    static final String HOME_URL = "https://claude.ai/new";
    private static final String NATIVE_APP = "watchclaude";
    private static final String EXT_ID = "watchclaude@kianouch.net";
    private static final String EXT_URL = "resource://android/assets/ext/";
    private static final String PREF_LAST_URL = "last_url";

    private static GeckoRuntime runtime;

    private final Activity activity;
    private final SharedPreferences prefs;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private GeckoSession session;
    private GeckoView view;
    private WebExtension.Port port;
    private boolean pageLoaded;
    private String pendingUrl;
    private boolean canGoBack;
    private boolean login;
    private boolean ready;
    private boolean active = true;
    private JSONObject pendingLogin;   // e-mail / code reçu avant que la page soit prête

    WebBackend(Activity activity, SharedPreferences prefs, Host host) {
        this.activity = activity;
        this.prefs = prefs;
        this.host = host;
    }

    /** Démarre le moteur et charge la dernière conversation (une seule fois). */
    GeckoView start() {
        if (view != null) return view;
        if (runtime == null) {
            runtime = GeckoRuntime.create(activity.getApplicationContext(), new GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    .remoteDebuggingEnabled(false)
                    .automaticFontSizeAdjustment(false)
                    .fontSizeFactor(1.15f)
                    .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)   // écran OLED
                    // Allègement pour la montre : pas de polices téléchargées, pas de zoom automatique,
                    // pas d'anticrénelage GPU, pas de journal de console.
                    .webFontsEnabled(false)
                    .inputAutoZoomEnabled(false)
                    .doubleTapZoomingEnabled(false)
                    .glMsaaLevel(0)
                    .consoleOutput(false)
                    .loginAutofillEnabled(false)
                    // Moins de processus : la montre a peu de mémoire.
                    .fissionEnabled(false)
                    .extensionsProcessEnabled(false)
                    .lowMemoryDetection(true)
                    // Pas de listes Safe Browsing / anti-pistage à télécharger : le blocage est fait par le module interne.
                    .contentBlocking(new ContentBlocking.Settings.Builder()
                            .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
                            .antiTracking(ContentBlocking.AntiTracking.NONE)
                            .build())
                    .build());
        }
        // Un seul onglet, en mode mobile, médias suspendus dès que la page n'est plus active.
        session = new GeckoSession(new GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .suspendMediaWhenInactive(true)
                .build());
        session.setNavigationDelegate(new Nav());
        session.open(runtime);
        view = new GeckoView(activity);
        view.setSession(session);
        // Le clavier de la montre ne s'ouvre que si la page peut prendre le focus.
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        pendingUrl = prefs.getString(PREF_LAST_URL, HOME_URL);
        runtime.getWebExtensionController()
                .ensureBuiltIn(EXT_URL, EXT_ID)
                .accept(ext -> {
                    session.getWebExtensionController().setMessageDelegate(ext, new Bridge(), NATIVE_APP);
                    loadPending();
                }, e -> loadPending());
        return view;
    }

    /**
     * Page active (rendu, minuteries à pleine vitesse) seulement quand on en a besoin :
     * vue complète, réponse en cours ou premier chargement. Sinon Gecko la met en veille.
     */
    void setActive(boolean on) {
        if (session != null && on != active) {
            active = on;
            session.setActive(on);
        }
    }

    boolean isReady() {
        return ready;
    }

    boolean isStarted() {
        return view != null;
    }

    boolean isLogin() {
        return login;
    }

    boolean canGoBack() {
        return canGoBack;
    }

    void goBack() {
        if (session != null) session.goBack();
    }

    void close() {
        handler.removeCallbacksAndMessages(null);
        if (session != null) session.close();
        session = null;
        view = null;
        port = null;
    }

    /** Pose la question dans la conversation en cours, sinon dans une nouvelle. */
    void ask(String text) {
        if (port != null && ready && !login) {
            send(json("type", "ask", "text", text));
        } else {
            load(HOME_URL + "?q=" + Uri.encode(text));
        }
    }

    /** Secours : nouvelle conversation avec la question dans l'adresse. */
    void askInNewConversation(String text) {
        load(HOME_URL + "?q=" + Uri.encode(text));
    }

    /** Écrit un texte dans le champ de la page (e-mail, code de connexion…), et valide si demandé. */
    void typeIntoPage(String text, boolean submit) {
        JSONObject o = json("type", "type", "text", text);
        try {
            o.put("submit", submit);
        } catch (JSONException ignored) {
        }
        send(o);
    }

    /** Connexion depuis l'ordinateur : place l'e-mail (kind "email") ou le code (kind "code") et valide. */
    void loginFill(String kind, String text) {
        sendOrQueue(json("type", "login", "kind", kind, "text", text), kind);
    }

    /** Connexion par le cookie « sessionKey » copié depuis le navigateur de l'ordinateur. */
    void setSessionCookie(String value) {
        sendOrQueue(json("type", "cookie", "value", value), "cookie");
    }

    private void sendOrQueue(JSONObject o, String kind) {
        if (port != null) {
            send(o);
            Log.i(TAG, "login " + kind + " sent_to_page");
        } else {
            pendingLogin = o;
            Log.i(TAG, "login " + kind + " queued (page not loaded yet)");
        }
    }

    /** Lien de connexion (reçu par mail) ouvert dans la page, s'il mène bien à claude.ai. */
    boolean openClaudeLink(String url) {
        if (url == null || !isClaudeOrigin(url)) return false;
        load(url);
        return true;
    }

    void focusPage() {
        if (view != null) view.requestFocus();
    }

    void stop() {
        send(json("type", "stop"));
    }

    void newConversation() {
        load(HOME_URL);
    }

    private void load(String url) {
        if (session == null) return;
        if (pageLoaded) session.loadUri(url);
        else pendingUrl = url;
    }

    private void loadPending() {
        if (pageLoaded || pendingUrl == null || session == null) return;
        pageLoaded = true;
        session.loadUri(pendingUrl);
        pendingUrl = null;
    }

    private void send(JSONObject msg) {
        if (port != null) port.postMessage(msg);
    }

    private static JSONObject json(String... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
        } catch (JSONException ignored) {
        }
        return o;
    }

    // ------------------------------------------------------------------ pont avec claude.ai

    private class Bridge implements WebExtension.MessageDelegate {
        @Override
        public void onConnect(WebExtension.Port p) {
            port = p;
            if (pendingLogin != null) {
                p.postMessage(pendingLogin);
                pendingLogin = null;
            }
            p.setDelegate(new WebExtension.PortDelegate() {
                @Override
                public void onPortMessage(Object message, WebExtension.Port from) {
                    if (message instanceof JSONObject) handle((JSONObject) message);
                }

                @Override
                public void onDisconnect(WebExtension.Port from) {
                    if (port == from) port = null;
                }
            });
        }
    }

    private void handle(JSONObject msg) {
        switch (msg.optString("type")) {
            case "state": {
                boolean newLogin = msg.optBoolean("login"), newReady = msg.optBoolean("composer");
                if (newLogin != login || newReady != ready) {
                    Log.i(TAG, "page login=" + newLogin + " ready=" + newReady);
                }
                login = newLogin;
                ready = newReady;
                Uri u = Uri.parse(msg.optString("href"));
                String path = u.getPath() == null ? "" : u.getPath();
                if ("https".equals(u.getScheme()) && isInternal(u) && path.startsWith("/chat/")) {
                    prefs.edit().putString(PREF_LAST_URL, u.toString()).apply();
                }
                host.onPageState(login, ready);
                break;
            }
            case "sent":
                if (!msg.optBoolean("ok")) host.onSendFailed();
                break;
            case "reply":
                host.onReply(msg.optString("text"), msg.optBoolean("streaming"));
                break;
            case "login_status": {
                String kind = msg.optString("kind"), stage = msg.optString("stage"), detail = msg.optString("detail");
                Log.i(TAG, "login " + kind + " " + stage + (detail.isEmpty() ? "" : " : " + detail));
                host.onLoginStatus(kind, stage, detail);
                break;
            }
            case "login":
                host.onLoginFilled(msg.optString("kind"), msg.optBoolean("ok"));
                break;
            case "last":
                host.onLast(msg.optString("question"), msg.optString("answer"));
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ navigation

    static boolean isInternal(Uri uri) {
        String h = uri.getHost();
        if (h == null) return false;
        h = h.toLowerCase();
        return h.equals("claude.ai") || h.endsWith(".claude.ai");
    }

    /** Connexion « Continuer avec Google » : ces pages s'ouvrent dans l'appli (sinon rien ne s'ouvre sur la montre). */
    static boolean isSignIn(Uri uri) {
        String h = uri.getHost();
        if (h == null || !"https".equals(uri.getScheme())) return false;
        h = h.toLowerCase();
        return h.equals("accounts.google.com") || h.startsWith("accounts.google.")
                || h.equals("accounts.youtube.com") || h.equals("appleid.apple.com");
    }

    private static boolean isClaudeOrigin(String url) {
        Uri u = Uri.parse(url);
        return "https".equals(u.getScheme()) && isInternal(u);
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
                if (!scheme.equals("https")) return GeckoResult.deny();   // jamais en clair
                if (request.target == TARGET_WINDOW_NEW) {
                    s.loadUri(request.uri);
                    return GeckoResult.deny();
                }
                return GeckoResult.allow();
            }
            if (isSignIn(uri)) {
                if (request.target == TARGET_WINDOW_NEW) {
                    s.loadUri(request.uri);
                    return GeckoResult.deny();
                }
                return GeckoResult.allow();
            }
            host.openExternally(uri);   // seul claude.ai (et sa connexion) s'ouvre dans l'appli
            return GeckoResult.deny();
        }

        @Override
        public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String uri) {
            Uri u = Uri.parse(uri);
            if ((isInternal(u) && "https".equals(u.getScheme())) || isSignIn(u)) s.loadUri(uri);
            else host.openExternally(u);
            return null;
        }

        @Override
        public GeckoResult<String> onLoadError(GeckoSession s, String uri, WebRequestError error) {
            // Pas de réseau : nouvel essai toutes les 5 s (la question éventuelle est dans l'adresse).
            String target = (uri != null && isClaudeOrigin(uri)) ? uri : HOME_URL;
            host.onOffline();
            handler.postDelayed(() -> {
                if (session != null) session.loadUri(target);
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
}
