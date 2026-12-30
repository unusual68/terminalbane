package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Bounded, deduplicating retry queue for work that needs an acknowledged result. */
public final class BoundedSyncQueue<K, V> {
    public enum Outcome { ACK, RETRY, DROP }

    private final int capacity;
    private final int maxAttempts;
    private final long ttlMillis;
    private final LinkedHashMap<K, Entry<K, V>> entries = new LinkedHashMap<>();
    private long acknowledged;
    private long expired;
    private long rejected;
    private long failed;

    public BoundedSyncQueue(int capacity, int maxAttempts, long ttlMillis) {
        if (capacity < 1 || maxAttempts < 1 || ttlMillis < 1L) throw new IllegalArgumentException("queue limits must be positive");
        this.capacity = capacity;
        this.maxAttempts = maxAttempts;
        this.ttlMillis = ttlMillis;
    }

    public synchronized boolean offer(K key, V value, long now) {
        if (key == null || value == null) return false;
        prune(now);
        Entry<K, V> old = entries.get(key);
        if (old != null) {
            old.value = value;
            return true;
        }
        if (entries.size() >= capacity) {
            rejected++;
            return false;
        }
        entries.put(key, new Entry<>(key, value, now));
        return true;
    }

    public synchronized List<Lease<K, V>> claim(int limit, long now, Predicate<K> matches) {
        prune(now);
        List<Lease<K, V>> result = new ArrayList<>();
        if (limit <= 0 || matches == null) return result;
        for (Entry<K, V> e : entries.values()) {
            if (result.size() >= limit) break;
            if (!e.inFlight && now >= e.nextAt && matches.test(e.key)) {
                e.inFlight = true;
                result.add(new Lease<>(e));
            }
        }
        return result;
    }

    public synchronized boolean settle(Lease<K, V> lease, Outcome outcome, long now) {
        prune(now);
        if (lease == null || outcome == null) return false;
        Entry<K, V> e = lease.entry;
        if (entries.get(e.key) != e || !e.inFlight) return false;
        e.inFlight = false;
        if (outcome == Outcome.ACK) {
            entries.remove(e.key);
            acknowledged++;
            return true;
        }
        if (outcome == Outcome.DROP) {
            entries.remove(e.key);
            failed++;
            return true;
        }
        e.attempts++;
        if (e.attempts >= maxAttempts) {
            entries.remove(e.key);
            failed++;
        } else {
            long backoff = Math.min(2_000L, 100L << Math.min(4, e.attempts));
            e.nextAt = now + backoff;
        }
        return true;
    }

    public synchronized int size(long now) { prune(now); return entries.size(); }
    public synchronized long acknowledged() { return acknowledged; }
    public synchronized long expired() { return expired; }
    public synchronized long rejected() { return rejected; }
    public synchronized long failed() { return failed; }
    public synchronized void clear() { entries.clear(); }

    private void prune(long now) {
        Iterator<Entry<K, V>> it = entries.values().iterator();
        while (it.hasNext()) {
            Entry<K, V> e = it.next();
            if (now - e.createdAt >= ttlMillis) {
                it.remove();
                expired++;
            }
        }
    }

    private static final class Entry<K, V> {
        final K key;
        V value;
        final long createdAt;
        int attempts;
        long nextAt;
        boolean inFlight;
        Entry(K key, V value, long now) { this.key = key; this.value = value; this.createdAt = now; }
    }

    public static final class Lease<K, V> {
        private final Entry<K, V> entry;
        private Lease(Entry<K, V> entry) { this.entry = entry; }
        public K key() { return entry.key; }
        public V value() { return entry.value; }
        public int attempts() { return entry.attempts; }
    }
}
