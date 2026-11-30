package io.zeroharness.managedagents;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import io.zeroharness.managedagents.anthropic.AnthropicManagedAgents;
import io.zeroharness.managedagents.kimi.KimiManagedAgents;
import okhttp3.HttpUrl;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/** Selects a session protocol locally, without sending credentials to discover it. */
public final class ManagedAgents {
    public enum Provider { ANTHROPIC, KIMI, ZHIPU, ARK, BAILIAN, CATPAW, QODER, OPENAI, GOOGLE, MICROSOFT, AWS }

    private ManagedAgents() {}

    public static ManagedAgentClient connect(String endpoint, String apiKey) {
        return connect(null, endpoint, apiKey);
    }

    /** For a private gateway, explicitly name the protocol and supply its API base URL. */
    public static ManagedAgentClient connect(Provider provider, String endpoint, String apiKey) {
        HttpUrl url = baseUrl(endpoint);
        Provider official = officialProvider(url.host());
        if (official != null && provider != null && official != provider) {
            throw new IllegalArgumentException("Endpoint belongs to a different provider");
        }
        Provider selected = official != null ? official : provider;
        if (selected == null) throw new IllegalArgumentException("Unknown Managed Agent endpoint; specify the gateway protocol");
        if (selected != Provider.AWS && (apiKey == null || apiKey.isBlank())) throw new IllegalArgumentException("A Managed Agent API key is required");
        if (selected == Provider.AWS && apiKey != null && !apiKey.isBlank()) {
            throw new IllegalArgumentException("AWS uses IAM credentials from the AWS SDK credential chain");
        }
        String path = url.encodedPath().replaceAll("/+$", "");
        String root = url.newBuilder().encodedPath("/").build().toString();
        if (official != null) {
            String expected = switch (selected) {
                case ANTHROPIC, KIMI, CATPAW, OPENAI -> "/v1";
                case ZHIPU -> "/api/agent/managed/v1";
                case GOOGLE -> "/v1beta";
                case AWS -> "";
                case MICROSOFT -> {
                    if (!path.matches("/api/projects/[^/]+/agents/[^/]+/endpoint/protocols/openai")) {
                        throw new IllegalArgumentException("Expected an agent-scoped Foundry OpenAI protocol endpoint");
                    }
                    yield path;
                }
                case ARK -> "/api/v3";
                case QODER -> "/api/v1/cloud";
                case BAILIAN -> "/api/v1/agentstudio";
            };
            if (url.port() != 443 || !(path.isEmpty() || path.equals(expected)
                    || selected == Provider.ZHIPU && path.equals("/api/agent/managed"))) {
                throw new IllegalArgumentException("Expected the provider's Managed Agent API base URL");
            }
            path = expected;
        }
        // These clients append /v1 themselves. Other REST clients consume the complete API base.
        boolean appendsVersion = selected == Provider.KIMI || selected == Provider.ANTHROPIC;
        if (appendsVersion && path.endsWith("/v1")) path = path.substring(0, path.length() - 3);
        String base = root.substring(0, root.length() - 1) + path;
        return switch (selected) {
            case ANTHROPIC -> new AnthropicManagedAgents(AnthropicOkHttpClient.builder()
                    .apiKey(apiKey).baseUrl(base).timeout(Duration.ofSeconds(30)).build());
            case KIMI -> new KimiManagedAgents(URI.create(base), apiKey);
            case OPENAI, GOOGLE, MICROSOFT -> new NativeTextClient(selected, HttpUrl.get(base), apiKey);
            case AWS -> new AwsHarnessClient(HttpUrl.get(base));
            case BAILIAN, ARK, ZHIPU, CATPAW, QODER -> new RestSessionClient(selected, HttpUrl.get(base), apiKey);
        };
    }

    private static HttpUrl baseUrl(String endpoint) {
        try {
            URI uri = new URI(Objects.requireNonNull(endpoint, "endpoint"));
            String authority = uri.getRawAuthority();
            // Bailian workspace hosts contain underscores. URI.getHost() rejects those.
            if (authority != null && !authority.contains("@") && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && !authority.contains("%")
                    && uri.getRawPath().matches("(/[a-zA-Z0-9_-]+)*/?")) {
                HttpUrl url = HttpUrl.get(endpoint);
                boolean loopback = url.host().equals("127.0.0.1") || url.host().equals("localhost") || url.host().equals("::1");
                if (url.isHttps() || loopback) return url;
            }
        } catch (IllegalArgumentException | URISyntaxException ignored) {
            // A URL can accidentally include a credential. Do not echo its value.
        }
        throw new IllegalArgumentException("Expected an HTTPS API base URL without credentials, query or fragment");
    }

    private static Provider officialProvider(String host) {
        return switch (host.toLowerCase(Locale.ROOT)) {
            case "api.anthropic.com" -> Provider.ANTHROPIC;
            case "api.moonshot.cn" -> Provider.KIMI;
            case "api.catpaw.meituan.com" -> Provider.CATPAW;
            case "api.openai.com" -> Provider.OPENAI;
            case "generativelanguage.googleapis.com" -> Provider.GOOGLE;
            case "api.qoder.com" -> Provider.QODER;
            case "agent-api.bigmodel.cn" -> Provider.ZHIPU;
            case "ark.cn-beijing.volces.com" -> Provider.ARK;
            default -> {
                if (host.matches("[a-z0-9-]+\\.services\\.ai\\.azure\\.com")) yield Provider.MICROSOFT;
                if (host.matches("bedrock-agentcore\\.[a-z0-9-]+\\.amazonaws\\.com(\\.cn)?")) yield Provider.AWS;
                yield host.matches("ws[-_][a-z0-9-]+\\.cn-beijing\\.maas\\.aliyuncs\\.com") ? Provider.BAILIAN : null;
            }
        };
    }
}
