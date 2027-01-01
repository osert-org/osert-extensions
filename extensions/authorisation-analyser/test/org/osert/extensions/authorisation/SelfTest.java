package org.osert.extensions.authorisation;

import osertsuite.core.HttpMessage;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Checks of the parts that need no browser. Run by tools/test.sh; not part of the built extension. */
public final class SelfTest {

    private static int failed;
    private static int passed;

    private static void check(boolean ok, String what) {
        if (ok) passed++; else { failed++; System.out.println("FAILED: " + what); }
    }

    private static String jwt(String payload) {
        Base64.Encoder e = Base64.getUrlEncoder().withoutPadding();
        return e.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + e.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".c2ln";
    }

    public static void main(String[] args) {
        // Tokens
        String token = jwt("{\"sub\":\"7\",\"data\":{\"email\":\"amy@bank.test\"},\"roles\":[\"user\",\"audit\"],\"exp\":1900000000}");
        Map<String, String> claims = Tokens.claims("Bearer " + token);
        check("7".equals(claims.get("sub")), "a claim is read");
        check("amy@bank.test".equals(claims.get("data.email")), "a nested claim has a dotted path");
        check("audit".equals(claims.get("roles[1]")), "a list item has its number");
        check(Tokens.expiry(token) == 1900000000L, "the expiry is read");
        check(Tokens.claims("Basic dXNlcjpwYXNz").isEmpty(), "a header that is no token has no claims");
        check(Tokens.claims("eyJhbGciOiJIUzI1NiJ9.bm90IGpzb24.x").isEmpty(), "a token whose middle is not JSON has no claims");
        check(Tokens.expiry(null) == 0 && Tokens.find(null) == null, "nothing is read from nothing");

        // Verdict
        byte[] a = "0123456789".repeat(10).getBytes(StandardCharsets.UTF_8);
        byte[] near = "0123456789".repeat(10).replace('0', 'x').substring(0, 97).getBytes(StandardCharsets.UTF_8);
        byte[] far = "denied".getBytes(StandardCharsets.UTF_8);
        check(Verdict.compare(200, a, 200, a.clone()) == Verdict.SAME, "the same status and body is Same");
        check(Verdict.compare(200, a, 200, near) == Verdict.SIMILAR, "the same status and a slightly different body is Similar");
        check(Verdict.compare(200, a, 200, far) == Verdict.SIMILAR, "the same status and a very different body is still Similar: the account was not refused");
        check(Verdict.compare(200, a, 403, a) == Verdict.DIFFERENT, "another status is Different");
        check(Verdict.compare(0, a, 200, a) == Verdict.NONE && Verdict.compare(200, a, 0, a) == Verdict.NONE, "no response on either side is N/A");

        // Captured
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(":authority", "bank.test");
        headers.put("Accept", "application/json");
        headers.put("Cookie", "sid=master");
        headers.put("authorization", "Bearer master");
        headers.put("X-Note", "a\r\nInjected: yes");
        Captured c = new Captured("POST", "https://bank.test:8443/api/users?id=3", headers, "{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        headers.put("X-Api-Key", "master-key");
        headers.put("X-Trace", "master-trace");
        Map<String, String> own = Map.of("authorization", "Bearer other", "x-api-key", "other-key");
        HttpMessage m = c.as(java.util.Set.of("authorization", "x-api-key", "x-missing"), own::get, "sid=other");
        check("POST /api/users?id=3 HTTP/1.1".equals(m.startLine()), "the request line: " + m.startLine());
        check("bank.test:8443".equals(m.header("Host")), "the host with its port");
        check("Bearer other".equals(m.header("authorization")) && "sid=other".equals(m.header("Cookie")), "the account's own token and cookies");
        check("other-key".equals(m.header("X-Api-Key")), "a session header chosen for the host carries the account's own value");
        check("master-trace".equals(m.header("X-Trace")), "a header that is not a session header is kept as the master sent it");
        check(!m.headerText().contains("Bearer master") && !m.headerText().contains("sid=master") && !m.headerText().contains("master-key"), "none of the master's session is sent");
        check(m.header("Injected") == null, "a line break in a header's value starts no header");
        check("7".equals(m.header("Content-Length")) && "{\"a\":1}".equals(m.bodyText()), "the body and its length");
        HttpMessage none = c.as(java.util.Set.of("authorization", "x-api-key"), name -> null, "");
        check(none.header("authorization") == null && none.header("X-Api-Key") == null && none.header("Cookie") == null, "an account with no value for a session header sends none");
        HttpMessage bare = new Captured("GET", "http://bank.test/", Map.of(), null).as(java.util.Set.of("authorization"), name -> "Bearer other", "");
        check(bare.header("Authorization") == null && bare.header("authorization") == null && bare.header("Content-Length") == null, "a header the master did not send is not added");
        check("bank.test".equals(bare.header("Host")) && "GET / HTTP/1.1".equals(bare.startLine()), "the usual port is left out");

        // Cookies
        osertsuite.core.JsonValue jar = osertsuite.core.JsonValue.parse("[{\"name\":\"sid\",\"value\":\"1\",\"domain\":\"app.bank.test\",\"path\":\"/\",\"secure\":false,\"expires\":-1},"
                + "{\"name\":\"wide\",\"value\":\"2\",\"domain\":\".bank.test\",\"path\":\"/\",\"secure\":true,\"expires\":-1},"
                + "{\"name\":\"deep\",\"value\":\"3\",\"domain\":\"app.bank.test\",\"path\":\"/admin\",\"secure\":false,\"expires\":-1},"
                + "{\"name\":\"old\",\"value\":\"4\",\"domain\":\"app.bank.test\",\"path\":\"/\",\"secure\":false,\"expires\":1000},"
                + "{\"name\":\"other\",\"value\":\"5\",\"domain\":\"evil.test\",\"path\":\"/\",\"secure\":false,\"expires\":-1}]");
        check("deep=3; sid=1; wide=2".equals(Account.cookieHeader(jar, "https://app.bank.test/admin/users")), "cookies for a page under /admin over HTTPS: " + Account.cookieHeader(jar, "https://app.bank.test/admin/users"));
        check("sid=1".equals(Account.cookieHeader(jar, "http://app.bank.test/administrator")), "no secure cookie over HTTP, and /admin is not a prefix of /administrator: " + Account.cookieHeader(jar, "http://app.bank.test/administrator"));
        check("wide=2".equals(Account.cookieHeader(jar, "https://api.bank.test/")), "a domain cookie goes to a host under it");
        check("".equals(Account.cookieHeader(jar, "https://notbank.test/")) && "".equals(Account.cookieHeader(jar, "https://xbank.test/")), "and to no other host");

        // Hosts
        check(Engine.hosts(" https://App.Bank.test:8443/x  api.bank.test, *.bank.test api.bank.test ").equals(List.of("app.bank.test", "api.bank.test", "*.bank.test")), "hosts as typed: " + Engine.hosts(" https://App.Bank.test:8443/x  api.bank.test, *.bank.test api.bank.test "));

        // Export
        check("\"'=1+1\"".equals(Export.field("=1+1")) && "\"a\"\"b\"".equals(Export.field("a\"b")), "a spreadsheet value cannot be a formula");
        check("&lt;script&gt;&quot;&#39;&amp;".equals(Export.esc("<script>\"'&")), "page text cannot start a tag");

        Account first = new Account("paaaaaaaaaaaa", "Admin <b>");
        first.master = true;
        Account second = new Account("pbbbbbbbbbbbb", "=User");
        Engine.Row row = new Engine.Row(1, new Captured("GET", "https://bank.test/admin?q=<x>", Map.of(), null));
        Engine.Cell base = new Engine.Cell();
        base.verdict = Verdict.BASELINE; base.status = 200; base.length = 5;
        base.request = row.request.as(java.util.Set.of(), name -> null, "sid=1");
        base.response = new HttpMessage("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n<b>hi".getBytes(StandardCharsets.UTF_8));
        Engine.Cell other = new Engine.Cell();
        other.verdict = Verdict.SAME; other.status = 200; other.length = 5; other.identity = "amy";
        row.cells.put(first.id, base);
        row.cells.put(second.id, other);
        String page = Export.html(List.of(first, second), List.of(row));
        check(page.contains("Admin &lt;b&gt; (master)") && page.contains("admin?q=&lt;x&gt;") && page.contains("&lt;b&gt;hi") && !page.contains("<b>hi") && !page.contains("<script"),
                "the report carries names, addresses and responses as text, and no script");
        check(page.contains("class=\"same\"><a href=\"#r1-1\">Same 200 5</a>") && page.contains("<section id=\"r1-1\">"), "each cell opens its own request and response");
        String sheet = Export.csv(List.of(first, second), List.of(row));
        check(sheet.contains("\"'=User\"") && sheet.contains("\"Baseline 200 5\",\"Same 200 5\""), "the spreadsheet: " + sheet);
        osertsuite.core.JsonValue data = osertsuite.core.JsonValue.parse(Export.json(List.of(first, second), List.of(row)));
        check(data.get("requests").at(0).get("results").at(1).get("identity").asString().equals("amy") && data.get("accounts").at(0).get("master").asBoolean(), "the data reads back");

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
