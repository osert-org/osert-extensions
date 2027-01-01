package org.osert.extensions.authorisation;

import osertsuite.core.BrowserSession;
import osertsuite.core.Json;
import osertsuite.core.JsonValue;
import osertsuite.core.SuiteContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One test account: a browser of its own, in which the tester logs the account in, and what that browser's session is
 * at this moment. Its cookies are read from the browser when they are needed and its Authorization header is the one
 * its pages sent last, so a session the application renews stays the one that is used.
 */
final class Account {

    /** Told what an account's browser does. Called on the connection's event thread. */
    interface Watcher {
        /** A page of this account's browser is about to send a request. */
        void request(Account from, Captured request, String kind);
        /** The account's page went to another address. */
        void navigated(Account account, String url);
        /** Something shown about the account has changed. */
        void changed(Account account);
        /** The account's browser sent a request to this address with headers of these names. */
        void seen(Account from, String url, java.util.Collection<String> headerNames, boolean request);
    }

    /** Shown each picture of the account's page as the browser draws it. Called on the connection's event thread. */
    interface Screen {
        void frame(java.awt.image.BufferedImage image);
    }

    /** The folder name of the account's profile: letters and digits only, made by this extension. */
    final String id;
    volatile String name;
    volatile boolean master;
    volatile String identity = "";
    volatile String url = "";
    /** Whether the tester gave the account its name; such a name is shown in place of the identity. */
    volatile boolean renamed;
    /** Whether the browser has a window of its own; without one it is seen only in the extension's tab. */
    volatile boolean window;
    /** The outcome of the latest request repeated for this account, for its pane's heading. */
    volatile Engine.Cell latest;
    private volatile Screen screen;
    private volatile int width = 1000;
    private volatile int height = 700;
    private final java.util.concurrent.ExecutorService input = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "authorisation-analyser-input");
        t.setDaemon(true);
        return t;
    });

    private volatile String sent;     // the Authorization header its pages sent last
    private volatile String stored;   // a token found in the page's storage
    private volatile BrowserSession browser;
    private volatile Cdp cdp;
    private volatile String page = "";
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> topFrames = new ConcurrentHashMap<>();
    private final Map<String, String> targets = new ConcurrentHashMap<>();   // a page's target, to its session
    private final Map<String, String> at = new ConcurrentHashMap<>();        // each page's address, by its session
    private volatile Watcher watcher;
    /** What this account's own browser sent last to each host, header by header (names in lower case). */
    private final Map<String, Map<String, String>> sentByHost = new ConcurrentHashMap<>();
    /** The address of each request lately begun, and the wire headers that came before their request was known. */
    private final Map<String, String> addresses = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 600; }
    });
    private final Map<String, JsonValue> early = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;
        @Override protected boolean removeEldestEntry(Map.Entry<String, JsonValue> e) { return size() > 200; }
    });

    Account(String id, String name) {
        this.id = id;
        this.name = name;
    }

    /** What the account is called on screen: the name the tester gave it, else who its session says it is, else its number. */
    String label() {
        return renamed || identity.isBlank() ? name : identity;
    }

    boolean open() {
        BrowserSession b = browser;
        Cdp c = cdp;
        return b != null && b.running() && c != null && !c.closed();
    }

    /** Start the account's browser on its profile under {@code root} and begin to watch it. Takes a few seconds. */
    void start(SuiteContext ctx, Path root, String startUrl, Watcher w) throws IOException {
        if (open()) return;
        close();
        this.watcher = w;
        BrowserSession b = ctx.openBrowser(root.resolve(id), startUrl, window);
        try {
            Cdp c = Cdp.connect(b.debugAddress(), this::event);
            this.browser = b;
            this.cdp = c;
            c.call("", "Target.setAutoAttach", ATTACH);
            c.call("", "Target.setDiscoverTargets", "{\"discover\":true}");
        } catch (IOException e) {
            b.close();
            throw e;
        }
    }

    void close() {
        Cdp c = cdp;
        BrowserSession b = browser;
        cdp = null;
        browser = null;
        sessions.clear();
        topFrames.clear();
        targets.clear();
        at.clear();
        page = "";
        if (c != null) c.close();
        if (b != null) b.close();
    }

    /**
     * Every page, frame and worker the browser opens is held until it is watched, then let go: a page opened in a new
     * tab would otherwise have sent its first requests before they could be seen.
     */
    private static final String ATTACH = "{\"autoAttach\":true,\"waitForDebuggerOnStart\":true,\"flatten\":true}";

    private static final Set<String> WATCHED = Set.of("page", "iframe", "worker", "service_worker", "shared_worker");
    private static final Set<String> REPEATED = Set.of("Document", "XHR", "Fetch");

    private void event(String session, String method, JsonValue p) {
        Cdp c = cdp;
        Watcher w = watcher;
        if (c == null) return;
        switch (method) {
            case "Target.attachedToTarget" -> {
                // A page that has just been made is held until it is let go, and answers nothing while it is held. So nothing here
                // waits for an answer: the commands are sent in their order, the page is let go, and what must be read from it is read after.
                JsonValue info = p.get("targetInfo");
                String sid = text(p.get("sessionId"));
                String type = info == null ? "" : text(info.get("type"));
                if (sid.isEmpty()) return;
                if (!WATCHED.contains(type)) {
                    c.post(sid, "Runtime.runIfWaitingForDebugger", null);
                    return;
                }
                sessions.put(sid, type);
                if ("page".equals(type)) targets.put(text(info.get("targetId")), sid);
                c.post(sid, "Network.enable", null);
                if ("page".equals(type)) {
                    c.post(sid, "Page.enable", null);
                    c.post(sid, "Target.setAutoAttach", ATTACH);
                    if (!window) show(c, sid);
                    page = sid;
                }
                c.post(sid, "Runtime.runIfWaitingForDebugger", null);
                if (!"page".equals(type)) return;
                String first = text(info.get("url"));
                aside(() -> {
                    // Where the page is now: what the browser said on attaching may be an address it has since left.
                    String at = first;
                    try {
                        JsonValue tree = c.call(sid, "Page.getFrameTree", null).get("frameTree");
                        JsonValue frame = tree == null ? null : tree.get("frame");
                        if (frame != null) {
                            topFrames.put(sid, text(frame.get("id")));
                            if (!text(frame.get("url")).isEmpty()) at = text(frame.get("url"));
                        }
                    } catch (IOException ignored) {
                        // The address given on attaching stands.
                    }
                    Watcher now = watcher;
                    if (at.startsWith("http://") || at.startsWith("https://")) moved(sid, at, now);
                    else if (now != null) now.changed(this);
                });
            }
            case "Target.targetInfoChanged" -> {
                // The browser's own word on where each page is: it is told of every move, also of one made before the page was watched.
                JsonValue info = p.get("targetInfo");
                if (info == null || !"page".equals(text(info.get("type")))) return;
                String sid = targets.get(text(info.get("targetId")));
                String to = text(info.get("url"));
                if (sid != null && (to.startsWith("http://") || to.startsWith("https://"))) moved(sid, to, w);
            }
            case "Target.detachedFromTarget" -> {
                String sid = text(p.get("sessionId"));
                sessions.remove(sid);
                topFrames.remove(sid);
                at.remove(sid);
                targets.values().remove(sid);
                if (sid.equals(page)) {
                    page = "";
                    for (Map.Entry<String, String> s : sessions.entrySet()) if ("page".equals(s.getValue())) page = s.getKey();
                }
            }
            case "Page.screencastFrame" -> {
                c.post(session, "Page.screencastFrameAck", "{\"sessionId\":" + (p.get("sessionId") == null ? 0 : p.get("sessionId").asInt()) + "}");
                Screen to = screen;
                if (to == null || !session.equals(page)) return;
                try {
                    byte[] jpeg = java.util.Base64.getDecoder().decode(text(p.get("data")));
                    java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
                    if (image != null) to.frame(image);
                } catch (java.io.IOException | RuntimeException ignored) {
                    // A picture that cannot be read is left out; the next one follows.
                }
            }
            case "Network.requestWillBeSentExtraInfo" -> {
                // The headers as they went on the wire, the browser's own additions included. They may come before the request itself.
                String id = text(p.get("requestId"));
                String address = addresses.get(id);
                if (address != null) sentTo(address, p.get("headers"), w, false);
                else if (p.get("headers") != null) early.put(id, p.get("headers"));
            }
            case "Network.requestWillBeSent" -> {
                JsonValue request = p.get("request");
                if (request == null) return;
                String sentAddress = text(request.get("url"));
                String id = text(p.get("requestId"));
                addresses.put(id, sentAddress);
                sentTo(sentAddress, request.get("headers"), w, true);
                JsonValue wire = early.remove(id);
                if (wire != null) sentTo(sentAddress, wire, w, false);
                String kind = text(p.get("type"));
                if (w == null || !master || !REPEATED.contains(kind)) return;
                String address = text(request.get("url"));
                if (!address.startsWith("http://") && !address.startsWith("https://")) return;
                JsonValue data = request.get("postData");
                JsonValue has = request.get("hasPostData");
                String verb = text(request.get("method"));
                Map<String, String> sentHeaders = Captured.headers(request.get("headers"));
                if (data != null && data.asString() != null) {
                    w.request(this, new Captured(verb, address, sentHeaders, data.asString().getBytes(StandardCharsets.UTF_8)), kind);
                } else if (has != null && has.asBoolean()) {
                    // The body is asked for apart from the events, so that a slow answer holds up nothing that follows.
                    String requestId = text(p.get("requestId"));
                    aside(() -> {
                        try {
                            JsonValue got = c.call(session, "Network.getRequestPostData", "{\"requestId\":" + Json.quote(requestId) + "}");
                            w.request(this, new Captured(verb, address, sentHeaders, text(got.get("postData")).getBytes(StandardCharsets.UTF_8)), kind);
                        } catch (IOException e) {
                            // A body that cannot be read is not repeated as an empty one.
                        }
                    });
                } else {
                    w.request(this, new Captured(verb, address, sentHeaders, new byte[0]), kind);
                }
            }
            case "Page.frameNavigated" -> {
                JsonValue frame = p.get("frame");
                if (frame == null || frame.get("parentId") != null || !"page".equals(sessions.get(session))) return;
                topFrames.put(session, text(frame.get("id")));
                moved(session, text(frame.get("url")), w);
            }
            case "Page.navigatedWithinDocument" -> {
                if (text(p.get("frameId")).equals(topFrames.get(session))) moved(session, text(p.get("url")), w);
            }
            default -> { }
        }
    }

    private void moved(String session, String to, Watcher w) {
        if (to.isEmpty() || to.equals(at.put(session, to))) return;   // told twice of one move: once is enough
        page = session;
        url = to;
        if (w != null) {
            w.navigated(this, to);
            w.changed(this);
        }
    }

    /** Remember what the account's browser sent to a host, so that a repeated request can carry this account's own values. */
    private void sentTo(String address, JsonValue headers, Watcher w, boolean request) {
        if (headers == null) return;
        String host = host(address);
        if (host.isEmpty()) return;
        Map<String, String> last = sentByHost.computeIfAbsent(host, h -> new ConcurrentHashMap<>());
        List<String> names = new ArrayList<>();
        for (String name : headers.keys()) {
            if (name.startsWith(":")) continue;
            String value = text(headers.get(name));
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            names.add(name);
            if (value.length() > 16_384 || (last.size() >= 120 && !last.containsKey(lower))) continue;
            last.put(lower, value);
            if ("authorization".equals(lower) && !value.isBlank() && !value.equals(sent)) {
                sent = value;
                if (w != null) w.changed(this);
            }
        }
        if (w != null) w.seen(this, address, names, request);
    }

    /** The value this account's browser sent last to a host for a header, exactly as sent, or null. */
    String sent(String host, String lowerName) {
        Map<String, String> last = sentByHost.get(host);
        return last == null ? null : last.get(lowerName);
    }

    /**
     * Where an address is served from, as the site map names it: the scheme, the host, and the port when it is not the
     * scheme's usual one. {@code http://127.0.0.1:8000}, {@code https://example.org}. Empty for what is not a web address.
     */
    static String host(String address) {
        try {
            java.net.URI u = java.net.URI.create(address.trim());
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (scheme.equals("ws")) scheme = "http";
            if (scheme.equals("wss")) scheme = "https";
            if (u.getHost() == null || !(scheme.equals("http") || scheme.equals("https"))) return "";
            int port = u.getPort();
            boolean usual = port < 0 || port == (scheme.equals("https") ? 443 : 80);
            return scheme + "://" + u.getHost().toLowerCase(java.util.Locale.ROOT) + (usual ? "" : ":" + port);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** What the tester typed as a place to test, as the site map would name it: a scheme is taken as http when none is given. */
    static String typed(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return "";
        return host(t.contains("://") ? t : "http://" + t);
    }

    /**
     * The value this account's own browser sent last to a host for a header, or null when it has sent none. For the
     * Authorization header, a token found in the page's storage stands in when none has been sent yet, or when the one
     * sent has ended and the stored one is later.
     */
    String own(String host, String lowerName) {
        Map<String, String> last = sentByHost.get(host);
        String value = last == null ? null : last.get(lowerName);
        if (!"authorization".equals(lowerName)) return value;
        String held = stored;
        if (value == null) return held;
        if (held == null) return value;
        long ends = Tokens.expiry(value);
        return ends > 0 && ends < System.currentTimeMillis() / 1000 && Tokens.expiry(held) > ends ? held : value;
    }

    // ---- the page as it is seen and used in the extension's tab

    void screen(Screen s) {
        this.screen = s;
    }

    /** Give a page the size of its pane and have the browser send its picture whenever it changes. */
    private void show(Cdp c, String sid) {
        int w = width;
        int h = height;
        c.post(sid, "Emulation.setDeviceMetricsOverride", "{\"width\":" + w + ",\"height\":" + h + ",\"deviceScaleFactor\":1,\"mobile\":false}");
        c.post(sid, "Emulation.setFocusEmulationEnabled", "{\"enabled\":true}");
        c.post(sid, "Page.stopScreencast", null);
        c.post(sid, "Page.startScreencast", "{\"format\":\"jpeg\",\"quality\":80,\"maxWidth\":" + w + ",\"maxHeight\":" + h + ",\"everyNthFrame\":1}");
    }

    /** The pane has this size now: the page is laid out for it. */
    void size(int w, int h) {
        if (w < 200 || h < 150 || (w == width && h == height)) return;
        width = w;
        height = h;
        later(() -> {
            Cdp c = cdp;
            if (c == null || window) return;
            for (Map.Entry<String, String> s : sessions.entrySet()) if ("page".equals(s.getValue())) show(c, s.getKey());
        });
    }

    /** What is read from the browser and may be slow to come: done apart, so that neither the events nor the mouse and keyboard wait for it. */
    private final java.util.concurrent.ExecutorService reading = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "authorisation-analyser-read");
        t.setDaemon(true);
        return t;
    });

    private void aside(Runnable r) {
        try {
            reading.execute(() -> {
                try { r.run(); } catch (RuntimeException ignored) { /* the page has gone */ }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Closed for good.
        }
    }

    private void later(Runnable r) {
        try {
            input.execute(() -> {
                try { r.run(); } catch (RuntimeException ignored) { /* the page has gone */ }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Closed for good.
        }
    }

    private void toPage(String method, String params) {
        later(() -> {
            Cdp c = cdp;
            String sid = page;
            if (c != null && !sid.isEmpty()) c.post(sid, method, params);
        });
    }

    private final java.util.concurrent.atomic.AtomicReference<String> move = new java.util.concurrent.atomic.AtomicReference<>();

    /** A move of the mouse. Only the latest is sent: a hand moves the mouse faster than each place needs telling. */
    private void moved(String params) {
        if (move.getAndSet(params) != null) return;   // one is waiting to go: it now carries the newer place
        later(() -> {
            String latest = move.getAndSet(null);
            Cdp c = cdp;
            String sid = page;
            if (latest != null && c != null && !sid.isEmpty()) c.post(sid, "Input.dispatchMouseEvent", latest);
        });
    }

    /** A mouse press, release or move at a place in the page. {@code button} is none, left, middle or right. */
    void mouse(String type, int x, int y, String button, int held, int clicks, int modifiers) {
        String params = "{\"type\":" + Json.quote(type) + ",\"x\":" + x + ",\"y\":" + y + ",\"button\":" + Json.quote(button)
                + ",\"buttons\":" + held + ",\"clickCount\":" + clicks + ",\"modifiers\":" + modifiers + "}";
        if ("mouseMoved".equals(type)) moved(params);
        else toPage("Input.dispatchMouseEvent", params);
    }

    void wheel(int x, int y, int dx, int dy, int modifiers) {
        toPage("Input.dispatchMouseEvent", "{\"type\":\"mouseWheel\",\"x\":" + x + ",\"y\":" + y + ",\"deltaX\":" + dx + ",\"deltaY\":" + dy
                + ",\"modifiers\":" + modifiers + "}");
    }

    /** A key going down or up. {@code text} is what it types, or empty; {@code command} an editing command such as selectAll, or empty. */
    void key(boolean down, String key, String code, int virtualKey, String text, int modifiers, String command) {
        String type = !down ? "keyUp" : text.isEmpty() ? "rawKeyDown" : "keyDown";
        StringBuilder p = new StringBuilder("{\"type\":\"").append(type).append("\",\"key\":").append(Json.quote(key)).append(",\"code\":").append(Json.quote(code))
                .append(",\"windowsVirtualKeyCode\":").append(virtualKey).append(",\"nativeVirtualKeyCode\":").append(virtualKey).append(",\"modifiers\":").append(modifiers);
        if (down && !text.isEmpty()) p.append(",\"text\":").append(Json.quote(text)).append(",\"unmodifiedText\":").append(Json.quote(text));
        if (down && !command.isEmpty()) p.append(",\"commands\":[").append(Json.quote(command)).append("]");
        toPage("Input.dispatchKeyEvent", p.append('}').toString());
    }

    /** Put text into the page where its cursor is, as a paste does. */
    void type(String text) {
        if (text != null && !text.isEmpty()) toPage("Input.insertText", "{\"text\":" + Json.quote(text) + "}");
    }

    /** What is selected in the page, handed to {@code then}; for a copy. */
    void selection(java.util.function.Consumer<String> then) {
        later(() -> {
            Cdp c = cdp;
            String sid = page;
            if (c == null || sid.isEmpty()) return;
            try {
                JsonValue got = c.call(sid, "Runtime.evaluate", "{\"expression\":\"(function(){var e=document.activeElement;"
                        + "if(e&&typeof e.selectionStart==='number'&&e.type!=='password')return e.value.substring(e.selectionStart,e.selectionEnd);"
                        + "return String(window.getSelection());})()\",\"returnByValue\":true}");
                JsonValue result = got.get("result");
                String value = result == null ? "" : text(result.get("value"));
                if (!value.isEmpty()) then.accept(value);
            } catch (IOException ignored) {
                // Nothing to copy.
            }
        });
    }

    /** Go back or forward in the page's history, or load it again. */
    void history(int step) {
        later(() -> {
            Cdp c = cdp;
            String sid = page;
            if (c == null || sid.isEmpty()) return;
            if (step == 0) { c.tell(sid, "Page.reload", null); return; }
            try {
                JsonValue h = c.call(sid, "Page.getNavigationHistory", null);
                int at = h.get("currentIndex").asInt() + step;
                JsonValue entry = h.get("entries").at(at);
                if (entry != null) c.tell(sid, "Page.navigateToHistoryEntry", "{\"entryId\":" + entry.get("id").asInt() + "}");
            } catch (IOException | RuntimeException ignored) {
                // No such entry.
            }
        });
    }

    private static String text(JsonValue v) {
        String s = v == null ? null : v.asString();
        return s == null ? "" : s;
    }

    /**
     * The Authorization header this account sends now: the one its pages sent last, or, when that is a token that has
     * ended and the page's storage holds a later one, that one.
     */
    String authorization() {
        String s = sent;
        String held = stored;
        if (s == null) return held;
        if (held == null) return s;
        long now = System.currentTimeMillis() / 1000;
        long ends = Tokens.expiry(s);
        return ends > 0 && ends < now && Tokens.expiry(held) > ends ? held : s;
    }

    /**
     * The Cookie header the account's browser would send to {@code address} now, or empty. The cookies are read from the
     * browser as a whole, not from one of its pages, so a page that is opening or closing at that moment changes nothing.
     */
    String cookies(String address) {
        Cdp c = cdp;
        if (c == null) return "";
        try {
            return cookieHeader(c.call("", "Storage.getCookies", null).get("cookies"), address);
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * Of a browser's cookies, those that go to {@code address}, as a Cookie header's value: the host is the cookie's own
     * or under its domain, the path is under the cookie's, and a secure cookie goes over HTTPS only. Longer paths first.
     */
    static String cookieHeader(JsonValue cookies, String address) {
        if (cookies == null) return "";
        String host;
        String path;
        boolean https;
        try {
            java.net.URI u = java.net.URI.create(address);
            host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
            path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            https = "https".equalsIgnoreCase(u.getScheme());
        } catch (RuntimeException e) {
            return "";
        }
        if (host.isEmpty()) return "";
        double now = System.currentTimeMillis() / 1000.0;
        List<String[]> sent = new ArrayList<>();
        for (JsonValue cookie : cookies.asArray()) {
            String domain = text(cookie.get("domain")).toLowerCase(java.util.Locale.ROOT);
            String under = text(cookie.get("path"));
            if (under.isEmpty()) under = "/";
            JsonValue secure = cookie.get("secure");
            JsonValue expires = cookie.get("expires");
            if (secure != null && secure.asBoolean() && !https) continue;
            if (expires != null && expires.isNumber() && expires.asLong() > 0 && expires.asLong() < now) continue;
            boolean forHost = domain.startsWith(".") ? host.equals(domain.substring(1)) || host.endsWith(domain) : host.equals(domain);
            boolean forPath = path.equals(under) || (path.startsWith(under) && (under.endsWith("/") || path.charAt(under.length()) == '/'));
            if (forHost && forPath) sent.add(new String[] { under, text(cookie.get("name")) + "=" + text(cookie.get("value")) });
        }
        sent.sort((x, y) -> y[0].length() - x[0].length());
        StringBuilder out = new StringBuilder();
        for (String[] one : sent) out.append(out.length() > 0 ? "; " : "").append(one[1]);
        return out.toString();
    }

    /** Every cookie the browser holds, by name; the first of a name is kept. */
    Map<String, String> allCookies() {
        Map<String, String> out = new LinkedHashMap<>();
        Cdp c = cdp;
        if (c == null) return out;
        try {
            JsonValue list = c.call("", "Storage.getCookies", null).get("cookies");
            if (list != null) for (JsonValue cookie : list.asArray()) out.putIfAbsent(text(cookie.get("name")), text(cookie.get("value")));
        } catch (IOException ignored) {
            // No cookies can be read: none are offered.
        }
        return out;
    }

    private static final String STORAGE = "(function(){var o=[];try{[localStorage,sessionStorage].forEach(function(s){"
            + "for(var i=0;i<s.length;i++){var v=s.getItem(s.key(i));if(v&&v.indexOf('eyJ')>=0&&v.length<20000)o.push(v);}});}catch(e){}"
            + "return JSON.stringify(o);})()";

    /** Look in the page's storage for a token, for an account whose page has not sent one lately. */
    void readStorage() {
        Cdp c = cdp;
        String sid = page;
        if (c == null || sid.isEmpty()) return;
        try {
            JsonValue got = c.call(sid, "Runtime.evaluate", "{\"expression\":" + Json.quote(STORAGE) + ",\"returnByValue\":true}");
            JsonValue result = got.get("result");
            String json = result == null ? "" : text(result.get("value"));
            if (json.isEmpty()) return;
            String best = null;
            long bestEnds = -1;
            List<JsonValue> values = new ArrayList<>(JsonValue.parse(json).asArray());
            for (JsonValue v : values) {
                String jwt = Tokens.find(text(v));
                if (jwt == null) continue;
                long ends = Tokens.expiry(jwt);
                if (ends > bestEnds) { bestEnds = ends; best = jwt; }
            }
            stored = best == null ? null : "Bearer " + best;
        } catch (IOException | RuntimeException ignored) {
            // The page is between two addresses, or allows no script: nothing is learnt this time.
        }
    }

    /** Send the account's page to {@code address}. */
    void navigate(String address) {
        Cdp c = cdp;
        String sid = page;
        if (c == null || sid.isEmpty() || address == null || address.isBlank()) return;
        c.post(sid, "Page.navigate", "{\"url\":" + Json.quote(address) + "}");
    }

    /** What is known of the session: "Closed", "Live", "Ends in 12 min" or "Ended". */
    String session() {
        if (!open()) return "Closed";
        long ends = Tokens.expiry(authorization());
        if (ends <= 0) return "Live";
        long left = ends - System.currentTimeMillis() / 1000;
        if (left <= 0) return "Ended";
        return left < 120 ? "Ends in " + left + " s" : left < 7200 ? "Ends in " + left / 60 + " min" : "Ends in " + left / 3600 + " h";
    }
}
