package ai.nodecode.xwiki;

import com.sun.net.httpserver.HttpServer;
import groovy.lang.GroovyClassLoader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import static org.junit.jupiter.api.Assertions.*;

class NodecodeXWikiTest {

    @Test
    void configEnforcesHttpsForNonLoopbackAndAllowsLoopbackHttp() {
        NodecodeConfig prod = NodecodeConfig.builder()
                .baseUrl("https://api.nodecode.ai/v1/")
                .apiKey("sk-nc-testsecret1234")
                .build();
        assertEquals("https://api.nodecode.ai/v1", prod.baseUrl());
        assertFalse(prod.toString().contains("sk-nc-testsecret1234"));
        assertTrue(prod.toString().contains("[REDACTED]"));

        NodecodeConfig local = NodecodeConfig.builder()
                .baseUrl("http://127.0.0.1:8080/v1/")
                .build();
        assertEquals("http://127.0.0.1:8080/v1", local.baseUrl());

        assertThrows(IllegalArgumentException.class, () ->
                NodecodeConfig.builder().baseUrl("http://api.nodecode.ai/v1").build());
        assertThrows(IllegalArgumentException.class, () ->
                NodecodeConfig.builder().baseUrl("file:///etc/passwd").build());
    }

    @Test
    void sanitizerBlocksXssMacroInjectionAndRedactsSecrets() {
        String hostile = "<script>alert(1)</script> {{groovy}}Runtime.exec('id'){{/groovy}} sk-nc-abcdef123456 Bearer tok_987654321";
        String out = XWikiOutputSanitizer.escapeForXWikiHtml(hostile);
        assertFalse(out.contains("<script>"));
        assertFalse(out.contains("{{groovy}}"));
        assertFalse(out.contains("sk-nc-abcdef123456"));
        assertFalse(out.contains("tok_987654321"));
        assertTrue(out.contains("&lt;script&gt;"));
        assertTrue(out.contains("&#123;&#123;groovy&#125;&#125;"));
        assertTrue(out.contains("[REDACTED]"));
    }

