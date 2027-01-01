package org.osert.extensions.authorisation;

import osertsuite.core.Json;
import osertsuite.core.JsonValue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A connection to one browser's DevTools protocol: commands that are answered, and the browser's events.
 * The events are handed over one at a time on a thread of the connection's own, so a slow listener holds up
 * neither the browser nor a command that is waiting for its answer.
 */
final class Cdp implements WebSocket.Listener {

    /** Told each event: the session it came from (empty for the browser itself), its name and its parameters. */
    interface Events {
        void event(String session, String method, JsonValue params);
    }

    /** How long a command waits for its answer. */
    static final long ANSWER_MS = 10_000;

    private final AtomicInteger ids = new AtomicInteger();
    private final Map<Integer, CompletableFuture<JsonValue>> waiting = new ConcurrentHashMap<>();
    private final ExecutorService events = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "authorisation-analyser-events");
        t.setDaemon(true);
        return t;
    });
    private final StringBuilder part = new StringBuilder();
    private final Events handler;
    private volatile WebSocket socket;
    private volatile boolean closed;

    private Cdp(Events handler) {
        this.handler = handler;
    }

    /** Connect to the browser at {@code address}, which must be a loopback DevTools address. */
    static Cdp connect(String address, Events handler) throws IOException {
        if (address == null || !address.startsWith("ws://127.0.0.1:")) throw new IOException("not a local DevTools address");
        Cdp cdp = new Cdp(handler);
        try {
            cdp.socket = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(10)).build()
                    .newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(address), cdp).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (Exception e) {
            cdp.events.shutdownNow();
            throw new IOException("the browser could not be reached: " + e.getMessage());
        }
        return cdp;
    }

    boolean closed() {
        return closed;
    }

    /**
     * Send a command and wait for its result.
     *
     * @param session the page's session, or empty for the browser
     * @param params  the parameters as the text of a JSON object, or null for none
     * @return the command's result
     * @throws IOException when the browser is gone, does not answer in time or answers with an error
     */
    JsonValue call(String session, String method, String params) throws IOException {
        if (closed) throw new IOException("the browser is closed");
        int id = ids.incrementAndGet();
        CompletableFuture<JsonValue> answer = new CompletableFuture<>();
        waiting.put(id, answer);
        StringBuilder text = new StringBuilder("{\"id\":").append(id).append(",\"method\":").append(Json.quote(method));
        if (session != null && !session.isEmpty()) text.append(",\"sessionId\":").append(Json.quote(session));
        if (params != null) text.append(",\"params\":").append(params);
        text.append('}');
        try {
            synchronized (this) {
                socket.sendText(text, true).get(ANSWER_MS, TimeUnit.MILLISECONDS);
            }
            JsonValue v = answer.get(ANSWER_MS, TimeUnit.MILLISECONDS);
            JsonValue error = v.get("error");
            if (error != null) {
                JsonValue message = error.get("message");
                throw new IOException(method + ": " + (message == null ? "refused" : message.asString()));
            }
            JsonValue result = v.get("result");
            return result == null ? JsonValue.parse("{}") : result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IOException(method + ": no answer from the browser");
        } finally {
            waiting.remove(id);
        }
    }

    /**
     * Send a command without waiting for its answer: for the mouse, the keyboard and the acknowledging of pictures, where
     * waiting for each answer would hold up the next and make the page feel slow.
     */
    void post(String session, String method, String params) {
        if (closed) return;
        StringBuilder text = new StringBuilder("{\"id\":").append(ids.incrementAndGet()).append(",\"method\":").append(Json.quote(method));
        if (session != null && !session.isEmpty()) text.append(",\"sessionId\":").append(Json.quote(session));
        if (params != null) text.append(",\"params\":").append(params);
        text.append('}');
        try {
            synchronized (this) {
                socket.sendText(text, true).get(ANSWER_MS, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // The browser is gone.
        }
    }

    /** {@link #call} for a command whose failure changes nothing. */
    void tell(String session, String method, String params) {
        try {
            call(session, method, params);
        } catch (IOException ignored) {
            // The browser is gone or the page has closed: there is nothing to tell.
        }
    }

    void close() {
        closed = true;
        WebSocket s = socket;
        if (s != null) s.abort();
        events.shutdownNow();
        for (CompletableFuture<JsonValue> w : waiting.values()) w.completeExceptionally(new IOException("closed"));
    }

    @Override public void onOpen(WebSocket webSocket) {
        webSocket.request(1);
    }

    @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        part.append(data);
        if (last) {
            String text = part.toString();
            part.setLength(0);
            try {
                handle(JsonValue.parse(text));
            } catch (RuntimeException ignored) {
                // A message that cannot be read is left out.
            }
        }
        webSocket.request(1);
        return null;
    }

    private void handle(JsonValue v) {
        JsonValue id = v.get("id");
        if (id != null) {
            CompletableFuture<JsonValue> w = waiting.get(id.asInt());
            if (w != null) w.complete(v);
            return;
        }
        JsonValue method = v.get("method");
        if (method == null || handler == null || closed) return;
        JsonValue session = v.get("sessionId");
        JsonValue params = v.get("params");
        String from = session == null ? "" : session.asString();
        try {
            events.execute(() -> {
                try {
                    handler.event(from, method.asString(), params == null ? JsonValue.parse("{}") : params);
                } catch (RuntimeException ignored) {
                    // One event that cannot be handled does not end the connection.
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Closing.
        }
    }

    @Override public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        close();
        return null;
    }

    @Override public void onError(WebSocket webSocket, Throwable error) {
        close();
    }
}
