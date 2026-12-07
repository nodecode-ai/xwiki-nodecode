package ai.nodecode.xwiki;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Validated configuration for the Nodecode XWiki extension.
 *
 * <p>Enforces HTTPS on all non-loopback endpoints and never exposes API keys
 * through {@link #toString()}.</p>
 */
public final class NodecodeConfig {

    public static final String DEFAULT_BASE_URL = "https://api.nodecode.ai/v1";
    public static final String DEFAULT_MODEL = "nodecode-cyber-v1";
    public static final String MODEL_CYBER_V1 = "nodecode-cyber-v1";
    public static final String MODEL_DECIDE_V1 = "nodecode-decide-v1";
    public static final String MODEL_IMAGE_V1 = "nodecode-image-v1";
    public static final String ENV_API_KEY = "NODECODE_API_KEY";
    public static final String ENV_BASE_URL = "NODECODE_BASE_URL";

    public static final int DEFAULT_MAX_TOKENS = 1024;
    public static final int MIN_MAX_TOKENS = 1;
    public static final int MAX_MAX_TOKENS = 32768;

    public static final double DEFAULT_TEMPERATURE = 0.2;
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final int MIN_TIMEOUT_SECONDS = 5;
    public static final int MAX_TIMEOUT_SECONDS = 120;
    public static final int DEFAULT_MAX_RETRIES = 2;

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");

    private final String baseUrl;
    private final String apiKey;
    private final String defaultModel;
    private final int maxTokens;
    private final double temperature;
    private final int timeoutSeconds;
    private final int maxRetries;

    private NodecodeConfig(Builder builder) {
        String rawBase = firstNonBlank(builder.baseUrl, System.getenv(ENV_BASE_URL), DEFAULT_BASE_URL);
        this.baseUrl = validateBaseUrl(rawBase);
        this.apiKey = firstNonBlank(builder.apiKey, System.getenv(ENV_API_KEY), "");
        this.defaultModel = firstNonBlank(builder.defaultModel, DEFAULT_MODEL);
        this.maxTokens = clampInt(builder.maxTokens, MIN_MAX_TOKENS, MAX_MAX_TOKENS);
        this.temperature = clampDouble(builder.temperature, 0.0, 2.0);
        this.timeoutSeconds = clampInt(builder.timeoutSeconds, MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS);
        this.maxRetries = clampInt(builder.maxRetries, 0, 4);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static String validateBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("API base URL must not be blank");
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid API base URL: " + trimmed, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            throw new IllegalArgumentException("API base URL must include a host");
        }
        if ("https".equals(scheme)) {
            return trimmed;
        }
        if ("http".equals(scheme) && LOOPBACK_HOSTS.contains(host)) {
            return trimmed;
        }
        throw new IllegalArgumentException("API base URL must use https:// for non-loopback hosts");
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String apiKey() {
        return apiKey;
    }

    public boolean hasApiKey() {
        return !apiKey.isEmpty();
    }

    public String defaultModel() {
        return defaultModel;
    }

    public int maxTokens() {
        return maxTokens;
    }

    public double temperature() {
        return temperature;
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public int maxRetries() {
        return maxRetries;
    }

    @Override
    public String toString() {
        return "NodecodeConfig{baseUrl='" + baseUrl
                + "', apiKey='" + (apiKey.isEmpty() ? "<unset>" : "[REDACTED]")
                + "', defaultModel='" + defaultModel
                + "', maxTokens=" + maxTokens
                + ", temperature=" + temperature
                + ", timeoutSeconds=" + timeoutSeconds
                + ", maxRetries=" + maxRetries + '}';
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return "";
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clampDouble(double value, double min, double max) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return DEFAULT_TEMPERATURE;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static final class Builder {
        private String baseUrl;
        private String apiKey;
        private String defaultModel = DEFAULT_MODEL;
        private int maxTokens = DEFAULT_MAX_TOKENS;
        private double temperature = DEFAULT_TEMPERATURE;
        private int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        private int maxRetries = DEFAULT_MAX_RETRIES;

        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        public Builder defaultModel(String defaultModel) {
            this.defaultModel = defaultModel;
            return this;
        }

        public Builder maxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        public Builder temperature(double temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder timeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
            return this;
        }

        public Builder maxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
            return this;
        }

        public NodecodeConfig build() {
            return new NodecodeConfig(this);
        }
    }
}
