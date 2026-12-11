package net.kianouch.watchclaude;

import android.content.SharedPreferences;

/**
 * Home Assistant sur la montre : Claude pilote la maison par le serveur MCP officiel de Home Assistant
 * (intégration « Model Context Protocol Server »). C'est l'API Anthropic qui appelle ce serveur : il doit
 * donc être joignable depuis Internet (Nabu Casa, ou ton propre nom de domaine en HTTPS).
 *
 * L'adresse et le jeton longue durée sont envoyés depuis l'ordinateur (install.ps1) ; le jeton est
 * chiffré sur la montre comme la clé API, et n'est jamais dans le dépôt.
 */
final class HomeAssistant {

    static final String EXTRA_URL = "ha_url";
    static final String EXTRA_TOKEN = "ha_token";

    private static final String PREF_URL = "ha_url";
    private static final String PREF_ON = "ha_enabled";

    private final SharedPreferences prefs;
    private final ApiKeyStore token;

    HomeAssistant(SharedPreferences prefs) {
        this.prefs = prefs;
        this.token = new ApiKeyStore(prefs, "ha_token_enc");
    }

    boolean configured() {
        return !prefs.getString(PREF_URL, "").isEmpty() && token.has();
    }

    boolean enabled() {
        return configured() && prefs.getBoolean(PREF_ON, true);
    }

    void setEnabled(boolean on) {
        prefs.edit().putBoolean(PREF_ON, on).apply();
    }

    String url() {
        return prefs.getString(PREF_URL, "");
    }

    /** Adresse du serveur MCP (https://…/api/mcp/assist ou /api/mcp) et jeton longue durée. Vide = effacer. */
    void configure(String url, String newToken) throws Exception {
        if (url != null) {
            url = normalize(url.trim());
            if (!url.isEmpty() && !url.startsWith("https://")) {
                throw new IllegalArgumentException("adresse https:// obligatoire (joignable depuis Internet)");
            }
            prefs.edit().putString(PREF_URL, url).putBoolean(PREF_ON, true).apply();
        }
        if (newToken != null) {
            if (newToken.trim().isEmpty()) token.clear();
            else token.save(newToken.trim());
        }
    }

    void forget() {
        prefs.edit().remove(PREF_URL).remove(PREF_ON).apply();
        token.clear();
    }

    /** Adresse de base de Home Assistant -> adresse du serveur MCP. */
    static String normalize(String url) {
        if (url.isEmpty()) return url;
        String u = url.replaceAll("/+$", "");
        if (u.contains("/api/mcp") || u.contains("/mcp_server/")) return u;
        return u + "/api/mcp/assist";   // « Device control » : seulement les appareils exposés à Assist
    }

    /** Pour ClaudeClient : {url, jeton}, ou null si désactivé. */
    String[] connection() {
        if (!enabled()) return null;
        String t = token.load();
        if (t == null) return null;
        return new String[]{url(), t};
    }
}
