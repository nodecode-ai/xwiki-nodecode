package ai.nodecode.xwiki;

import java.util.regex.Pattern;

/**
 * Sanitizes model output before rendering into XWiki HTML/2.1 contexts and
 * scrubs bearer tokens or Nodecode API keys from error diagnostics.
 */
public final class XWikiOutputSanitizer {

    private static final Pattern API_KEY_PATTERN = Pattern.compile("sk-nc-[A-Za-z0-9_-]{4,}");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{6,}");

    private XWikiOutputSanitizer() {
    }

    /**
     * Scrubs Nodecode API keys and Authorization bearer tokens from text.
     */
    public static String redactSecrets(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = API_KEY_PATTERN.matcher(input).replaceAll("[REDACTED]");
        return BEARER_PATTERN.matcher(out).replaceAll("Bearer [REDACTED]");
    }

    /**
     * Escapes HTML special characters and XWiki 2.1 macro/script delimiters
     * ({@code {}} and {@code {{}}) so untrusted model output can never trigger
     * XSS or XWiki macro/script execution.
     */
    public static String escapeForXWikiHtml(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String safe = redactSecrets(input);
        StringBuilder sb = new StringBuilder(safe.length() + 32);
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                case '{' -> sb.append("&#123;");
                case '}' -> sb.append("&#125;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Truncates input to {@code maxChars} characters on a clean boundary.
     */
    public static String truncate(String input, int maxChars) {
        if (input == null) {
            return "";
        }
        if (maxChars <= 0 || input.length() <= maxChars) {
            return input;
        }
        return input.substring(0, maxChars) + "\n[truncated]";
    }
}
