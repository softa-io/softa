package io.softa.framework.orm.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.type.TypeReference;

/**
 * Cache service
 * Support saving, searching, and deleting cache by key.
 */
public interface CacheService {

    /**
     * Resolve the full physical key (root-key prefix applied), for callers
     * that access Redis directly, e.g. Lua scripts. Every other method of
     * this service takes the logical key and applies the prefix internally —
     * never pass a resolved key back into them, or it gets prefixed twice.
     *
     * @param key cache key
     */
    String getKeyPath(String key);

    /**
     * Save cache, use default expiration time.
     *
     * @param key    cache key
     * @param object cache object
     */
    void save(String key, Object object);

    /**
     * Save cache, specify expiration time in seconds, 0 means permanent validity.
     *
     * @param key           cache key
     * @param object        cache object
     * @param expireSeconds expiration time in seconds
     */
    void save(String key, Object object, int expireSeconds);

    /**
     * Search cache by key list.
     *
     * @param keys key list
     * @return key-value map
     */
    Map<String, Object> search(List<String> keys);

    /**
     * Check if the key exists.
     *
     * @param key cache key
     * @return true or false
     */
    boolean hasKey(String key);

    /**
     * Get cache by key.
     *
     * @param key cache key
     * @return cache
     */
    String get(String key);

    /**
     * Get cache object by key, specify class for deserialization.
     *
     * @param key    cache key
     * @param tClass class
     * @param <T>    T
     * @return cache object
     */
    <T> T get(String key, Class<T> tClass);

    /**
     * Get cache object by key, specify TypeReference for deserialization.
     *
     * @param key           cache key
     * @param typeReference TypeReference
     * @param <T>           T
     * @return cache object
     */
    <T> T get(String key, TypeReference<T> typeReference);

    /**
     * Get cache object by key, specify TypeReference for deserialization, and
     * return default value if not found.
     *
     * @param key           cache key
     * @param typeReference TypeReference
     * @param defaultValue  default value
     * @param <T>           T
     * @return cache object
     */
    <T> T get(String key, TypeReference<T> typeReference, T defaultValue);

    /**
     * Increment count.
     * If the key does not exist, set the initial value and expiration time.
     *
     * @param key            cache key
     * @param expiredSeconds expired seconds
     * @return count
     */
    Long increment(String key, long expiredSeconds);

    /**
     * Take one back from a counter {@link #increment} keeps, leaving its expiration as it was.
     * A counter that is gone stays gone: it is not brought back below zero without an expiration.
     *
     * @param key cache key
     * @return the count after the decrement, or null when there was no counter
     */
    Long decrement(String key);

    /**
     * Clear cache by key.
     *
     * @param key cache key
     */
    void clear(String key);

    /**
     * Read a string value and remove it in one atomic step: of two callers racing for the same key,
     * exactly one gets the value. For one-time tokens.
     *
     * @param key cache key
     * @return the value, or null when the key was absent
     */
    String getAndClear(String key);

    /**
     * Overwrite the value of a key that still exists, keeping the lifetime it has left, in one atomic
     * step; nothing is written when it is gone. Unlike a read followed by {@link #save}, a key removed
     * in between is not brought back.
     *
     * @param key    cache key
     * @param object the new value, serialized as {@link #save} does
     * @return whether the key was there and now holds the new value
     */
    boolean replaceIfPresent(String key, Object object);

    /**
     * Clear key list.
     *
     * @param keys key list
     * @return count
     */
    Long clear(List<String> keys);

    /**
     * Clear every key under a prefix, such as {@code "perm:"} for the permission snapshots of every
     * user of every tenant — for when a change reaches rows the caller cannot enumerate.
     * The prefix is taken literally and joined to the root key, so only this application's keys match.
     * Keys are found with SCAN and removed with UNLINK in batches, so Redis keeps serving other
     * clients while it runs.
     *
     * @param prefix key prefix, not blank
     * @return number of keys removed
     */
    long clearByPrefix(String prefix);

    /**
     * Remaining time to live of a key, in seconds.
     *
     * @param key cache key
     * @return seconds left; {@code -1} when the key never expires, {@code -2} when it does not exist
     */
    long getExpire(String key);

    /**
     * Reset the time to live of an existing key. A missing key stays missing.
     *
     * @param key           cache key
     * @param expireSeconds expiration time in seconds, positive
     */
    void expire(String key, int expireSeconds);

    /**
     * Add a member to a set and (re)set the set's time to live.
     *
     * @param key           set key
     * @param member        member to add
     * @param expireSeconds expiration time of the whole set, in seconds, positive
     */
    void addToSet(String key, String member, int expireSeconds);

    /**
     * Add a member to a set that may hold at most {@code maxSize} members, in one atomic step: of two
     * callers racing for the last place, exactly one gets it. A member already present is accepted
     * without counting again. The set expires {@code expireSeconds} after its first member.
     *
     * @return whether the member is in the set now; false when it was full
     */
    boolean addToBoundedSet(String key, String member, int maxSize, int expireSeconds);

    /**
     * Remove a member from a set. Removing the last member removes the set.
     *
     * @param key    set key
     * @param member member to remove
     */
    void removeFromSet(String key, String member);

    /**
     * All members of a set; empty when the set does not exist.
     *
     * @param key set key
     * @return the members
     */
    Set<String> getSetMembers(String key);

}
