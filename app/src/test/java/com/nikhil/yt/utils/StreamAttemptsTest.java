// SPDX-License-Identifier: GPL-3.0
package com.nikhil.yt.utils;

import static com.nikhil.yt.utils.StreamAttempts.Probe.*;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

public class StreamAttemptsTest {
    long now = 100_000L;
    final StreamAttempts attempts = new StreamAttempts(() -> now);
    final ConcurrentMap<String, StreamAttempts.Lease> cache = new ConcurrentHashMap<>();
    final List<String> calls = new ArrayList<>();

    StreamAttempts.Selection<String> run(Integer ttl, Function<String, StreamAttempts.Probe> probe, String... formats) {
        return attempts.select(Arrays.asList(formats), ttl, x -> "v:profile:" + x, cache,
                x -> x.isEmpty() ? null : "new-" + x, url -> { calls.add(url); return probe.apply(url); });
    }

    @Test public void validSecondFormatRescuesFirst404() {
        var hit = run(60, u -> u.endsWith("1") ? StreamAttempts.probeStatus(404, true) : OK, "1","2","3");
        assertEquals("2", hit.format);
        assertEquals(Arrays.asList("new-1","new-2"), calls);
        assertEquals(1, cache.size());
    }
    @Test public void staleEntryReplaced() {
        cache.put("v:profile:a", new StreamAttempts.Lease("old", now + 20_000));
        var hit = run(60, u -> u.equals("old") ? INVALID : OK, "a");
        assertEquals("new-a", hit.lease.url);
        assertSame(hit.lease, cache.get("v:profile:a"));
    }
    @Test public void cachedDeadlineNotRenewed() {
        var first = run(60, u -> OK, "a");
        now += 40_000;
        var hit = run(600, u -> OK, "a");
        assertSame(first.lease, hit.lease);
        assertEquals(20, hit.lease.remainingSeconds(now));
    }
    @Test public void missingLifetimeValidatesWithoutCaching() {
        assertNull(run(null, u -> INVALID, "a"));
        assertEquals(0, run(null, u -> OK, "b").lease.remainingSeconds(now));
        assertTrue(cache.isEmpty());
    }
    @Test public void explicitExpiryRespected() {
        assertNull(run(0, u -> OK, "a"));
        assertNull(run(-1, u -> OK, "b"));
        assertTrue(calls.isEmpty());
        assertNull(run(1, u -> { now += 2000; return OK; }, "c"));
        assertTrue(cache.isEmpty());
    }
    @Test public void accessLimitStopsFormatRetries() {
        for (var status : Arrays.asList(401,403,429)) {
            calls.clear();
            assertNull(run(60, u -> StreamAttempts.probeStatus(status,true), "1","2"));
            assertEquals(1, calls.size());
        }
        assertTrue(attempts.summary().contains("denied=2, busy=1"));
    }
    @Test public void rangeRules() {
        assertEquals(INVALID, StreamAttempts.probeStatus(416,true));
        assertEquals(OK, StreamAttempts.probeStatus(416,false));
        assertEquals(OK, StreamAttempts.probeStatus(206,true));
        assertEquals(OK, StreamAttempts.probeStatus(200,true));
        assertEquals(INVALID, StreamAttempts.probeStatus(302,true));
        assertEquals(INVALID, StreamAttempts.probeStatus(204,true));
    }
    @Test public void boundedAndDeduplicated() {
        assertNull(run(60, u -> INVALID, "a","a","b","c","d","e","f"));
        assertEquals(Arrays.asList("new-a","new-b","new-c","new-d"), calls);
        assertNull(run(60, u -> INVALID, "x","y"));
        assertEquals(5, calls.size());
    }
    @Test public void diagnosticsSurviveAndDoNotLeak() {
        attempts.playerFailure(new IOException("secret1"));
        attempts.playerFailure(new IllegalStateException("secret2"));
        assertNull(run(60, u -> OK));
        assertNull(run(60, u -> OK, ""));
        assertNull(run(60, u -> NETWORK, "secret3","z"));
        assertEquals(1, calls.size());
        String summary = attempts.summary();
        assertFalse(summary.contains("secret"));
        assertTrue(summary.contains("response=1"));
        assertTrue(summary.contains("network=2, noFormat=1, noUrl=1"));
    }
    @Test(expected=CancellationException.class) public void cancellationIsPropagated() {
        attempts.playerFailure(new CancellationException());
    }
    @Test public void separateClientsDoNotReuseUrl() {
        cache.put("v:other:a", new StreamAttempts.Lease("wrong", now+5_000));
        assertEquals("new-a",run(60,u -> OK,"a").lease.url);
    }
    @Test public void unresolvedFirstCandidate() {
        assertEquals("b", run(60, u -> OK, "", "b").format);
        assertEquals(Collections.singletonList("new-b"), calls);
    }
    @Test public void cachedProbesAlsoCountAgainstBudget() {
        for (String f : Arrays.asList("a","b","c","d")) {
            cache.put("v:profile:" + f, new StreamAttempts.Lease("old-" + f, now + 60_000));
        }
        assertNull(run(60, u -> INVALID, "a","b","c","d"));
        assertEquals(4, calls.size());
    }
    @Test public void cachedUrlExpiresDuringProbe() {
        cache.put("v:profile:a", new StreamAttempts.Lease("old", now + 2_000));
        var hit = run(60, u -> { now += 3000; return OK; }, "a");
        assertEquals("new-a", hit.lease.url);
        assertEquals(Arrays.asList("old","new-a"), calls);
    }
    @Test public void skippedClientDoesNotEraseEarlierFailure() {
        attempts.playerFailure(new IOException("connection failed"));
        assertTrue(attempts.summary().contains("network=1"));
        assertEquals("No eligible playback clients", new StreamAttempts().summary());
    }
}
