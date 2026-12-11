package net.kianouch.watchclaude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.helpers.BetaMessageAccumulator;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaRawMessageStreamEvent;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaThinkingBlockBinding;
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive;
import com.anthropic.models.beta.messages.BetaThinkingPrefixMismatchBehavior;
import com.anthropic.models.beta.messages.BetaUserLocation;
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318;
import com.anthropic.models.beta.messages.BetaMcpToolset;
import com.anthropic.models.beta.messages.BetaRequestMcpServerUrlDefinition;
import com.anthropic.models.beta.messages.MessageCreateParams;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Conversation avec Claude par l'API Anthropic (SDK Java officiel), en streaming.
 * Aucune dépendance Android : la clé API est fournie par l'appli (stockée chiffrée sur la montre).
 *
 * - Historique gardé en mémoire tel que renvoyé par l'API (blocs de réflexion compris, non modifiés).
 *   Les blocs de réflexion sont liés à la conversation exacte : le message système est donc figé pour
 *   toute la conversation (l'heure part dans chaque question), et un bloc qui ne correspond plus
 *   (changement de modèle…) est écarté par l'API au lieu de provoquer une erreur 400.
 * - Recherche web côté serveur (météo, actualité…), au plus 3 recherches par question.
 * - Opus 5.5 / Sonnet 5.5 : repli automatique côté serveur si une réponse est refusée.
 */
final class ClaudeClient {

    /** Modèles proposés dans le menu : identifiant API, nom affiché. */
    static final String[][] MODELS = {
            {"claude-opus-5-5", "Opus 5.5"},
            {"claude-sonnet-5-5", "Sonnet 5.5"},
            {"claude-haiku-5-5", "Haiku 5.5"},
    };
    static final String DEFAULT_MODEL = "claude-haiku-5-5";   // choix de l'utilisateur : rapide et peu cher

    interface Listener {
        /** Texte de la réponse reçu jusqu'ici (appelé souvent, hors du fil principal). */
        void onText(String soFar);

        void onDone(String text);

        void onError(String message);
    }

    private final List<BetaMessageParam> history = new ArrayList<>();
    /** Message système de la conversation en cours, figé à sa première question. */
    private String system;
    /** Mémoire (importée + « retiens que… ») : prise en compte au début de chaque conversation. */
    private volatile String memory = "";
    /** Home Assistant (serveur MCP de HA, appelé par l'API Anthropic) : null = désactivé. */
    private volatile String haUrl, haToken;
    private AnthropicClient client;
    private String clientKey;
    private volatile StreamResponse<BetaRawMessageStreamEvent> current;
    private volatile boolean cancelled;
    private long lastUse;

    /** Nouvelle conversation au bout de 30 min sans question. */
    private static final long IDLE_RESET_MS = 30L * 60 * 1000;
    private static final int MAX_CONTINUATIONS = 3;

    synchronized void reset() {
        history.clear();
        system = null;
    }

    synchronized boolean isEmpty() {
        return history.isEmpty();
    }

    void cancel() {
        cancelled = true;
        StreamResponse<BetaRawMessageStreamEvent> s = current;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Pose la question (bloquant : à appeler hors du fil principal). */
    void ask(String apiKey, String model, String question, Listener listener) {
        ask(apiKey, model, question, listener, true);
    }

    private void ask(String apiKey, String model, String question, Listener listener, boolean mayRetry) {
        cancelled = false;
        synchronized (this) {
            if (System.currentTimeMillis() - lastUse > IDLE_RESET_MS) reset();
            if (history.isEmpty() || system == null) system = systemPrompt(memory);
            lastUse = System.currentTimeMillis();
            if (client == null || !apiKey.equals(clientKey)) {
                client = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
                clientKey = apiKey;
            }
        }
        List<BetaMessageParam> turn = new ArrayList<>();
        // L'heure va dans la question (et pas dans le message système, qui doit rester identique).
        turn.add(BetaMessageParam.Companion.ofUser(question + "\n\n(" + now() + ")"));
        StringBuilder shown = new StringBuilder();
        try {
            for (int round = 0; round <= MAX_CONTINUATIONS; round++) {
                BetaMessage msg = stream(model, turn, shown, listener);
                if (cancelled) return;
                turn.add(msg.toParam());
                BetaStopReason stop = msg.stopReason().orElse(BetaStopReason.END_TURN);
                if (stop.equals(BetaStopReason.PAUSE_TURN)) continue;   // recherche web en cours : on relance
                if (stop.equals(BetaStopReason.REFUSAL)) {
                    listener.onError("Claude a refusé de répondre à cette question.");
                    return;
                }
                break;
            }
            synchronized (this) {
                history.addAll(turn);
            }
            String text = shown.toString().trim();
            listener.onDone(text.isEmpty() ? "(pas de réponse)" : text);
        } catch (UnauthorizedException e) {
            listener.onError("Clé API refusée. Menu ⋯ > Clé API.");
        } catch (RateLimitException e) {
            listener.onError("Trop de questions d'un coup : réessaie dans un instant.");
        } catch (BadRequestException e) {
            boolean hadHistory;
            synchronized (this) {
                hadHistory = !history.isEmpty();
            }
            if (mayRetry && hadHistory && !cancelled) {
                // Historique refusé : on repart d'une conversation neuve et on repose la question.
                reset();
                ask(apiKey, model, question, listener, false);
                return;
            }
            listener.onError("Erreur de l'API (400). Menu > Nouvelle conversation, puis réessaie.\n"
                    + shortText(e.apiMessage().orElse(e.getMessage())));
        } catch (AnthropicServiceException e) {
            listener.onError("Erreur de l'API (" + e.statusCode() + ").\n" + shortText(e.apiMessage().orElse(e.getMessage())));
        } catch (Exception e) {
            if (cancelled) return;
            listener.onError("Pas de connexion à Claude.\n" + shortText(String.valueOf(e.getMessage())));
        }
    }

    private BetaMessage stream(String model, List<BetaMessageParam> turn, StringBuilder shown, Listener listener) {
        MessageCreateParams.Builder p = MessageCreateParams.builder()
                .model(model)
                .maxTokens(8000L)
                .system(system)
                // Bloc de réflexion qui ne correspond plus à la conversation : l'API l'écarte au lieu d'échouer.
                .thinking(BetaThinkingConfigAdaptive.builder()
                        .blockBinding(BetaThinkingBlockBinding.builder()
                                .prefixMismatchBehavior(BetaThinkingPrefixMismatchBehavior.DROP_BLOCK)
                                .build())
                        .build())
                .addBeta(AnthropicBeta.THINKING_BINDING_CONTROLS_2026_08_01)
                // Réponses rapides sur la montre : effort bas (la réflexion reste adaptative).
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .addTool(BetaWebSearchTool20260318.builder()
                        .maxUses(3L)
                        .userLocation(BetaUserLocation.builder()
                                .timezone(TimeZone.getDefault().getID())
                                .country(Locale.getDefault().getCountry().isEmpty() ? "FR" : Locale.getDefault().getCountry())
                                .build())
                        .build());
        String ha = haUrl;
        if (ha != null) {
            // Connecteur MCP : l'API Anthropic appelle elle-même le serveur MCP de Home Assistant.
            BetaRequestMcpServerUrlDefinition.Builder srv = BetaRequestMcpServerUrlDefinition.builder()
                    .name(HA_SERVER).url(ha);
            if (haToken != null && !haToken.isEmpty()) srv.authorizationToken(haToken);
            p.addMcpServer(srv.build())
                    .addTool(BetaMcpToolset.builder().mcpServerName(HA_SERVER).build())
                    .addBeta(AnthropicBeta.MCP_CLIENT_2025_11_20);
        }
        if (!model.startsWith("claude-haiku")) {
            // Repli côté serveur si la réponse est refusée (pas disponible pour Haiku).
            p.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
        }
        synchronized (this) {
            for (BetaMessageParam m : history) p.addMessage(m);
        }
        for (BetaMessageParam m : turn) p.addMessage(m);

        BetaMessageAccumulator acc = BetaMessageAccumulator.create();
        try (StreamResponse<BetaRawMessageStreamEvent> s = client.beta().messages().createStreaming(p.build())) {
            current = s;
            s.stream().forEach(event -> {
                acc.accumulate(event);
                event.contentBlockDelta()
                        .flatMap(d -> d.delta().text())
                        .ifPresent(t -> {
                            shown.append(t.text());
                            listener.onText(shown.toString());
                        });
            });
        } finally {
            current = null;
        }
        // Séparation entre deux morceaux de texte (avant / après une recherche).
        for (BetaContentBlock b : acc.message().content()) {
            if (b.text().isPresent() && shown.length() > 0 && !Character.isWhitespace(shown.charAt(shown.length() - 1))) {
                shown.append(' ');
                break;
            }
        }
        return acc.message();
    }

    private static String now() {
        return "Heure locale : " + ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.FRANCE));
    }

    /** Message d'erreur court pour le petit écran. */
    private static String shortText(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 90 ? s.substring(0, 87) + "…" : s;
    }

    /** Le message système reste figé pendant une conversation (sinon la réflexion gardée est invalidée). */
    void setHomeAssistant(String url, String token) {
        haUrl = url;
        haToken = token;
    }

    void setMemory(String text) {
        memory = text == null ? "" : text;
    }

    private static final String HA_SERVER = "home-assistant";

    private static String systemPrompt(String memory) {
        String base = "Tu es Claude, sur la montre connectée de l'utilisateur (Galaxy Watch, petit écran rond). "
                + "Il te parle souvent par dictée vocale : devine les mots mal reconnus.\n"
                + "Réponds en français, directement et brièvement : en général 1 à 4 phrases courtes. "
                + "Va plus loin seulement s'il le demande.\n"
                + "Pas de Markdown : ni titres, ni gras, ni tableaux, ni blocs de code. "
                + "Une liste courte avec des tirets si c'est vraiment utile.\n"
                + "Pour la météo, l'actualité ou tout ce qui change, utilise la recherche web.\n"
                + "Chaque question se termine par l'heure locale entre parenthèses (fuseau "
                + TimeZone.getDefault().getID() + ") : sers-t'en pour la date et l'heure, sans la répéter.";
        base += "\nSi les outils Home Assistant sont disponibles, sers-t'en pour la maison (lumières, chauffage, "
                + "capteurs, scènes…) : agis directement quand la demande est claire, puis confirme en une phrase.";
        return memory.isEmpty() ? base : base + "\n\n" + memory;
    }
}
