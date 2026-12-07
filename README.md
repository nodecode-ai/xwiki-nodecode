# Nodecode AI for XWiki

Zero Data Retention AI application and `{{nodecode}}` wiki macro for XWiki 15.10+, 16.x, and 17.x, powered by [Nodecode](https://nodecode.ai/) ([Cyber v1](https://nodecode.ai/cyber) and Decide v1).

Built by Foresight Labs (based in the EU). Prompts and wiki content are processed in memory with zero prompt logging and are never persisted to the wiki database.

## Features

- **Administration UI (`Administration -> Other -> Nodecode AI`)**: Configure API Base URL, API key (`PasswordClass` or server-side `NODECODE_API_KEY` environment variable), default model (`nodecode-cyber-v1` or `nodecode-decide-v1`), max tokens, temperature, HTTP timeout, and macro execution toggle.
- **Interactive Page Workbench (`Nodecode.WebHome`)**: Run admin-only CSRF-protected `/v1/models` connection tests and analyze wiki pages (summarize, security and privacy review, action items, clarity review, or custom instructions) while enforcing per-page XWiki `view` permissions.
- **Global `{{nodecode}}` Wiki Macro**: Embed on-demand page summaries or security reviews directly in XWiki pages with optional token and prompt-cache usage telemetry.
- **Hardened by default**: Enforces `https://` for all non-loopback endpoints, retries transient HTTP 429/5xx statuses, scrubs API keys and bearer tokens from errors, and escapes HTML plus XWiki 2.1 macro delimiters (`{{`, `}}`) so model output cannot trigger XSS or script execution.
- **Zero external JAR dependencies**: Uses the JVM's standard `java.net.http.HttpClient` and Groovy JSON included in XWiki.

## Installation

### Option 1: XWiki Extension Manager (Recommended)

1. Open **Administration -> Extensions -> Install Extensions** in XWiki.
2. Search for **Nodecode AI** (`ai.nodecode:xwiki-nodecode`).
3. Click **Install** (install as a user with Programming rights).

### Option 2: Manual XAR Import

1. Download `xwiki-nodecode-1.0.0.xar` from [GitHub Releases](https://github.com/nodecode-ai/xwiki-nodecode/releases) or build it locally with `python3 scripts/build-xar.py`.
2. Open **Administration -> Content -> Import**, upload the `.xar` file, and import all 5 pages.

## Configuration

1. Get an API key at [nodecode.ai](https://nodecode.ai/) (see [Cyber v1 documentation](https://nodecode.ai/docs/cyber) and [Zero Data Retention](https://nodecode.ai/zero-data-retention)).
2. Open **Administration -> Other -> Nodecode AI** and enter your API key, or export `NODECODE_API_KEY` on the XWiki JVM process.
3. Visit `Nodecode.WebHome` and click **Test API Connection (/v1/models)**.

## Macro Examples

```xwiki
{{nodecode task="summarize" page="Main.WebHome" /}}
```

```xwiki
{{nodecode task="security-review" model="nodecode-cyber-v1" showUsage="true"}}
Check this runbook for exposed credentials or open ports.
{{/nodecode}}
```

## Building and Testing

```bash
python3 scripts/build-xar.py
mvn test
```

## License

Apache License 2.0. See [LICENSE](LICENSE).
