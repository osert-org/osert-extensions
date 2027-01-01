package org.osert.extensions.authorisation;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** A request the master's browser made: what is repeated for every account, with that account's session in place of the master's. */
final class Captured {

    final String method;
    final String url;
    final Map<String, String> headers;
    final byte[] body;

    Captured(String method, String url, Map<String, String> headers, byte[] body) {
        this.method = method == null || method.isBlank() ? "GET" : method;
        this.url = url;
        this.headers = headers == null ? Map.of() : headers;
        this.body = body == null ? new byte[0] : body;
    }

    /** The headers that carry a session or are set anew for each request. */
    private static final Set<String> LEFT_OUT = Set.of("cookie", "host", "content-length", "connection",
            "proxy-connection", "transfer-encoding", "accept-encoding");

    /** Whether the master sent this header with the request. */
    boolean has(String lowerName) {
        for (String name : headers.keySet()) if (lowerName.equalsIgnoreCase(name)) return true;
        return false;
    }

    HttpService service() {
        return HttpService.parse(url);
    }

    /** The path and query of the address. */
    String target() {
        try {
            URI u = URI.create(url);
            String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            return u.getRawQuery() == null ? path : path + "?" + u.getRawQuery();
        } catch (RuntimeException e) {
            return "/";
        }
    }

    /**
     * This request as one account would send it. Every header of the master's is kept, except those that carry the
     * session on this host: each of those is given the account's own value, or left out when the account has none. The
     * account's cookies are its browser's own. A header the master did not send is not added.
     *
     * @param session the names, in lower case, of the headers that carry the session on this host
     * @param own     the account's own value for such a header, or null
     */
    HttpMessage as(Set<String> session, java.util.function.Function<String, String> own, String cookies) {
        HttpService svc = service();
        StringBuilder head = new StringBuilder();
        head.append(clean(method)).append(' ').append(clean(target())).append(" HTTP/1.1\r\n");
        boolean usual = svc != null && svc.port() == (svc.secure() ? 443 : 80);
        head.append("Host: ").append(svc == null ? "" : svc.host() + (usual ? "" : ":" + svc.port())).append("\r\n");
        for (Map.Entry<String, String> h : headers.entrySet()) {
            String name = h.getKey();
            String lower = name.toLowerCase(Locale.ROOT);
            if (name.startsWith(":") || LEFT_OUT.contains(lower)) continue;
            String value = h.getValue();
            if (session.contains(lower)) {
                value = own.apply(lower);
                if (value == null || value.isBlank()) continue;
            }
            head.append(clean(name)).append(": ").append(clean(value)).append("\r\n");
        }
        if (cookies != null && !cookies.isBlank()) head.append("Cookie: ").append(clean(cookies)).append("\r\n");
        if (body.length > 0 || !Set.of("GET", "HEAD", "OPTIONS").contains(method.toUpperCase(Locale.ROOT)))
            head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("\r\n");
        return new HttpMessage(Bytes.concat(head.toString().getBytes(StandardCharsets.UTF_8), body));
    }

    /** A header's name or value on one line: a line break in what a page supplied must not start a header of its own. */
    private static String clean(String s) {
        return s == null ? "" : s.replace('\r', ' ').replace('\n', ' ');
    }

    /** The headers of a DevTools request, in their order. */
    static Map<String, String> headers(osertsuite.core.JsonValue object) {
        Map<String, String> out = new LinkedHashMap<>();
        if (object == null) return out;
        for (String name : object.keys()) {
            osertsuite.core.JsonValue v = object.get(name);
            if (v != null && v.asString() != null) out.put(name, v.asString());
        }
        return out;
    }
}
