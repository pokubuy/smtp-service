package org.pokubuy.notifications;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

@Component
final class QueueMetrics implements MeterBinder {
    private final EmailQueue queue;

    QueueMetrics(EmailQueue queue) {
        this.queue = queue;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("notifications.queue.messages", queue, q -> q.countActive(EmailQueue.State.QUEUED))
                .tag("state", "QUEUED").register(registry);
        Gauge.builder("notifications.queue.messages", queue, q -> q.countActive(EmailQueue.State.SENDING))
                .tag("state", "SENDING").register(registry);
        Gauge.builder("notifications.queue.oldest.pending", queue, EmailQueue::oldestPendingSeconds)
                .baseUnit("seconds").register(registry);
    }
}