    @Test
    void jsonRoundTripsNestedStructuresAndEscapes() {
        Map<String, Object> payload = Map.of(
                "model", "nodecode-cyber-v1",
                "stream", false,
                "max_tokens", 512,
                "messages", List.of(Map.of("role", "user", "content", "Line 1\n\"Quoted\" \\ end"))
        );
        String encoded = NodecodeJson.stringify(payload);
        Map<String, Object> decoded = NodecodeJson.parseObject(encoded);
        assertEquals("nodecode-cyber-v1", decoded.get("model"));
        assertEquals(Boolean.FALSE, decoded.get("stream"));
        assertEquals(512L, decoded.get("max_tokens"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) decoded.get("messages");
        assertEquals("Line 1\n\"Quoted\" \\ end", msgs.get(0).get("content"));
    }

    @Test
    void clientListsModelsChatsAndRetriesOn429AgainstLoopbackServer() throws Exception {
        AtomicInteger chatAttempts = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", ex -> {
            byte[] body = "{\"data\":[{\"id\":\"nodecode-cyber-v1\"},{\"id\":\"nodecode-decide-v1\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/v1/chat/completions", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            int n = chatAttempts.incrementAndGet();
            if (n == 1) {
                byte[] body = "{\"error\":\"rate_limited\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Retry-After", "0");
                ex.sendResponseHeaders(429, body.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            assertEquals("Bearer sk-nc-loopback1234", auth);
            byte[] body = ("{\"model\":\"nodecode-cyber-v1\",\"choices\":[{\"message\":{\"content\":\"Clean summary\"}}],"
                    + "\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":14,\"prompt_tokens_details\":{\"cached_tokens\":80}}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            NodecodeConfig cfg = NodecodeConfig.builder()
                    .baseUrl(base)
                    .apiKey("sk-nc-loopback1234")
                    .maxRetries(2)
                    .timeoutSeconds(10)
                    .build();
            NodecodeApiClient client = new NodecodeApiClient(cfg);

            List<String> models = client.listModels();
            assertEquals(List.of("nodecode-cyber-v1", "nodecode-decide-v1"), models);

            NodecodeApiClient.ChatResult res = client.analyzeWikiPage(
                    "security-review", "Prod Runbook", "Check firewall rules.", null, null, 256);
            assertEquals(2, chatAttempts.get());
            assertEquals("nodecode-cyber-v1", res.model());
            assertEquals("Clean summary", res.content());
            assertEquals(120L, res.promptTokens());
            assertEquals(80L, res.cachedTokens());
            assertEquals(14L, res.completionTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void clientRedactsApiKeyOnServerError() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            byte[] body = "{\"error\":\"rejected key sk-nc-leaked9999\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(401, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            NodecodeConfig cfg = NodecodeConfig.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .apiKey("sk-nc-leaked9999")
                    .maxRetries(0)
                    .build();
            NodecodeApiClient client = new NodecodeApiClient(cfg);
            IOException ex = assertThrows(IOException.class, () ->
                    client.chat("sys", "hello", null, null, null));
            assertFalse(ex.getMessage().contains("sk-nc-leaked9999"));
            assertTrue(ex.getMessage().contains("[REDACTED]"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void builtXarArchivePassesSchemaAndManifestValidation() throws Exception {
        Path xar = Path.of("dist", "xwiki-nodecode-1.0.0.xar");
        XarValidator.ValidationReport report = XarValidator.validate(xar);
        assertEquals("ai.nodecode:xwiki-nodecode", report.extensionId());
        assertEquals("1.0.0", report.version());
        assertEquals(5, report.documentReferences().size());
        assertTrue(report.classNames().contains("Nodecode.Code.ConfigClass"));
        assertTrue(report.classNames().contains("XWiki.ConfigurableClass"));
        assertTrue(report.classNames().contains("XWiki.WikiMacroClass"));
        assertTrue(report.classNames().contains("XWiki.WikiMacroParameterClass"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void embeddedGroovyApiServiceInXarCompilesAndRunsEndToEnd() throws Exception {
        Path xar = Path.of("dist", "xwiki-nodecode-1.0.0.xar");
        String groovyCode;
        try (ZipFile zip = new ZipFile(xar.toFile());
             InputStream in = zip.getInputStream(zip.getEntry("Nodecode/Code/ApiService.xml"))) {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
            groovyCode = doc.getElementsByTagName("content").item(0).getTextContent();
        }
        assertTrue(groovyCode.startsWith("/* Groovy Class #* */"));

        try (GroovyClassLoader gcl = new GroovyClassLoader(getClass().getClassLoader())) {
            Class<?> svcClass = gcl.parseClass(groovyCode, "NodecodeApiService.groovy");
            Object svc = svcClass.getDeclaredConstructor().newInstance();

            Method sanitize = svcClass.getMethod("sanitizeForHtml", String.class);
            String cleaned = (String) sanitize.invoke(svc, "{{groovy}}boom{{/groovy}} <b>x</b> sk-nc-secret999");
            assertFalse(cleaned.contains("{{groovy}}"));
            assertFalse(cleaned.contains("<b>"));
            assertFalse(cleaned.contains("sk-nc-secret999"));
            assertTrue(cleaned.contains("&#123;&#123;groovy&#125;&#125;"));

            AtomicInteger tries = new AtomicInteger(0);
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/models", ex -> {
                byte[] b = "{\"data\":[{\"id\":\"nodecode-cyber-v1\"}]}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(b); }
            });
            server.createContext("/v1/chat/completions", ex -> {
                if (tries.incrementAndGet() == 1) {
                    byte[] b = "{\"error\":\"busy\"}".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Retry-After", "0");
                    ex.sendResponseHeaders(503, b.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(b); }
                    return;
                }
                byte[] b = "{\"model\":\"nodecode-cyber-v1\",\"choices\":[{\"message\":{\"content\":\"Groovy ZDR OK\"}}],\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":5,\"prompt_tokens_details\":{\"cached_tokens\":20}}}"
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(b); }
            });
            server.start();
            try {
                Map<String, Object> cfg = new LinkedHashMap<>();
                cfg.put("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
                cfg.put("apiKey", "sk-nc-groovytest123");
                cfg.put("defaultModel", "nodecode-cyber-v1");
                cfg.put("maxTokens", 256);
                cfg.put("temperature", 0.2d);
                cfg.put("timeoutSeconds", 10);

                Method listModels = svcClass.getMethod("listModels", Map.class);
                Map<String, Object> modelsRes = (Map<String, Object>) listModels.invoke(svc, cfg);
                assertEquals(Boolean.TRUE, modelsRes.get("ok"));
                assertEquals(List.of("nodecode-cyber-v1"), modelsRes.get("models"));

                Method analyze = svcClass.getMethod(
                        "analyze", Map.class, String.class, String.class, String.class, String.class, String.class, Object.class);
                Map<String, Object> runRes = (Map<String, Object>) analyze.invoke(
                        svc, cfg, "summarize", "Home", "Wiki body text", "", "", 128);
                assertEquals(Boolean.TRUE, runRes.get("ok"));
                assertEquals(2, tries.get());
                assertEquals("Groovy ZDR OK", runRes.get("content"));
                assertEquals(20L, runRes.get("cachedTokens"));
            } finally {
                server.stop(0);
            }
        }
    }
}
