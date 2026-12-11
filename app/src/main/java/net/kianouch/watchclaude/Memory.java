package net.kianouch.watchclaude;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mémoire de WatchClaude, ajoutée au message système de chaque nouvelle conversation.
 *
 * 1. Mémoire locale : ce que tu demandes de retenir (« retiens que… »). Visible et effaçable dans le menu.
 * 2. Mémoire importée : un fichier texte (profil, préférences, mémoire) lu à une adresse privée,
 *    par exemple un dépôt GitHub privé avec un jeton en lecture seule. Vérifiée à l'ouverture de
 *    l'appli, au plus une fois par heure, et téléchargée seulement si elle a changé (ETag) :
 *    aucune tâche de fond, presque rien sur la batterie.
 *
 * Rien de tout cela n'est dans le dépôt public : l'adresse et le jeton sont envoyés depuis l'ordinateur
 * (install.ps1) et restent sur la montre, le jeton chiffré comme la clé API.
 */
final class Memory {

    static final String EXTRA_URL = "memory_url";
    static final String EXTRA_TOKEN = "memory_token";

    private static final String PREF_FACTS = "memory_facts";
    private static final String PREF_URL = "memory_url";
    private static final String PREF_ETAG = "memory_etag";
    private static final String PREF_CHECKED = "memory_checked_at";
    private static final String PREF_CHANGED = "memory_changed_at";
    private static final String PREF_ERROR = "memory_error";
    private static final String PREF_LAST_CODE = "memory_last_code";   // dernier code HTTP (0 = pas de réponse)
    private static final String PREF_LAST_SIZE = "memory_last_size";
    private static final long CHECK_EVERY_MS = 60L * 60 * 1000;
    private static final int MAX_IMPORTED = 40_000;   // caractères gardés du fichier importé
    private static final int MAX_FACTS = 100;

    /** « retiens que… », « mémorise… », « souviens-toi que… », « n'oublie pas que… ». */
    private static final Pattern REMEMBER = Pattern.compile(
            "^\\s*(?:s['’]il te pla[iî]t\\s*,?\\s*)?"
                    + "(?:retien[st]?(?:\\s+bien)?(?:\\s+que|\\s+qu['’])?|m[ée]morise(?:\\s+que|\\s+qu['’])?"
                    + "|souviens[- ]toi(?:\\s+que|\\s+qu['’]|\\s+de|\\s+d['’])?|n['’]oublie pas\\s+qu(?:e|['’]))"
                    + "\\s*[:,]?\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final SharedPreferences prefs;
    private final ApiKeyStore token;
    private final File importedFile;

    Memory(Context ctx, SharedPreferences prefs) {
        this.prefs = prefs;
        this.token = new ApiKeyStore(prefs, "memory_token_enc");
        this.importedFile = new File(ctx.getFilesDir(), "memoire-importee.md");
    }

    // ------------------------------------------------------------------ mémoire locale

    /** Le fait à retenir si la phrase est une demande de mémorisation, sinon null. */
    static String rememberRequest(String question) {
        Matcher m = REMEMBER.matcher(question);
        if (!m.matches()) return null;
        String fact = m.group(1).trim().replaceAll("[.!]+$", "").trim();
        if (fact.length() < 3) return null;
        return Character.toUpperCase(fact.charAt(0)) + fact.substring(1);
    }

    List<String> facts() {
        List<String> list = new ArrayList<>();
        for (String s : prefs.getString(PREF_FACTS, "").split("\n")) {
            if (!s.trim().isEmpty()) list.add(s.trim());
        }
        return list;
    }

    void addFact(String fact) {
        List<String> list = facts();
        list.remove(fact);
        list.add(fact.replace('\n', ' '));
        while (list.size() > MAX_FACTS) list.remove(0);
        saveFacts(list);
    }

    void removeFact(int index) {
        List<String> list = facts();
        if (index >= 0 && index < list.size()) list.remove(index);
        saveFacts(list);
    }

    void clearFacts() {
        prefs.edit().remove(PREF_FACTS).apply();
    }

    private void saveFacts(List<String> list) {
        prefs.edit().putString(PREF_FACTS, String.join("\n", list)).apply();
    }

    // ------------------------------------------------------------------ mémoire importée

    boolean hasSource() {
        return !prefs.getString(PREF_URL, "").isEmpty();
    }

    /** Adresse et jeton envoyés depuis l'ordinateur. Jeton vide = pas de jeton (adresse publique). */
    void configure(String url, String newToken) throws Exception {
        if (url != null) {
            url = url.trim();
            if (!url.isEmpty() && !url.startsWith("https://")) throw new IllegalArgumentException("adresse https:// obligatoire");
            prefs.edit().putString(PREF_URL, url).remove(PREF_ETAG).remove(PREF_CHECKED).apply();
        }
        if (newToken != null) {
            if (newToken.trim().isEmpty()) token.clear();
            else token.save(newToken.trim());
            prefs.edit().remove(PREF_ETAG).remove(PREF_CHECKED).apply();
        }
    }

    void forget() {
        prefs.edit().remove(PREF_URL).remove(PREF_ETAG).remove(PREF_CHECKED).remove(PREF_CHANGED)
                .remove(PREF_ERROR).apply();
        token.clear();
        //noinspection ResultOfMethodCallIgnored
        importedFile.delete();
    }

    /**
     * Vérifie le fichier importé (bloquant, hors du fil principal). Au plus une fois par heure sauf force.
     * Renvoie true si le contenu a changé.
     */
    boolean sync(boolean force) {
        String url = prefs.getString(PREF_URL, "");
        if (url.isEmpty()) return false;
        long now = System.currentTimeMillis();
        if (!force && now - prefs.getLong(PREF_CHECKED, 0) < CHECK_EVERY_MS) return false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            if (!"https".equals(c.getURL().getProtocol())) throw new SecurityException("HTTPS obligatoire");
            c.setConnectTimeout(15_000);
            c.setReadTimeout(20_000);
            c.setRequestProperty("User-Agent", "WatchClaude");
            String t = token.load();
            if (t != null) c.setRequestProperty("Authorization", "Bearer " + t);
            if ("api.github.com".equalsIgnoreCase(c.getURL().getHost())) {
                c.setRequestProperty("Accept", "application/vnd.github.raw");
            }
            String etag = prefs.getString(PREF_ETAG, null);
            if (etag != null && importedFile.exists()) c.setRequestProperty("If-None-Match", etag);
            int code = c.getResponseCode();
            SharedPreferences.Editor e = prefs.edit().putLong(PREF_CHECKED, now).remove(PREF_ERROR)
                    .putInt(PREF_LAST_CODE, code);
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                e.apply();
                return false;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                e.putString(PREF_ERROR, code == 401 ? "jeton refusé (expiré ou mal copié ?)"
                        : code == 403 ? "accès refusé (le jeton n'a pas Contents : Read-only sur ce dépôt ?)"
                        : code == 404 ? "introuvable : mauvaise adresse, ou jeton sans accès à ce dépôt privé"
                        : "erreur " + code).apply();
                return false;
            }
            byte[] body = readAll(c.getInputStream(), MAX_IMPORTED * 4);
            try (FileOutputStream out = new FileOutputStream(importedFile)) {
                out.write(body);
            }
            String newTag = c.getHeaderField("ETag");
            if (newTag != null) e.putString(PREF_ETAG, newTag);
            else e.remove(PREF_ETAG);
            e.putLong(PREF_CHANGED, now).putInt(PREF_LAST_SIZE, body.length).apply();
            return true;
        } catch (Exception ex) {
            prefs.edit().putLong(PREF_CHECKED, now).putInt(PREF_LAST_CODE, 0)
                    .putString(PREF_ERROR, "pas de réponse (" + ex.getClass().getSimpleName() + ")").apply();
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int max) throws Exception {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && out.size() < max) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    String imported() {
        if (!importedFile.exists()) return "";
        try {
            String s = new String(Files.readAllBytes(importedFile.toPath()), StandardCharsets.UTF_8).trim();
            return s.length() > MAX_IMPORTED ? s.substring(0, MAX_IMPORTED) : s;
        } catch (Exception e) {
            return "";
        }
    }

