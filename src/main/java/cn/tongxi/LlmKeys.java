package cn.tongxi;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Per-request model credentials supplied by the visitor's own browser.
 *
 * The key lives in the page's localStorage and travels in request headers; the server only
 * forwards it to the model provider for the lifetime of one request. It is never written to
 * disk, never merged into ApiSettings, and never logged — so one deployment can serve many
 * visitors without the owner paying for everyone else's tokens.
 */
final class LlmKeys {
    record Override(String key, String baseUrl, String model, String mode) {}

    static final String HEADER_KEY = "X-LLM-Key";
    static final String HEADER_BASE = "X-LLM-Base";
    static final String HEADER_MODEL = "X-LLM-Model";
    static final String HEADER_MODE = "X-LLM-Mode";

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Set<String> LOCAL_NAMES = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    private static final ThreadLocal<Override> CURRENT = new ThreadLocal<>();

    private LlmKeys() {}

    static Override parse(String key, String base, String model, String mode) {
        String k = key == null ? "" : key.strip();
        if (k.length() > 2048 || k.chars().anyMatch(Character::isWhitespace) || k.chars().anyMatch(Character::isISOControl))
            throw SessionService.error(400, "密钥格式无效：不应包含空格或换行");

        String m = mode == null ? "" : mode.strip().toLowerCase(Locale.ROOT);
        if (!m.isEmpty() && !Set.of("ai", "local", "demo").contains(m)) throw SessionService.error(400, "生成模式只能是 ai、local 或 demo");
        if ("local".equals(m)) return new Override("", "", "", "local");
        if (k.isEmpty() && "ai".equals(m)) return new Override("", "", "", "ai");
        if (k.isEmpty() && !"demo".equals(m)) return null;

        String b = base == null ? "" : base.strip().replaceAll("/+$", "");
        if (!b.isEmpty()) validateBase(b);

        String mm = model == null ? "" : model.strip();
        if (mm.length() > 150 || mm.chars().anyMatch(Character::isISOControl))
            throw SessionService.error(400, "模型名称无效");

        return new Override(k, b, mm, m.isEmpty() ? "ai" : m);
    }

    /**
     * Header-supplied endpoints must be public HTTPS endpoints. Allowing plain HTTP or a private
     * address here would let a visitor aim the server's outbound request at the VPC (database,
     * metadata service) — a classic SSRF. Local desktop use keeps its loopback allowance through
     * the settings file, not through this header path.
     */
    private static void validateBase(String base) {
        URI uri;
        try {
            uri = URI.create(base);
        } catch (Exception e) {
            throw SessionService.error(400, "接口地址格式无效");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean ok = "https".equals(uri.getScheme())
                && !host.isEmpty()
                && uri.getUserInfo() == null
                && uri.getQuery() == null
                && uri.getFragment() == null
                && !base.endsWith("/chat/completions")
                && !internalHost(host);
        if (!ok) throw SessionService.error(400, "接口地址须为公网 HTTPS 基础地址，不要附加 /chat/completions 或指向内网地址");
    }

    /** Also used by the instance-level settings page, so both paths reject the same ranges. */
    static boolean internalHost(String host) {
        if (LOCAL_NAMES.contains(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")) return true;
        if (host.startsWith("[") || host.contains(":")) return true; // IPv6 literal: keep the allow-list simple
        if (!IPV4.matcher(host).matches()) return false;
        String[] parts = host.split("\\.");
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            try { n[i] = Integer.parseInt(parts[i]); } catch (NumberFormatException e) { return true; }
            if (n[i] < 0 || n[i] > 255) return true;
        }
        return n[0] == 10
                || n[0] == 127
                || n[0] == 0
                || (n[0] == 172 && n[1] >= 16 && n[1] <= 31)
                || (n[0] == 192 && n[1] == 168)
                || (n[0] == 169 && n[1] == 254)
                || (n[0] == 100 && n[1] >= 64 && n[1] <= 127);
    }

    static void set(Override override) {
        if (override == null) CURRENT.remove();
        else CURRENT.set(override);
    }

    static void clear() {
        CURRENT.remove();
    }

    /** True when this request actually carries a usable key (used to relax the local-only test guard). */
    static boolean active() {
        Override o = CURRENT.get();
        return o != null && !o.key().isBlank();
    }

    /** Visitor settings win; otherwise the instance configuration (usually key-less) applies. */
    static ApiSettings.Snapshot apply(ApiSettings.Snapshot base) {
        Override o = CURRENT.get();
        if (o == null) return base;
        if ("local".equals(o.mode())) return new ApiSettings.Snapshot("local",base.baseUrl(),LocalModel.NAME,"",base.timeout(),java.util.Map.of());
        String baseUrl = o.baseUrl() == null || o.baseUrl().isBlank() ? base.baseUrl() : o.baseUrl();
        String model = o.model() == null || o.model().isBlank() ? base.model() : o.model();
        if ("demo".equals(o.mode())) return new ApiSettings.Snapshot("demo", baseUrl, model, o.key(), base.timeout(), base.models());
        if (o.key().isBlank()) return new ApiSettings.Snapshot("ai",base.baseUrl(),base.model(),"ai".equals(base.mode())?base.key():"",base.timeout(),base.models());
        return new ApiSettings.Snapshot("ai", baseUrl, model, o.key(), base.timeout(), base.models());
    }
}
