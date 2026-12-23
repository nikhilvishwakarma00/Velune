// SPDX-License-Identifier: GPL-3.0
package com.nikhil.yt.utils;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** One playback request, including quality retries. Only counts, never server text, identifiers or URLs, enter the error. */
final class StreamAttempts {
    enum Probe { OK, INVALID, DENIED, NETWORK, BUSY }

    static Probe probeStatus(int status, boolean firstRange) {
        if (status == 401 || status == 403) return Probe.DENIED;
        if (status == 429) return Probe.BUSY;
        if (status == 416 && !firstRange) return Probe.OK; // beyond the end of short tracks
        return (status == 200 || status == 206) ? Probe.OK : Probe.INVALID;
    }

    static final class Lease {
        final String url;
        final long until;
        Lease(String url, long until) { this.url = url; this.until = until; }
        int remainingSeconds(long now) {
            return (int) Math.max(0L, (until - now) / 1000L);
        }
    }

    static final class Selection<T> {
        final T format;
        final Lease lease;
        Selection(T format, Lease lease) { this.format = format; this.lease = lease; }
    }

    private final LongSupplier clock;
    private int extraProbes = 3;
    private int playerFailures, network, noFormat, noUrl, rejected, denied, busy;
    int unplayable;

    StreamAttempts() { this(System::currentTimeMillis); }
    StreamAttempts(LongSupplier clock) { this.clock = clock; }

    void playerFailure(Throwable e) {
        if (e instanceof CancellationException) throw (CancellationException) e;
        if (e instanceof Error) throw (Error) e;
        if (e instanceof IOException) network++;
        else playerFailures++;
    }

    private boolean accept(Probe result) {
        switch (result) {
            case OK: return true;
            case NETWORK: network++; break;
            case DENIED: denied++; break;
            case BUSY: busy++; break;
            default: rejected++;
        }
        return false;
    }

    /** Stop on transport failures and access limits. Bound extra probes across all clients. */
    <T> Selection<T> select(List<T> formats, Integer ttl,
            Function<T, String> key, ConcurrentMap<String, Lease> cache,
            Function<T, String> resolve, Function<String, Probe> probe) {
        if (formats.isEmpty()) { noFormat++; return null; }
        long start = clock.getAsLong();
        if (ttl != null && ttl <= 0) { rejected++; return null; }
        long deadline = ttl == null ? start : start + ttl * 1000L;
        Set<String> tried = new HashSet<>();
        for (int i = 0; i < Math.min(formats.size(), 6); i++) {
            if (!tried.isEmpty() && extraProbes == 0) break;
            T format = formats.get(i);
            String id = key.apply(format);
            Lease cached = cache.get(id);
            if (cached != null) {
                if (cached.until > clock.getAsLong() && tried.add(cached.url)) {
                    if (tried.size() > 1) extraProbes--;
                    Probe result = probe.apply(cached.url);
                    if (accept(result) && cached.until > clock.getAsLong()) {
                        return new Selection<>(format, cached);
                    }
                    cache.remove(id, cached);
                    if (result != Probe.INVALID && result != Probe.OK) return null;
                } else {
                    cache.remove(id, cached);
                }
            }
            if (!tried.isEmpty() && extraProbes == 0) break;
            String url = resolve.apply(format);
            if (url == null || url.trim().isEmpty()) { noUrl++; continue; }
            if (!tried.add(url)) continue;
            if (tried.size() > 1) extraProbes--;
            Probe result = probe.apply(url);
            if (accept(result)) {
                Lease lease = new Lease(url, deadline);
                if (ttl != null) {
                    if (lease.until <= clock.getAsLong()) { rejected++; return null; }
                    cache.put(id, lease);
                }
                return new Selection<>(format, lease);
            }
            if (result != Probe.INVALID) break;
        }
        return null;
    }

    String summary() {
        if (playerFailures + unplayable + network + noFormat + noUrl + rejected + denied + busy == 0)
            return "No eligible playback clients";
        return "No playable stream (response=" + playerFailures + ", unavailable=" + unplayable
                + ", network=" + network + ", noFormat=" + noFormat + ", noUrl=" + noUrl
                + ", invalid=" + rejected + ", denied=" + denied + ", busy=" + busy + ")";
    }
}