    /** Une ligne pour le menu : état de la mémoire importée. */
    String importStatus() {
        if (!hasSource()) return "non configurée";
        String err = prefs.getString(PREF_ERROR, null);
        long changed = prefs.getLong(PREF_CHANGED, 0);
        String when = changed == 0 ? "jamais reçue"
                : "reçue le " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.FRANCE)
                .format(new Date(changed));
        return err == null ? when : when + " — " + err;
    }

    /** Diagnostic complet, pour le menu (sans jamais afficher le jeton). */
    String diagnostic() {
        DateFormat f = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, Locale.FRANCE);
        long checked = prefs.getLong(PREF_CHECKED, 0);
        long changed = prefs.getLong(PREF_CHANGED, 0);
        int code = prefs.getInt(PREF_LAST_CODE, -1);
        String url = prefs.getString(PREF_URL, "");
        String t = token.load();
        StringBuilder b = new StringBuilder();
        b.append("Adresse : ").append(url.isEmpty() ? "aucune" : url).append("\n");
        b.append("Jeton : ").append(t == null ? "aucun" : "oui (" + t.length() + " caractères, " + t.substring(0, Math.min(11, t.length())) + "…)").append("\n");
        b.append("Dernière tentative : ").append(checked == 0 ? "jamais" : f.format(new Date(checked))).append("\n");
        b.append("Réponse : ").append(code < 0 ? "—" : code == 0 ? "aucune" : code == 200 ? "200 (reçue)"
                : code == 304 ? "304 (inchangée)" : String.valueOf(code)).append("\n");
        String err = prefs.getString(PREF_ERROR, null);
        if (err != null) b.append("Problème : ").append(err).append("\n");
        b.append("Dernier téléchargement : ").append(changed == 0 ? "jamais" : f.format(new Date(changed))
                + " (" + prefs.getInt(PREF_LAST_SIZE, 0) + " octets)").append("\n");
        b.append("En mémoire : ").append(imported().length()).append(" caractères");
        return b.toString();
    }

    // ------------------------------------------------------------------ pour Claude

    /** Texte ajouté au message système (vide si aucune mémoire). */
    String context() {
        StringBuilder b = new StringBuilder();
        String imp = imported();
        if (!imp.isEmpty()) {
            b.append("Voici ce que tu sais de l'utilisateur (sa mémoire et son profil, importés de son compte) :\n")
                    .append(imp).append("\n");
        }
        List<String> f = facts();
        if (!f.isEmpty()) {
            if (b.length() > 0) b.append("\n");
            b.append("Ce qu'il t'a demandé de retenir sur la montre :\n");
            for (String s : f) b.append("- ").append(s).append("\n");
        }
        if (b.length() > 0) {
            b.append("\nUtilise ces informations quand elles sont utiles, sans les réciter.");
        }
        return b.toString();
    }
}
