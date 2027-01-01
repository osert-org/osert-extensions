package org.osert.extensions.authorisation;

import osertsuite.core.JsonValue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reading what a token says: the claims of a JSON Web Token, and when it ends. Nothing is verified; a token is only read. */
final class Tokens {

    private Tokens() {}

    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{5,}\\.eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*");

    /** The first JSON Web Token in {@code text}, or null. */
    static String find(String text) {
        if (text == null) return null;
        Matcher m = JWT.matcher(text);
        return m.find() ? m.group() : null;
    }

    /** The claims of a token or of an Authorization header's value, or null when it is not a JSON Web Token. */
    static JsonValue payload(String token) {
        String jwt = find(token);
        if (jwt == null) return null;
        try {
            String middle = jwt.split("\\.")[1];
            JsonValue v = JsonValue.parse(new String(Base64.getUrlDecoder().decode(middle), StandardCharsets.UTF_8));
            return v.isObject() ? v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Every claim by its path, nested ones with dots and list items with their number: {@code data.email}, {@code roles[0]}. */
    static Map<String, String> claims(String token) {
        Map<String, String> out = new LinkedHashMap<>();
        JsonValue p = payload(token);
        if (p != null) flatten(p, "", out, 0);
        return out;
    }

    private static void flatten(JsonValue v, String path, Map<String, String> out, int depth) {
        if (depth > 8 || out.size() > 200) return;
        if (v.isObject()) {
            for (String key : v.keys()) flatten(v.get(key), path.isEmpty() ? key : path + "." + key, out, depth + 1);
        } else if (v.isArray()) {
            int i = 0;
            for (JsonValue item : v.asArray()) flatten(item, path + "[" + i++ + "]", out, depth + 1);
        } else if (!path.isEmpty()) {
            String s = v.asString();
            out.put(path, s == null ? "null" : s);
        }
    }

    /** When the token ends, in seconds since 1970, or 0 when it does not say. */
    static long expiry(String token) {
        JsonValue p = payload(token);
        if (p == null) return 0;
        JsonValue exp = p.get("exp");
        return exp == null || !exp.isNumber() ? 0 : exp.asLong();
    }
}
