package io.paymesh.domain.algorithms;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** O(1) least-recently-used cache. Never used for balances. Production would use Caffeine. */
public final class LruCache<K, V> {

    private final LinkedHashMap<K, V> map;

    public LruCache(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > capacity;
            }
        };
    }

    public synchronized Optional<V> get(K key) {
        return Optional.ofNullable(map.get(key));
    }

    public synchronized void put(K key, V value) {
        map.put(key, value);
    }

    public synchronized void invalidate(K key) {
        map.remove(key);
    }

    public synchronized int size() {
        return map.size();
    }
}
