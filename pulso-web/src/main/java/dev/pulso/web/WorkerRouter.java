package dev.pulso.web;

import java.util.concurrent.atomic.AtomicInteger;

final class WorkerRouter {
    private final WorkerClient stable;
    private final WorkerClient canary;
    private final AtomicInteger calls = new AtomicInteger();

    WorkerRouter(WorkerClient stable, WorkerClient canary) {
        this.stable = stable;
        this.canary = canary;
    }

    WorkerClient.Result check() {
        if (canary != null && calls.getAndUpdate(previous -> (previous + 1) % 5) == 4) {
            return canary.check();
        }
        return stable.check();
    }
}
