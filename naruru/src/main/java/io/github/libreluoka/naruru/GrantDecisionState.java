package io.github.libreluoka.naruru;

import java.util.HashMap;
import java.util.Map;

final class GrantDecisionState {
    static final int STATUS_IDLE = 0;
    static final int STATUS_PENDING = 1;
    static final int STATUS_SUCCESS = 2;
    static final int STATUS_ERROR = 3;

    static final int VALUE_ALLOWED = 2;
    static final int VALUE_DENIED = 4;

    static final class Attempt {
        final String key;
        final int uid;
        final int value;
        final long token;

        Attempt(String key, int uid, int value, long token) {
            this.key = key;
            this.uid = uid;
            this.value = value;
            this.token = token;
        }
    }

    static final class Snapshot {
        final int status;
        final int value;

        Snapshot(int status, int value) {
            this.status = status;
            this.value = value;
        }
    }

    private static final class Entry {
        final int value;
        final long token;
        int status;

        Entry(int value, long token) {
            this.value = value;
            this.token = token;
            status = STATUS_PENDING;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private long nextToken = 1;

    synchronized Attempt begin(int uid, int value) {
        return begin(Integer.toString(uid), uid, value);
    }

    synchronized Attempt begin(String key, int uid, int value) {
        if (key == null || key.isEmpty()) return null;
        if (uid < 0 || (value != VALUE_ALLOWED && value != VALUE_DENIED)) {
            return null;
        }
        Entry current = entries.get(key);
        if (current != null
                && (current.status == STATUS_PENDING || current.status == STATUS_SUCCESS)) {
            return null;
        }
        long token = nextToken++;
        entries.put(key, new Entry(value, token));
        return new Attempt(key, uid, value, token);
    }

    synchronized boolean complete(Attempt attempt, boolean success) {
        if (attempt == null) {
            return false;
        }
        Entry current = entries.get(attempt.key);
        if (current == null || current.status != STATUS_PENDING
                || current.token != attempt.token || current.value != attempt.value) {
            return false;
        }
        current.status = success ? STATUS_SUCCESS : STATUS_ERROR;
        return true;
    }

    synchronized void reconcile(int uid, int actualValue) {
        reconcile(Integer.toString(uid), actualValue);
    }

    synchronized void reconcile(String key, int actualValue) {
        Entry current = entries.get(key);
        if (current != null && current.status == STATUS_SUCCESS
                && actualValue == current.value) {
            entries.remove(key);
        }
    }

    synchronized Snapshot snapshot(int uid) {
        return snapshot(Integer.toString(uid));
    }

    synchronized Snapshot snapshot(String key) {
        Entry current = entries.get(key);
        return current == null
                ? new Snapshot(STATUS_IDLE, 0)
                : new Snapshot(current.status, current.value);
    }

    synchronized void clear() {
        entries.clear();
    }
}
