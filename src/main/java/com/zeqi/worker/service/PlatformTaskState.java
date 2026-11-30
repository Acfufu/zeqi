package com.zeqi.worker.service;

import java.util.concurrent.atomic.AtomicReference;

final class PlatformTaskState {
    private enum State { IDLE, RUNNING, STOPPING }

    private final AtomicReference<State> state = new AtomicReference<>(State.IDLE);

    boolean tryStart() {
        return state.compareAndSet(State.IDLE, State.RUNNING);
    }

    boolean requestStop() {
        return state.compareAndSet(State.RUNNING, State.STOPPING);
    }

    boolean isRunning() {
        return state.get() != State.IDLE;
    }

    boolean isStopping() {
        return state.get() == State.STOPPING;
    }

    void finish() {
        state.set(State.IDLE);
    }
}
