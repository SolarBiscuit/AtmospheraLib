package com.solarbiscuit.atmosphera.lib.util;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A queue that keeps only the latest value per key (0.12.0, from Lumis 0.13.2): producer threads (NeoVoxy's mesh
 * threads) report per key, one consumer (the render thread) takes them within a budget. A key reported again before it
 * was taken replaces its waiting value, so the backlog is bounded by the number of keys, not of reports. Keys come out
 * in the order they were first queued.
 */
public final class LatestQueue<T> {
    private final ConcurrentHashMap<Long, T> latest = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Long> order = new ConcurrentLinkedQueue<>();

    /** Queues a value, replacing one still waiting under the same key. Any thread. */
    public void offer(long key, T value) {
        Long boxed = key;
        if (latest.put(boxed, value) == null) {
            order.add(boxed);
        }
    }

    /** The next waiting value, or null. Consumer thread. */
    public T poll() {
        Long key;
        while ((key = order.poll()) != null) {
            T value = latest.remove(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** Values waiting (an estimate while producers run). */
    public int size() {
        return latest.size();
    }

    /** Drops everything waiting (the order first: a value left without its key would block that key for good). */
    public void clear() {
        order.clear();
        latest.clear();
    }
}
