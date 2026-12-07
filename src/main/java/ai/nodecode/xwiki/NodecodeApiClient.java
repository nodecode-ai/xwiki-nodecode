package ai.nodecode.xwiki;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe, zero-dependency Java 17+ client for the Nodecode API
 * (Cyber v1, Decide v1, Image v1) used by the XWiki extension.
 *
 * <p>Never logs prompts or responses, enforces HTTPS for non-loopback hosts,
 * retries transient 429/5xx statuses with bounded backoff, and scrubs API keys
 * from error messages.</p>
 */
public final class NodecodeApiClient {

    public static final String USER_AGENT = "xwiki-nodecode/1.0.0";
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 502, 503, 504);
    private static final int MAX_PAGE_CHARS = 40000;

    private final NodecodeConfig config;
    private final HttpClient httpClient;

    public NodecodeApiClient(NodecodeConfig config) {
        this(config, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, config.timeoutSeconds())))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build());
    }

    public NodecodeApiClient(NodecodeConfig config, HttpClient httpClient) {
        this.config = Objects.requireNonNull(config, "config");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    }

    public record ChatResult(
            String model,
            String content,
            String reasoningContent,
            long promptTokens,
            long completionTokens,
            long cachedTokens
    ) {
    }

    /**
     * Lists available model identifiers via {@code GET /v1/models}.
     * Publicly callable without an API key on {@code https://api.nodecode.ai/v1}.
     */
    @SuppressWarnings("unchecked")
    public List<String> listModels() throws IOException {
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(config.baseUrl() + "/models"))
                .timeout(Duration.ofSeconds(config.timeoutSeconds()))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET();
        if (config.hasApiKey()) {
            req.header("Authorization", "Bearer " + config.apiKey());
        }
        HttpResponse<String> resp = sendWithRetry(req.build());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("GET /models failed with HTTP " + resp.statusCode()
                    + ": " + XWikiOutputSanitizer.redactSecrets(resp.body()));
        }
        Map<String, Object> root = NodecodeJson.parseObject(resp.body());
        Object dataObj = root.get("data");
        List<String> ids = new ArrayList<>();
        if (dataObj instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Object id = m.get("id");
                    if (id != null && !String.valueOf(id).isBlank()) {
                        ids.add(String.valueOf(id));
                    }
                }
            }
        }
        return ids;
    }

    /**
     * Executes a non-streaming {@code POST /v1/chat/completions} request.
     */
    @SuppressWarnings("unchecked")
    public ChatResult chat(
            String systemPrompt,
            String userPrompt,
            String modelOverride,
            Integer maxTokensOverride,
            Double temperatureOverride
    ) throws IOException {
        if (!config.hasApiKey()) {
            throw new IllegalStateException("Nodecode API key is not configured (set in Administration or NODECODE_API_KEY)");
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new IllegalArgumentException("User prompt must not be blank");
        }
        String model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : config.defaultModel();
        int maxTokens = maxTokensOverride != null
                ? Math.max(NodecodeConfig.MIN_MAX_TOKENS, Math.min(NodecodeConfig.MAX_MAX_TOKENS, maxTokensOverride))
                : config.maxTokens();
        double temperature = temperatureOverride != null
                ? Math.max(0.0, Math.min(2.0, temperatureOverride))
                : config.temperature();

        List<Map<String, Object>> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            Map<String, Object> sys = new LinkedHashMap<>();
            sys.put("role", "system");
            sys.put("content", systemPrompt);
            messages.add(sys);
        }
        Map<String, Object> usr = new LinkedHashMap<>();
        usr.put("role", "user");
        usr.put("content", userPrompt);
        messages.add(usr);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", messages);
        payload.put("max_tokens", maxTokens);
        payload.put("temperature", temperature);
        payload.put("stream", false);

        String body = NodecodeJson.stringify(payload);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(config.baseUrl() + "/chat/completions"))
                .timeout(Duration.ofSeconds(config.timeoutSeconds()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + config.apiKey())
                .header("User-Agent", USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = sendWithRetry(req);
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("POST /chat/completions failed with HTTP " + resp.statusCode()
                    + ": " + XWikiOutputSanitizer.redactSecrets(resp.body()));
        }

        Map<String, Object> root = NodecodeJson.parseObject(resp.body());
        String respModel = root.get("model") != null ? String.valueOf(root.get("model")) : model;
        String content = "";
        String reasoning = "";
        Object choicesObj = root.get("choices");
        if (choicesObj instanceof List<?> choices && !choices.isEmpty() && choices.get(0) instanceof Map<?, ?> c0) {
            Object msgObj = c0.get("message");
            if (msgObj instanceof Map<?, ?> msg) {
                if (msg.get("content") != null) {
                    content = String.valueOf(msg.get("content"));
                }
                if (msg.get("reasoning_content") != null) {
                    reasoning = String.valueOf(msg.get("reasoning_content"));
                }
            }
        }
        long promptTokens = 0L;
        long completionTokens = 0L;
        long cachedTokens = 0L;
        Object usageObj = root.get("usage");
        if (usageObj instanceof Map<?, ?> usage) {
            promptTokens = asLong(usage.get("prompt_tokens"));
            completionTokens = asLong(usage.get("completion_tokens"));
            Object detailsObj = usage.get("prompt_tokens_details");
            if (detailsObj instanceof Map<?, ?> details) {
                cachedTokens = asLong(details.get("cached_tokens"));
            }
        }
        return new ChatResult(respModel, content, reasoning, promptTokens, completionTokens, cachedTokens);
    }

    /**
     * Runs a predefined or custom Zero Data Retention analysis workflow over a wiki page.
     */
    public ChatResult analyzeWikiPage(
            String task,
            String pageTitle,
            String pageContent,
            String customPrompt,
            String modelOverride,
            Integer maxTokensOverride
    ) throws IOException {
        String normalizedTask = (task == null || task.isBlank())
                ? "summarize"
                : task.trim().toLowerCase(Locale.ROOT);
        String systemPrompt = systemPromptForTask(normalizedTask);
        String safeTitle = pageTitle == null ? "" : pageTitle.trim();
        String clippedContent = XWikiOutputSanitizer.truncate(pageContent == null ? "" : pageContent.trim(), MAX_PAGE_CHARS);

        StringBuilder user = new StringBuilder();
        if (!safeTitle.isEmpty()) {
            user.append("Wiki page title: ").append(safeTitle).append("\n\n");
        }
        if ("custom".equals(normalizedTask) && customPrompt != null && !customPrompt.isBlank()) {
            user.append("Instruction: ").append(customPrompt.trim()).append("\n\n");
        }
        if (!clippedContent.isEmpty()) {
            user.append("Wiki page content:\n").append(clippedContent);
        } else if (customPrompt != null && !customPrompt.isBlank()) {
            user.append(customPrompt.trim());
        } else {
            throw new IllegalArgumentException("Either page content or a custom prompt must be provided");
        }

        return chat(systemPrompt, user.toString(), modelOverride, maxTokensOverride, null);
    }

    public static String systemPromptForTask(String task) {
        return switch (task) {
            case "security-review" ->
                    "You are a security and privacy reviewer for an internal XWiki knowledge base. "
                            + "Identify concrete security risks, secret exposures, unsafe permissions, or misconfigurations in the page. "
                            + "Be concise, factual, and use plain text bullets.";
            case "action-items" ->
                    "Extract concrete, owner-ready action items and open questions from the XWiki page. "
                            + "Return a concise plain text bullet list.";
            case "clarity" ->
                    "Review the XWiki documentation page for ambiguity, missing prerequisites, and outdated steps. "
                            + "Suggest tight, concrete edits in plain text.";
            case "custom" ->
                    "You are a concise technical assistant inside XWiki. Follow the user's instruction accurately in plain text.";
            default ->
                    "Summarize the XWiki page concisely in 3 to 6 plain text bullet points capturing key facts, decisions, and next steps.";
        };
    }

    private HttpResponse<String> sendWithRetry(HttpRequest request) throws IOException {
        IOException lastIo = null;
        HttpResponse<String> lastResponse = null;
        int maxAttempts = 1 + config.maxRetries();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                lastResponse = response;
                if (!RETRYABLE_STATUSES.contains(response.statusCode()) || attempt == maxAttempts) {
                    return response;
                }
                sleepBackoff(attempt, response);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Request interrupted", e);
            } catch (IOException e) {
                lastIo = e;
                if (attempt == maxAttempts) {
                    throw new IOException("Nodecode API request failed: "
                            + XWikiOutputSanitizer.redactSecrets(e.getMessage()), e);
                }
                sleepMillis(200L * attempt);
            }
        }
        if (lastResponse != null) {
            return lastResponse;
        }
        throw lastIo != null ? lastIo : new IOException("Nodecode API request failed");
    }

    private static void sleepBackoff(int attempt, HttpResponse<String> response) throws IOException {
        long delayMs = 250L * (1L << Math.min(3, attempt - 1));
        String retryAfter = response.headers().firstValue("Retry-After").orElse("");
        if (!retryAfter.isBlank()) {
            try {
                long sec = Long.parseLong(retryAfter.trim());
                delayMs = Math.max(50L, Math.min(3000L, sec * 1000L));
            } catch (NumberFormatException ignored) {
                // use default backoff
            }
        }
        sleepMillis(delayMs);
    }

    private static void sleepMillis(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Retry sleep interrupted", e);
        }
    }

    private static long asLong(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        if (o != null) {
            try {
                return Long.parseLong(String.valueOf(o));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }
}
