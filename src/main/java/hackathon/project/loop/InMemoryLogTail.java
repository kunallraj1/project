package hackathon.project.loop;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import jakarta.annotation.PostConstruct;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ring-buffer log appender wired into the root Logback logger at startup.
 *
 * Backs the {@code GET /logs} endpoint so the UI can show log lines without anyone
 * tailing a terminal. Capped at {@code CAPACITY} entries to bound memory.
 *
 * The appender is registered programmatically in {@link #register()} so we don't need a
 * {@code logback-spring.xml}.
 */
@Component
public class InMemoryLogTail extends UnsynchronizedAppenderBase<ILoggingEvent> {

    public static final int CAPACITY = 1000;

    public record Entry(long seq, Instant ts, String level, String logger, String message) {}

    private final Deque<Entry> buffer = new ArrayDeque<>(CAPACITY);
    private final AtomicLong seq = new AtomicLong();
    private final Object lock = new Object();

    @PostConstruct
    void register() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        setContext(root.getLoggerContext());
        setName("in-memory-tail");
        start();
        root.addAppender(this);
    }

    @Override
    protected void append(ILoggingEvent event) {
        Entry e = new Entry(
                seq.incrementAndGet(),
                event.getInstant(),
                event.getLevel().toString(),
                shortLogger(event.getLoggerName()),
                event.getFormattedMessage());
        synchronized (lock) {
            if (buffer.size() >= CAPACITY) {
                buffer.pollFirst();
            }
            buffer.addLast(e);
        }
    }

    /** Returns entries with {@code seq > since}, in chronological order. */
    public List<Entry> tail(long since, int limit) {
        List<Entry> out;
        synchronized (lock) {
            out = new ArrayList<>(buffer);
        }
        return out.stream()
                .filter(e -> e.seq() > since)
                .skip(Math.max(0, out.size() - since - limit > 0 ? out.size() - limit : 0))
                .toList();
    }

    public long latestSeq() {
        return seq.get();
    }

    /** Trim a fully-qualified logger name to a compact form ("h.p.l.ReassignmentEventListener"). */
    private static String shortLogger(String full) {
        if (full == null || full.isEmpty()) return "";
        int lastDot = full.lastIndexOf('.');
        if (lastDot < 0) return full;
        String cls = full.substring(lastDot + 1);
        String pkg = full.substring(0, lastDot);
        StringBuilder sb = new StringBuilder();
        for (String seg : pkg.split("\\.")) {
            if (seg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('.');
            sb.append(seg.charAt(0));
        }
        return sb.length() == 0 ? cls : sb + "." + cls;
    }
}
