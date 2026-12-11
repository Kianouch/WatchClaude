package net.kianouch.watchclaude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicServiceException;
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
import com.anthropic.models.beta.messages.BetaUserLocation;
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318;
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
        cancelled = false;
        synchronized (this) {
            if (System.currentTimeMillis() - lastUse > IDLE_RESET_MS) history.clear();
            lastUse = System.currentTimeMillis();
            if (client == null || !apiKey.equals(clientKey)) {
                client = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
                clientKey = apiKey;
            }
        }
        List<BetaMessageParam> turn = new ArrayList<>();
        turn.add(BetaMessageParam.Companion.ofUser(question));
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
        } catch (AnthropicServiceException e) {
            listener.onError("Erreur de l'API (" + e.statusCode() + ") : " + e.apiMessage().orElse(e.getMessage()));
        } catch (Exception e) {
            if (cancelled) return;
            listener.onError("Pas de connexion à Claude : " + e.getMessage());
        }
    }

    private BetaMessage stream(String model, List<BetaMessageParam> turn, StringBuilder shown, Listener listener) {
        MessageCreateParams.Builder p = MessageCreateParams.builder()
                .model(model)
                .maxTokens(8000L)
                .system(systemPrompt())
                // Réponses rapides sur la montre : effort bas (la réflexion reste adaptative).
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .addTool(BetaWebSearchTool20260318.builder()
                        .maxUses(3L)
                        .userLocation(BetaUserLocation.builder()
                                .timezone(TimeZone.getDefault().getID())
                                .country(Locale.getDefault().getCountry().isEmpty() ? "FR" : Locale.getDefault().getCountry())
                                .build())
                        .build());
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

    private static String systemPrompt() {
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.FRANCE));
        return "Tu es Claude, sur la montre connectée de l'utilisateur (Galaxy Watch, petit écran rond). "
                + "Il te parle souvent par dictée vocale : devine les mots mal reconnus.\n"
                + "Réponds en français, directement et brièvement : en général 1 à 4 phrases courtes. "
                + "Va plus loin seulement s'il le demande.\n"
                + "Pas de Markdown : ni titres, ni gras, ni tableaux, ni blocs de code. "
                + "Une liste courte avec des tirets si c'est vraiment utile.\n"
                + "Pour la météo, l'actualité ou tout ce qui change, utilise la recherche web.\n"
                + "Date et heure locales : " + now + " (" + TimeZone.getDefault().getID() + ").";
    }
}
