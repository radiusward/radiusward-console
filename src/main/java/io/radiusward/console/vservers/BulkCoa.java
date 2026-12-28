/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.bulk.BulkRun;
import io.radiusward.console.bulk.BulkRuns;
import io.radiusward.console.operator.Operators;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.logging.Logger;

/**
 * Active sessions' bulk actions (notes/server-plan.md, C3): Disconnect or a change of authorization to every session a
 * filter matched, by each session's key, in the background at {@code console.coa.rate} sessions a second (50 unless
 * set, 200 at most) so no NAS is flooded. One run at a time; its counts kept as it goes ({@link BulkRuns}); one audit
 * entry when it ends; a stop asked for ends it after the session in hand.
 */
@ApplicationScoped
public class BulkCoa {

    private static final Logger LOG = Logger.getLogger(BulkCoa.class);

    /** At most this many sessions in one run. */
    static final int MAX = 10_000;

    @RestClient
    CoaApi coa;

    @Inject
    BulkRuns runs;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "console.coa.rate", defaultValue = "50")
    int rate;

    private final Map<String, AtomicBoolean> stops = new ConcurrentHashMap<>();

    /** Sessions a second, from 1 to 200. */
    int rate() {
        return Math.max(1, Math.min(200, rate));
    }

    /** A run started ({@code id}), or why not. */
    public record Started(String id, String problem) {}

    /**
     * Starts sending to {@code keys}: {@code attributes} {@code null} for Disconnect.
     *
     * @param filter the filter in words, for the audit log and the run's page
     */
    public synchronized Started start(Operators.Actor actor, String attributes, String filter, String virtualServer,
            List<String> keys) {
        if (keys.isEmpty()) {
            return new Started(null, "No session matches the filter any more.");
        }
        if (keys.size() > MAX) {
            return new Started(null, "More than " + MAX + " sessions match: narrow the filter.");
        }
        if (runs.recent(10).stream().anyMatch(BulkRun::running)) {
            return new Started(null, "Another bulk action is running: wait for it, or stop it.");
        }
        Instant now = Instant.now();
        BulkRun run = new BulkRun(UUID.randomUUID().toString(), actor.name(), attributes == null ? "disconnect" : "change",
                attributes, filter, virtualServer, keys.size(), 0, 0, 0, 0, 0, "running", now, now, null, null);
        runs.save(run);
        AtomicBoolean stop = new AtomicBoolean();
        stops.put(run.id(), stop);
        List<String> copy = List.copyOf(keys);
        Thread.ofVirtual().name("bulk-coa-" + run.id()).start(() -> work(run, copy, actor, stop));
        return new Started(run.id(), null);
    }

    /** Asks the run to stop after the session in hand; {@code false} when it is not running here. */
    public boolean stop(String id) {
        AtomicBoolean stop = stops.get(id);
        if (stop == null) {
            return false;
        }
        stop.set(true);
        return true;
    }

    /**
     * Sends at the rate: each request starts on time, its answer waited for on its own virtual thread, so a NAS that
     * does not answer (a CoA timeout is seconds) does not slow the others; at most {@link #inFlightMax} wait at once.
     */
    void work(BulkRun run, List<String> keys, Operators.Actor actor, AtomicBoolean stop) {
        long intervalNanos = 1_000_000_000L / rate();
        java.util.concurrent.Semaphore inFlight = new java.util.concurrent.Semaphore(inFlightMax());
        java.util.concurrent.atomic.AtomicInteger ack = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger nak = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger noAnswer = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger gone = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> refused = new java.util.concurrent.atomic.AtomicReference<>();
        long begin = System.nanoTime();
        long lastSave = begin;
        int sent = 0;
        BulkRun current = run;
        try {
            for (String key : keys) {
                if (stop.get() || refused.get() != null) {
                    break;
                }
                long wait = begin + sent * intervalNanos - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                }
                inFlight.acquire();
                sent++;
                Thread.ofVirtual().name("bulk-coa-send").start(() -> {
                    try {
                        Outcome o = send(key, run.attributes());
                        switch (o.result()) {
                            case "ack" -> ack.incrementAndGet();
                            case "nak" -> nak.incrementAndGet();
                            case "gone" -> gone.incrementAndGet();
                            case "refused" -> refused.compareAndSet(null, o.why()); // no more are sent
                            default -> noAnswer.incrementAndGet();
                        }
                    } finally {
                        inFlight.release();
                    }
                });
                long now = System.nanoTime();
                if (now - lastSave >= 1_000_000_000L) {
                    current = current.counted(sent, ack.get(), nak.get(), noAnswer.get(), gone.get(), Instant.now());
                    runs.save(current);
                    lastSave = now;
                }
            }
            while (!inFlight.tryAcquire(inFlightMax(), 1, java.util.concurrent.TimeUnit.SECONDS)) {
                current = current.counted(sent, ack.get(), nak.get(), noAnswer.get(), gone.get(), Instant.now());
                runs.save(current); // the answers still awaited: the page keeps counting
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            LOG.warnf("bulk run %s failed: %s", run.id(), e.toString());
            refused.compareAndSet(null, "the console failed: " + e.getMessage());
        } finally {
            stops.remove(run.id());
            boolean stopped = refused.get() != null || stop.get() || sent < keys.size();
            current = current.counted(sent, ack.get(), nak.get(), noAnswer.get(), gone.get(), Instant.now())
                    .ended(stopped ? "stopped" : "done", Instant.now(), refused.get());
            runs.save(current);
            audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.CHANGE,
                    SessionCoa.AREA, "Sessions", run.filter(), null, sentence(current), Map.of()));
        }
    }

    /** Requests awaiting their answer at once: eight seconds' worth at the rate, past a CoA timeout and its retries. */
    int inFlightMax() {
        return rate() * 8;
    }

    /** The audit log's sentence: what was sent to which sessions, and what came of it. */
    static String sentence(BulkRun r) {
        String what = "the sessions of " + r.filter() + (r.disconnect() ? "" : " (" + r.attributes() + ")");
        return SessionCoa.outcome((r.disconnect() ? "Disconnected " : "Changed ") + what, r.ack() > 0)
                + ": " + r.sent() + " of " + r.total() + " sent, " + r.ack() + " ACK, " + r.nak() + " NAK, "
                + r.noAnswer() + " no answer, " + r.gone() + " ended already" + (r.note() != null ? "; stopped: "
                + r.note() : "stopped".equals(r.state()) ? "; stopped by an operator" : "");
    }

    record Outcome(String result, String why) {}

    Outcome send(String key, String attributes) {
        try (Response r = attributes == null ? coa.disconnectKey(key) : coa.updateKey(key, attributes)) {
            String body = r.hasEntity() ? r.readEntity(String.class) : "";
            if (r.getStatus() == 400) {
                String why;
                try {
                    why = new JsonObject(body).getString("error", body);
                } catch (RuntimeException e) {
                    why = body;
                }
                return new Outcome("refused", "the RADIUS servers refused it: " + why);
            }
            if (r.getStatus() == 401 || r.getStatus() == 404) { // no NAS was asked, and none would be for the others
                return new Outcome("refused", r.getStatus() == 401 ? Answer.WRONG_COA_TOKEN : SessionCoa.NO_COA_API);
            }
            if (r.getStatus() != 200) {
                return new Outcome("no-answer", null);
            }
            JsonArray sessions = new JsonObject(body).getJsonArray("sessions", new JsonArray());
            return new Outcome(sessions.isEmpty() ? "gone" : sessions.getJsonObject(0).getString("result", ""), null);
        } catch (RuntimeException e) {
            return new Outcome("no-answer", null); // the management API did not answer this one
        }
    }
}
