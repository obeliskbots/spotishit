/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package org.mozilla.geckoview;

/** Asynchronous result value used by the compatibility layer's delegates.
 */
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;

public class GeckoResult<T> {
    public interface Consumer<T> {
        void accept(T value);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final List<Runnable> waiters = new ArrayList<>();
    private boolean done;
    private T value;
    private Throwable error;

    public GeckoResult() {
    }

    public static <U> GeckoResult<U> fromValue(U value) {
        GeckoResult<U> result = new GeckoResult<>();
        result.complete(value);
        return result;
    }

    public static <U> GeckoResult<U> fromException(Throwable error) {
        GeckoResult<U> result = new GeckoResult<>();
        result.completeExceptionally(error);
        return result;
    }

    public void complete(T value) {
        finish(value, null);
    }

    public void completeExceptionally(Throwable error) {
        finish(null, error == null ? new IllegalStateException("failed") : error);
    }

    private void finish(T result, Throwable failure) {
        List<Runnable> run;
        synchronized (lock) {
            if (done) {
                return;
            }
            done = true;
            value = result;
            error = failure;
            run = new ArrayList<>(waiters);
            waiters.clear();
        }
        for (Runnable item : run) {
            item.run();
        }
    }

    public boolean isComplete() {
        synchronized (lock) {
            return done;
        }
    }

    public T peek() {
        synchronized (lock) {
            return value;
        }
    }

    public GeckoResult<Void> accept(Consumer<T> onValue) {
        return accept(onValue, null);
    }

    public GeckoResult<Void> accept(Consumer<T> onValue, Consumer<Throwable> onError) {
        GeckoResult<Void> next = new GeckoResult<>();
        Runnable deliver = () -> MAIN.post(() -> {
            try {
                if (error != null) {
                    if (onError != null) {
                        onError.accept(error);
                    }
                } else if (onValue != null) {
                    onValue.accept(value);
                }
                next.complete(null);
            } catch (Throwable failure) {
                next.completeExceptionally(failure);
            }
        });
        boolean ready;
        synchronized (lock) {
            ready = done;
            if (!ready) {
                waiters.add(deliver);
            }
        }
        if (ready) {
            deliver.run();
        }
        return next;
    }
}
