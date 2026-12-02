// SPDX-License-Identifier: Apache-2.0
import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.sun.management.ThreadMXBean;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

/** Isolated process, real Agent, no OAP; publisher allocations only. */
public final class EventBenchmark {
    private static final ThreadMXBean ALLOC = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD = Thread.currentThread().getId();
    private static String mode;
    private static final int BINS = 100001; // 0.1 us bins, last bin is >= 10 ms

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        mode = args[0];
        check(ALLOC.isThreadAllocatedMemorySupported(), "allocation counter unsupported");
        ALLOC.setThreadAllocatedMemoryEnabled(true);
        long warmup = Long.parseLong(args[1]) * 1000000L;
        long measure = Long.parseLong(args[2]) * 1000000L;
        for (int n : new int[]{1, 20}) {
            try (Scenario s = new Scenario("sync" + n, n, 0, false, 0)) {
                bench(s, warmup, measure);
            }
        }
        try (Scenario s = new Scenario("compute5", 5, 0, false, 3000)) {
            bench(s, warmup, measure);
        }
        try (Scenario s = new Scenario("parent20", 20, 1, false, 0)) {
            bench(s, warmup, measure);
        }
        try (Scenario s = new Scenario("ignored20", 20, 2, false, 0)) {
            bench(s, warmup, measure);
        }
        try (Scenario s = new Scenario("async5", 5, 1, true, 0)) {
            bench(s, warmup, measure);
        }
        try (TxScenario s = new TxScenario()) {
            bench(s, warmup, measure);
        }
        System.exit(0); // Agent background services are intentionally disposable.
    }

    interface Load extends AutoCloseable {
        String name();
        void event();
        void verify(long expected);
        void probe();
        void close() throws Exception;
    }

    static final class Payload {
        final CountDownLatch done;
        final boolean probe;
        Payload(int count, boolean probe) {
            this.done = count == 0 ? null : new CountDownLatch(count);
            this.probe = probe;
        }
    }

    static final class Listener implements ApplicationListener<ApplicationEvent> {
        final int work;
        long calls;
        long state = 1;
        volatile String observed;
        Listener(int work) { this.work = work; }
        @Override public void onApplicationEvent(ApplicationEvent event) {
            Payload payload = (Payload) ((PayloadApplicationEvent<?>) event).getPayload();
            long x = state;
            for (int i = 0; i < work; i++) {
                x ^= x << 13;
                x ^= x >>> 7;
                x ^= x << 17;
            }
            state = x;
            calls++;
            if (payload.probe) {
                observed = ContextManager.isActive() ? ContextManager.activeSpan().getOperationName() : "";
            }
            if (payload.done != null) payload.done.countDown();
        }
    }

    static final class Scenario implements Load {
        final String name;
        final int parent;
        final Listener[] listeners;
        final SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        final ExecutorService pool;
        final Payload sync = new Payload(0, false);
        Scenario(String name, int count, int parent, boolean async, int work) {
            this.name = name;
            this.parent = parent;
            this.pool = async ? Executors.newFixedThreadPool(4) : null;
            if (pool != null) bus.setTaskExecutor(pool);
            listeners = new Listener[count];
            for (int i = 0; i < count; i++) {
                listeners[i] = new Listener(work);
                bus.addApplicationListener(listeners[i]);
            }
        }
        public String name() { return name; }
        public void event() { dispatch(false); }
        private void dispatch(boolean probe) {
            AbstractSpan span = parent == 0 ? null : ContextManager.createLocalSpan(parent == 2 ? "" : "bench/request");
            try {
                Payload payload = pool == null && !probe ? sync : new Payload(pool == null ? 0 : listeners.length, probe);
                bus.multicastEvent(new PayloadApplicationEvent<>(bus, payload));
                if (payload.done != null) {
                    try {
                        check(payload.done.await(10, TimeUnit.SECONDS), "async callback timeout");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
            } finally {
                if (span != null) ContextManager.stopSpan(span);
            }
        }
        public void probe() {
            dispatch(true);
            boolean listener = parent != 2 && ("full".equals(mode) || "listener".equals(mode)
                || ("active-only".equals(mode) && parent == 1));
            boolean publish = parent != 2 && pool == null && ("publish".equals(mode) || "full".equals(mode)
                || ("active-only".equals(mode) && parent == 1));
            for (Listener l : listeners) {
                String op = l.observed;
                check(op != null, "listener probe not executed");
                if (listener) check(op.startsWith("SpringEvent/listener/"), name + " missing listener span: " + op);
                else if (publish) check(op.startsWith("SpringEvent/publish/"), name + " missing publish span: " + op);
                else check(!op.startsWith("SpringEvent/"), name + " unexpected event span: " + op);
            }
            check(!ContextManager.isActive(), name + " context leaked");
        }
        public void verify(long expected) {
            for (Listener l : listeners) check(l.calls == expected, name + " callback count " + l.calls + " != " + expected);
            check(!ContextManager.isActive(), name + " context leaked");
        }
        public void close() throws Exception {
            if (pool != null) {
                pool.shutdown();
                check(pool.awaitTermination(10, TimeUnit.SECONDS), "worker shutdown timeout");
            }
        }
    }

    public static final class TxProbe {
        long calls;
        boolean probe;
        String observed;
        @TransactionalEventListener
        public void receive(Payload payload) {
            calls++;
            if (probe) observed = ContextManager.activeSpan().getOperationName();
        }
    }

    static final class TxScenario implements Load {
        final AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext();
        final TxProbe listener;
        final Payload payload = new Payload(0, false);
        TxScenario() {
            app.registerBean(TransactionalEventListenerFactory.class);
            app.registerBean(TxProbe.class);
            app.refresh();
            listener = app.getBean(TxProbe.class);
        }
        public String name() { return "transaction"; }
        public void event() {
            AbstractSpan span = ContextManager.createLocalSpan("bench/request");
            TransactionSynchronizationManager.setActualTransactionActive(true);
            TransactionSynchronizationManager.initSynchronization();
            try {
                app.publishEvent(payload);
                TransactionSynchronizationUtils.invokeAfterCompletion(
                    TransactionSynchronizationManager.getSynchronizations(), TransactionSynchronization.STATUS_COMMITTED);
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
                TransactionSynchronizationManager.setActualTransactionActive(false);
                ContextManager.stopSpan(span);
            }
        }
        public void probe() {
            listener.probe = true;
            event();
            listener.probe = false;
            boolean enabled = "full".equals(mode) || "active-only".equals(mode);
            check(listener.observed != null, "transaction callback missing");
            check(listener.observed.startsWith("SpringEvent/transactional/process/") == enabled,
                "unexpected transaction span: " + listener.observed);
        }
        public void verify(long expected) {
            check(listener.calls == expected, "transaction callback count");
            check(!ContextManager.isActive(), "transaction context leaked");
        }
        public void close() { app.close(); }
    }

    static void bench(Load load, long warmup, long measure) {
        load.probe();
        long warmed = 0;
        long start = System.nanoTime();
        do {
            load.event();
            warmed++;
        } while (System.nanoTime() - start < warmup);
        long[] hist = new long[BINS];
        long before = ALLOC.getThreadAllocatedBytes(THREAD);
        check(before >= 0, "allocation counter unavailable");
        long n = 0;
        start = System.nanoTime();
        long end;
        do {
            long t = System.nanoTime();
            load.event();
            end = System.nanoTime();
            hist[(int) Math.min(BINS - 1, (end - t) / 100)]++;
            n++;
        } while (end - start < measure);
        long bytes = ALLOC.getThreadAllocatedBytes(THREAD) - before;
        load.verify(1 + warmed + n);
        System.out.printf("BENCH,%s,%d,%.2f,%.3f,%.3f,%.3f,%.2f,%d%n",
            load.name(), n, n * 1e9 / (end - start), quantile(hist, n, .50),
            quantile(hist, n, .95), quantile(hist, n, .99), (double) bytes / n, hist[BINS - 1]);
    }

    static double quantile(long[] hist, long n, double p) {
        long rank = (long) Math.ceil(n * p);
        for (int i = 0; i < hist.length; i++) {
            rank -= hist[i];
            if (rank <= 0) return i / 10.0;
        }
        throw new AssertionError("empty histogram");
    }
    static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
