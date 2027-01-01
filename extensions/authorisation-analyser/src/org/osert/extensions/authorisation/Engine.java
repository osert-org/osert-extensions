package org.osert.extensions.authorisation;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The accounts, what is repeated and the results. While armed, each request of the master's browser that is in scope
 * is sent once for every account, the master included, by the suite's own client, so that every response is made
 * under the same conditions; each account's response is then compared with the master's.
 */
final class Engine implements Account.Watcher {

    /** One account's result for one request. */
    static final class Cell {
        volatile Verdict verdict = Verdict.PENDING;
        volatile int status;
        volatile int length;
        volatile String identity = "";
        volatile String error = "";
        /** What the account had no value of its own for, and so was sent without: "Authorization", "Cookie". Empty when nothing was missing. */
        volatile String missing = "";
        volatile HttpMessage request;
        volatile HttpMessage response;

        /** As the cell reads in the matrix: the verdict, then the status and the body's length. */
        @Override public String toString() {
            return verdict.label + (status > 0 ? " " + status + " " + length : "");
        }
    }

    /** One repeated request and each account's result, by the account's id. */
    static final class Row {
        final int number;
        final Captured request;
        final HttpService service;
        final Map<String, Cell> cells = new ConcurrentHashMap<>();

        Row(int number, Captured request) {
            this.number = number;
            this.request = request;
            this.service = request.service();
        }
    }

    /** Which value names an account: a claim of its token, or one of its cookies. */
    record Identifier(boolean cookie, String key) {}

    /** Told when what is shown has changed. Called on any thread. */
    interface View {
        void accountsChanged();
        void rowAdded(Row row);
        void rowChanged(Row row);
        void said(String message);
    }

    static final int MOST_ROWS = 5000;
    /** How long an account with no token yet is waited for, when the master's request carried one. */
    static final long TOKEN_WAIT_MS = 6_000;
    private static final Pattern STATIC = Pattern.compile(
            "\\.(js|mjs|css|png|jpe?g|gif|svg|bmp|woff2?|ico|map|webp|avif|ttf|otf|eot|mp4|webm|mp3)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

    /** What is known of a host the master's browser talks to: whether it is tested, and which headers carry the session there. */
    static final class HostRule {
        volatile boolean inScope;
        /**
         * The headers, in lower case, that carry the session at this place, chosen by the tester. A request sent there for an
         * account is the master's request with exactly these replaced by the account's own, or removed when it has none.
         * Cookie and Authorization are where a place starts when it is put in scope; either can be taken out.
         */
        final Set<String> session = ConcurrentHashMap.newKeySet();
        { session.add("cookie"); session.add("authorization"); }
        /** How many requests the master's browser has made to the host. */
        final AtomicInteger requests = new AtomicInteger();
        /** Whether the master was seen to send the host something that carries a session: cookies, a token, a key. */
        volatile boolean carriesSession;
        /** An address on the host that the master asked for, to ask the suite's Target scope about the host. */
        volatile String sample = "";
        /** Every header the master was seen to send to the host: lower case, to the name as written. */
        final Map<String, String> seen = new ConcurrentHashMap<>();

    }

    /** The headers that are never offered as session headers: they describe the request, not who sends it. */
    static final Set<String> NOT_SESSION = Set.of("host", "content-length", "content-type", "connection", "accept", "accept-encoding",
            "accept-language", "user-agent", "referer", "origin", "cache-control", "pragma", "upgrade-insecure-requests", "if-none-match",
            "if-modified-since", "sec-fetch-site", "sec-fetch-mode", "sec-fetch-dest", "sec-fetch-user", "sec-ch-ua", "sec-ch-ua-mobile",
            "sec-ch-ua-platform", "priority", "dnt", "te", "range", "purpose", "sec-purpose", "proxy-connection", "keep-alive",
            "transfer-encoding", "upgrade", "access-control-request-method", "access-control-request-headers", "if-match", "if-range",
            "sec-websocket-key", "sec-websocket-version", "sec-websocket-extensions", "sec-websocket-protocol", "sec-ch-ua-full-version-list");

    /** The headers that are written anew for every request sent, so that there is nothing of the master's to replace. */
    static final Set<String> WRITTEN_ANEW = Set.of("host", "content-length", "connection", "proxy-connection", "transfer-encoding", "accept-encoding");

    /** Whether each request is also sent with its place's session headers removed and nothing in their place: as someone not signed in. */
    volatile boolean unauthenticated;
    /** The column of that check: an account in name only, with no browser and nothing of its own to send. */
    final Account anonymous = new Account("unauthenticated", "Unauthenticated");

    final Map<String, HostRule> hostRules = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());
    /** Where scope comes from: the suite's own Target scope, or the hosts chosen here. */
    volatile boolean suiteScope;
    final List<Account> accounts = new CopyOnWriteArrayList<>();
    final List<Row> rows = new CopyOnWriteArrayList<>();
    volatile Identifier identifier;
    volatile boolean armed;
    volatile boolean sync = true;
    volatile boolean pageLoads = true;
    volatile boolean safeOnly;
    volatile boolean skipRepeats = true;
    volatile boolean followRedirects;

    private final SuiteContext ctx;
    private final Path root;
    private final AtomicInteger numbers = new AtomicInteger();
    /** Each request in the matrix by its method, address and body, so that one met again shows the results it already has. */
    private final Map<String, Row> seen = new ConcurrentHashMap<>();
    private final ExecutorService work = Executors.newFixedThreadPool(4, r -> daemon(r, "authorisation-analyser-send"));
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "authorisation-analyser-clock"));
    private volatile View view;

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    Engine(SuiteContext ctx, Path root) {
        this.ctx = ctx;
        this.root = root;
        clock.scheduleWithFixedDelay(this::tick, 5, 10, TimeUnit.SECONDS);
    }

    void view(View v) {
        this.view = v;
    }

    Path root() {
        return root;
    }

    private void say(String message) {
        View v = view;
        if (v != null) v.said(message);
    }

    // ---- accounts

    private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789";

    /** A new account with a profile folder of its own. The first account is the master. */
    Account add() {
        StringBuilder id = new StringBuilder("p");
        java.security.SecureRandom random = new java.security.SecureRandom();
        for (int i = 0; i < 12; i++) id.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        Account a = new Account(id.toString(), "Account " + (accounts.size() + 1));
        a.master = accounts.isEmpty();
        accounts.add(a);
        changed();
        return a;
    }

    /** An account as a saved project named it. Its id is taken only in the form this extension makes. */
    Account restore(String id, String name, boolean master) {
        if (id == null || !id.matches("p[a-z0-9]{12}")) return null;
        for (Account a : accounts) if (a.id.equals(id)) return a;
        Account a = new Account(id, name == null || name.isBlank() ? "Account " + (accounts.size() + 1) : name);
        a.master = master && master() == null;
        accounts.add(a);
        return a;
    }

    Account master() {
        for (Account a : accounts) if (a.master) return a;
        return null;
    }

    void master(Account chosen) {
        for (Account a : accounts) a.master = a == chosen;
        changed();
    }

    /** Open the account's browser; the answer comes through the view. */
    void open(Account a, String startUrl) {
        work.execute(() -> {
            try {
                a.start(ctx, root, startUrl, this);
            } catch (IOException | RuntimeException e) {
                say(a.name + ": " + e.getMessage());
            }
            changed();
        });
    }

    /** Send an account's page to an address, opening its browser first when it is closed. */
    void go(Account a, String url) {
        if (!a.open()) { open(a, url); return; }
        work.execute(() -> a.navigate(url));
    }

    /** Close the account's browser and open it again, with a window of its own or shown in the tab. */
    void reopen(Account a, boolean window) {
        work.execute(() -> {
            String at = a.url;
            a.close();
            a.window = window;
            try {
                a.start(ctx, root, at.isBlank() ? "about:blank" : at, this);
            } catch (IOException | RuntimeException e) {
                say(a.name + ": " + e.getMessage());
            }
            changed();
        });
    }

    /** The rule of a host, made when the host is first met. No more than 300 hosts are kept. */
    HostRule rule(String host) {
        synchronized (hostRules) {
            HostRule r = hostRules.get(host);
            if (r == null && hostRules.size() < 3000 && !host.isEmpty()) {
                r = new HostRule();
                hostRules.put(host, r);
            }
            return r;
        }
    }

    /** Take the host of an address into scope. Only ever at the tester's word: nothing puts a host in scope by itself. */
    void addHost(String url) {
        HostRule r = rule(Account.host(url));
        if (r != null) r.inScope = true;
    }

    /**
     * The hosts the suite itself has met, from its history: for each, how many requests it holds, and whether one of
     * them carried a session. So that scope is picked from what the tester has already seen in Target and Proxy.
     */
    Map<String, int[]> historyHosts() {
        Map<String, int[]> out = new java.util.LinkedHashMap<>();
        List<osertsuite.core.LogEntry> all;
        try {
            all = ctx.store().all();
        } catch (RuntimeException e) {
            return out;
        }
        for (osertsuite.core.LogEntry e : all) {
            if (e == null || e.service() == null) continue;
            String host = e.service().url().toLowerCase(Locale.ROOT);
            int[] known = out.computeIfAbsent(host, h -> new int[2]);
            known[0]++;
            // The first requests to a host say whether it is sent a session; the rest are only counted.
            if (known[1] == 0 && known[0] <= 40 && e.request() != null) {
                for (String line : e.request().headerLines()) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    String lower = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    if (!NOT_SESSION.contains(lower) && SESSION_NAME.matcher(lower).matches()) { known[1] = 1; break; }
                }
            }
        }
        return out;
    }

    /** Learn, for a host taken from the history, the headers it has been sent, so that they are there to choose from. */
    void learn(String host) {
        HostRule r = rule(host);
        if (r == null) return;
        int read = 0;
        for (osertsuite.core.LogEntry e : ctx.store().all()) {
            if (e == null || e.service() == null || e.request() == null || !host.equals(e.service().url().toLowerCase(Locale.ROOT))) continue;
            if (r.sample.isEmpty()) r.sample = e.url();
            for (String line : e.request().headerLines()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim();
                if (r.seen.size() < 150) r.seen.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
            }
            if (++read >= 60) break;
        }
    }

    private boolean anyInScope() {
        if (suiteScope) return targetScopeSet();
        synchronized (hostRules) {
            for (HostRule r : hostRules.values()) if (r.inScope) return true;
        }
        return false;
    }

    private static final Pattern SESSION_NAME = Pattern.compile("cookie|authorization|.*(api[-_]?key|token|auth|session|secret|jwt).*");

    /** What has been listed in the suite's site map from the accounts' browsers, so that each address is listed once. */
    private final Set<String> listed = ConcurrentHashMap.newKeySet();

    @Override public void seen(Account from, String url, java.util.Collection<String> headerNames, boolean request) {
        // Every place an account's browser talks to is known here, whichever account it was: the master's pages call the
        // same places as the others', and a place met once is there to be put in scope.
        String place = Account.host(url);
        HostRule r = rule(place);
        if (r == null) return;
        if (r.sample.isEmpty()) r.sample = url;
        if (request && from.master) r.requests.incrementAndGet();
        for (String name : headerNames) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (!r.carriesSession && !NOT_SESSION.contains(lower) && SESSION_NAME.matcher(lower).matches()) r.carriesSession = true;
            if (r.seen.size() < 150) r.seen.putIfAbsent(lower, name);
        }
        if (request) list(url);
    }

    /**
     * List an address an account's browser asked for in the suite's site map, so that what the Authorisation browsers
     * meet is in Target like anything else the suite has seen, also when the Proxy keeps out-of-scope items from its history.
     */
    private void list(String url) {
        try {
            HttpService svc = HttpService.parse(url);
            URI u = URI.create(url);
            if (svc == null) return;
            String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            if (listed.size() >= 5000 || !listed.add(svc.url() + path)) return;
            String target = u.getRawQuery() == null ? path : path + "?" + u.getRawQuery();
            boolean usual = svc.port() == (svc.secure() ? 443 : 80);
            String head = "GET " + target.replace('\r', ' ').replace('\n', ' ') + " HTTP/1.1\r\nHost: " + svc.host() + (usual ? "" : ":" + svc.port()) + "\r\n\r\n";
            ctx.siteMapSeen(new osertsuite.core.LogEntry("authorisation", svc, new HttpMessage(osertsuite.core.Bytes.bytes(head))));
        } catch (RuntimeException ignored) {
            // An address that cannot be read is not listed.
        }
    }

    void closeBrowser(Account a) {
        work.execute(() -> { a.close(); changed(); });
    }

    /** Take an account away, with its browser and its profile folder. */
    void remove(Account a) {
        accounts.remove(a);
        if (a.master && !accounts.isEmpty()) accounts.get(0).master = true;
        changed();
        work.execute(() -> {
            a.close();
            delete(root.resolve(a.id));
        });
    }

    private void delete(Path folder) {
        // Only a folder of this extension's own making, directly under its root, is ever deleted.
        if (!folder.getParent().equals(root) || !folder.getFileName().toString().matches("p[a-z0-9]{12}")) return;
        try (java.util.stream.Stream<Path> all = Files.walk(folder)) {
            for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // What cannot be deleted now is left; the folder is not used again.
        }
    }

    void shutdown() {
        armed = false;
        clock.shutdownNow();
        work.shutdownNow();
        for (Account a : accounts) a.close();
        anonymous.close();
    }

    private void changed() {
        View v = view;
        if (v != null) v.accountsChanged();
    }

    // ---- what the browsers do

    @Override public void changed(Account account) {
        changed();
    }

    /** The pages the master's browser was seen asking for, and when: a page whose request was not seen is repeated as a plain GET. */
    private final Map<String, Long> documents = new ConcurrentHashMap<>();

    @Override public void navigated(Account account, String url) {
        if (!armed || !account.master || !inScope(url)) return;
        if (pageLoads && (url.startsWith("http://") || url.startsWith("https://"))) {
            Long asked = documents.get(url);
            if (asked == null || System.currentTimeMillis() - asked > 15_000) request(account, new Captured("GET", url, Map.of(), null), "Document");
        }
        if (!sync) return;
        for (Account a : followers()) {
            if (a == account || !a.open() || url.equals(a.url)) continue;
            work.execute(() -> a.navigate(url));
        }
    }

    /** Every browser that follows the master's: the accounts, and the unauthenticated one when it is there. */
    private List<Account> followers() {
        List<Account> all = new ArrayList<>(accounts);
        if (unauthenticated) all.add(anonymous);
        return all;
    }

    /**
     * Switch the unauthenticated check. On, a browser with an empty profile is opened for it: nobody signs in there, it
     * follows the master like the others, and shows what someone who is not signed in is given.
     */
    void unauthenticated(boolean on, String startUrl) {
        unauthenticated = on;
        work.execute(() -> {
            anonymous.close();
            anonymous.latest = null;
            Path folder = root.resolve(anonymous.id);
            // Its profile is emptied each time, so that nothing of an earlier sign-in is left in it.
            try (java.util.stream.Stream<Path> all = Files.exists(folder) ? Files.walk(folder) : java.util.stream.Stream.empty()) {
                for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // What cannot be deleted is left.
            }
            if (on) {
                try {
                    anonymous.start(ctx, root, startUrl == null || startUrl.isBlank() ? "about:blank" : startUrl, this);
                } catch (IOException | RuntimeException e) {
                    say("Unauthenticated: " + e.getMessage());
                }
            }
            changed();
        });
    }

    @Override public void request(Account from, Captured request, String kind) {
        if (!armed || !from.master) return;
        if ("Document".equals(kind)) {
            if (documents.size() > 2000) documents.clear();
            documents.put(request.url, System.currentTimeMillis());
            if (!pageLoads) return;
        }
        if (!inScope(request.url)) return;
        String path;
        try {
            path = URI.create(request.url).getPath();
        } catch (RuntimeException e) {
            return;
        }
        if (path != null && STATIC.matcher(path).find()) return;
        if (safeOnly && !SAFE.contains(request.method.toUpperCase(Locale.ROOT))) return;
        String key = request.method + " " + request.url + " " + Arrays.hashCode(request.body);
        Row before = seen.get(key);
        if (skipRepeats && before != null) {
            // Not sent again, but each account's tab shows what it got for this request, since it is what the master is looking at now.
            for (Account a : accounts) {
                Cell had = before.cells.get(a.id);
                if (had != null) a.latest = had;
            }
            changed();
            return;
        }
        if (rows.size() >= MOST_ROWS) {
            armed = false;
            say("Matrix limit reached (" + MOST_ROWS + " requests). Stopped. Clear the matrix to continue.");
            changed();
            return;
        }
        Row row = new Row(numbers.incrementAndGet(), request);
        seen.put(key, row);
        List<Account> now = new ArrayList<>(accounts);
        if (unauthenticated) now.add(anonymous);
        for (Account a : now) {
            Cell cell = new Cell();
            row.cells.put(a.id, cell);
            // Each account's mark is cleared for the new request and comes back with its result: a result that is the same
            // as the last is then still seen to arrive, and a mark that is showing says the request is done.
            a.latest = cell;
        }
        changed();
        rows.add(row);
        View v = view;
        if (v != null) v.rowAdded(row);
        work.execute(() -> send(row, now));
    }

    /**
     * Whether an address is one this extension repeats. With the suite's Target scope in use, that scope alone decides;
     * otherwise the hosts chosen here do.
     */
    boolean inScope(String url) {
        HttpService svc = HttpService.parse(url);
        if (svc == null) return false;
        if (suiteScope) {
            if (ctx.scope().include().isEmpty()) return false;
            String path;
            try {
                path = URI.create(url).getRawPath();
            } catch (RuntimeException e) {
                path = "/";
            }
            return ctx.scope().isInScope(svc, path == null || path.isEmpty() ? "/" : path);
        }
        HostRule r;
        synchronized (hostRules) { r = hostRules.get(Account.host(url)); }
        return r != null && r.inScope;
    }

    /**
     * What the suite's Target scope holds, entry by entry: each as it is written there, and the host it names when it
     * names one plainly (empty for an entry that is a pattern).
     */
    List<String[]> targetScope() {
        List<String[]> out = new ArrayList<>();
        for (osertsuite.core.Scope.Rule r : ctx.scope().include()) {
            if (r == null || !r.enabled) continue;
            String label;
            String host;
            if (r.prefix != null && !r.prefix.isBlank()) {
                label = r.prefix;
                host = Account.typed(r.prefix);
            } else {
                label = ("any".equals(r.protocol) || r.protocol == null ? "" : r.protocol + "://") + r.host + (r.port == null || r.port.isEmpty() ? "" : ":" + r.port)
                        + (r.file == null ? "" : r.file);
                // A pattern names no one place: the places it takes in are listed beside it, once the master has been there.
                host = "";
            }
            out.add(new String[] { label, host });
        }
        return out;
    }

    /** Whether the suite's Target scope names anything. */
    boolean targetScopeSet() {
        return !ctx.scope().include().isEmpty();
    }

    /**
     * Whether the accounts' own browsers were seen to send a header to a place with different values: the evidence that
     * the header identifies the user there.
     */
    boolean differs(String place, String lowerName) {
        Set<String> values = new java.util.HashSet<>();
        int have = 0;
        for (Account a : accounts) {
            String v = "cookie".equals(lowerName) ? a.cookies(place + "/") : a.sent(place, lowerName);
            if (v != null && !v.isEmpty()) { have++; values.add(v); }
        }
        return have >= 2 && values.size() >= 2;
    }

    /** The hosts as typed: separated by spaces or commas, with a scheme, a port or a path left out. */
    static List<String> hosts(String typed) {
        List<String> out = new ArrayList<>();
        if (typed == null) return out;
        for (String part : typed.trim().toLowerCase(Locale.ROOT).split("[\\s,]+")) {
            String h = part.replaceFirst("^[a-z]+://", "").replaceFirst("[/:?#].*$", "");
            if (!h.isEmpty() && !out.contains(h)) out.add(h);
        }
        return out;
    }

    // ---- sending

    private void send(Row row, List<Account> to) {
        Account first = null;
        for (Account a : to) if (a.master) first = a;
        Cell baseline = first == null ? null : row.cells.get(first.id);
        if (first != null && baseline != null) {
            sendOne(row, first, baseline);
            baseline.verdict = baseline.status > 0 ? Verdict.BASELINE : Verdict.NONE;
            rowChanged(row);
        }
        for (Account a : to) {
            if (a == first) continue;
            Cell cell = row.cells.get(a.id);
            if (cell == null) continue;
            if (a != anonymous && !a.open()) {
                cell.error = "Browser closed";
                cell.verdict = Verdict.NONE;
            } else {
                sendOne(row, a, cell);
                cell.verdict = baseline == null || baseline.response == null || cell.response == null ? Verdict.NONE
                        : Verdict.compare(baseline.status, baseline.response.body(), cell.status, cell.response.body());
            }
            rowChanged(row);
        }
    }

    private void sendOne(Row row, Account a, Cell cell) {
        String host = Account.host(row.request.url);
        // The headers the tester has chosen as carrying the session at the place this request goes to. Nothing else is touched.
        HostRule rule;
        synchronized (hostRules) { rule = hostRules.get(host); }
        Set<String> session = rule == null ? Set.of("cookie", "authorization") : Set.copyOf(rule.session);
        boolean none = a == anonymous;
        Account m = master();
        // An account whose browser is still following the master's may be a moment from having its token: it is given that moment.
        if (!none && session.contains("authorization") && row.request.has("authorization") && a.own(host, "authorization") == null) {
            long until = System.currentTimeMillis() + TOKEN_WAIT_MS;
            while (a.own(host, "authorization") == null && a.open() && System.currentTimeMillis() < until) {
                try { Thread.sleep(400); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                a.readStorage();
            }
        }
        cell.identity = none ? "" : a.identity;
        // Cookies are set by the browser, not by the page, so they are not among the master's captured headers: when Cookie
        // is chosen they are the account's own (none for the unauthenticated check), and when it is not, the master's.
        String cookies = session.contains("cookie") ? (none ? "" : a.cookies(row.request.url)) : m == null ? "" : m.cookies(row.request.url);
        HttpMessage request = row.request.as(session, name -> none ? null : a.own(host, name), cookies);
        if (!none) {
            List<String> without = new ArrayList<>();
            for (String name : row.request.headers.keySet())
                if (session.contains(name.toLowerCase(Locale.ROOT)) && a.own(host, name.toLowerCase(Locale.ROOT)) == null) without.add(name);
            if (session.contains("cookie") && cookies.isBlank() && m != null && m != a && !m.cookies(row.request.url).isBlank()) without.add("Cookie");
            cell.missing = String.join(", ", without);
        }
        cell.request = request;
        if (row.service == null) {
            cell.error = "Invalid URL";
            return;
        }
        HttpClient.Options o = new HttpClient.Options();
        o.updateContentLength = true;
        o.unpackGzip = true;
        o.followRedirects = followRedirects;
        // A 401 is an answer to compare, never a cue to send the credentials saved under Settings > Network: they are not an account's own.
        o.platformAuth = false;
        o.connectTimeoutMs = 10_000;
        o.readTimeoutMs = 20_000;
        try {
            HttpClient.Result r = new HttpClient().send(row.service, request, o);
            if (r != null && r.ok() && r.response != null) {
                cell.response = r.response;
                cell.status = r.response.statusCode();
                cell.length = r.response.body().length;
            } else {
                cell.error = r == null || r.error == null || r.error.isEmpty() ? "No response" : r.error;
            }
        } catch (RuntimeException e) {
            cell.error = String.valueOf(e.getMessage());
        }
    }

    private void rowChanged(Row row) {
        View v = view;
        if (v != null) v.rowChanged(row);
    }

    void clear() {
        rows.clear();
        seen.clear();
        numbers.set(0);
    }

    /** Arm or disarm. Arming needs a master whose browser is open; with Sync on, the others go to its page. */
    String arm(boolean on) {
        if (!on) {
            armed = false;
            changed();
            return null;
        }
        Account m = master();
        if (m == null || !m.open()) return "The master browser is not running.";
        if (!anyInScope()) return suiteScope ? "The suite scope is empty: set one in Target, or use a custom scope under Scope."
                : "No scope defined. Click Scope and choose the hosts to test.";
        armed = true;
        changed();
        String at = m.url;
        if (sync && inScope(at)) for (Account a : followers()) {
            if (a != m && a.open() && !at.equals(a.url)) work.execute(() -> a.navigate(at));
        }
        return null;
    }

    // ---- who each account is

    /** The values an account offers as its name: the claims of its token, then its cookies. */
    List<String[]> candidates(Account a) {
        List<String[]> out = new ArrayList<>();
        if (a == null) return out;
        a.readStorage();
        for (Map.Entry<String, String> c : Tokens.claims(a.authorization()).entrySet()) out.add(new String[] { "Token claim", c.getKey(), c.getValue() });
        for (Map.Entry<String, String> c : a.allCookies().entrySet()) out.add(new String[] { "Cookie", c.getKey(), c.getValue() });
        return out;
    }

    private String identity(Account a) {
        Identifier by = identifier;
        if (by == null || !a.open()) return a.identity;
        String v = by.cookie() ? a.allCookies().get(by.key()) : Tokens.claims(a.authorization()).get(by.key());
        if (v == null) return "";
        if (by.cookie()) {
            try { v = java.net.URLDecoder.decode(v, java.nio.charset.StandardCharsets.UTF_8); } catch (RuntimeException ignored) { /* shown as it is */ }
        }
        return v.length() > 60 ? v.substring(0, 57) + "..." : v;
    }

    /** Read each open account's storage and name again; every ten seconds, and when the identifier is chosen. */
    void tick() {
        try {
            for (Account a : accounts) if (a.open()) a.readStorage();
            for (Account a : accounts) if (a.open()) a.identity = identity(a);
            changed();
        } catch (RuntimeException ignored) {
            // The next round tries again.
        }
    }

    void refresh() {
        try {
            work.execute(this::tick);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down.
        }
    }
}
