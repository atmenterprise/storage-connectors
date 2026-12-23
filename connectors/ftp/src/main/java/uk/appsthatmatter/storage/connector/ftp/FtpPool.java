package uk.appsthatmatter.storage.connector.ftp;

import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.StorageException.Reason;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A bounded set of logged-in connections. An FTP connection carries one transfer at a time, so a transfer keeps its
 * {@link Lease} until it completes; others wait for a free connection, but not forever.
 */
final class FtpPool implements AutoCloseable {
    /** Idle connections are checked before use when they have been idle for longer than this. */
    private static final long TRUSTED_IDLE_NANOS = TimeUnit.SECONDS.toNanos(1);

    @FunctionalInterface
    interface Opener {
        FtpSession open() throws StorageException;
    }

    private record Idle(FtpSession session, long since) {}

    private final Opener opener;
    private final int size;
    private final Duration wait;
    private final Semaphore permits;
    private final Deque<Idle> idle = new ArrayDeque<>();
    private boolean closed;

    FtpPool(Opener opener, int size, Duration wait) {
        this.opener = opener;
        this.size = size;
        this.wait = wait;
        this.permits = new Semaphore(size, true);
    }

    Lease acquire() throws StorageException {
        try {
            if (!permits.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new StorageException(Reason.COMMUNICATION, "All " + size + " connections to the FTP server are in use; "
                        + "try again later, or raise the max-connections setting if the server allows more");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new StorageException(Reason.OTHER, "Interrupted while waiting for an FTP connection", interrupted);
        }
        try {
            return new Lease(take());
        } catch (IOException | RuntimeException failure) {
            permits.release();
            throw failure;
        }
    }

    private FtpSession take() throws StorageException {
        while (true) {
            Idle candidate;
            synchronized (this) {
                if (closed) throw new StorageException(Reason.OTHER, "The connection is closed");
                candidate = idle.pollFirst();
            }
            if (candidate == null) return opener.open();
            FtpSession session = candidate.session();
            boolean recent = System.nanoTime() - candidate.since() < TRUSTED_IDLE_NANOS;
            if (session.spent()) {
                session.discard();
            } else if (recent || session.alive()) {
                return session;
            } else {
                // The others have been idle for longer, so do not wait for each of them too.
                session.discard();
                dropIdle();
            }
        }
    }

    private void giveBack(FtpSession session) {
        boolean keep = false;
        if (!session.broken()) {
            synchronized (this) {
                keep = !closed;
                if (keep) idle.addFirst(new Idle(session, System.nanoTime()));
            }
        }
        if (!keep) session.discard();
        permits.release();
    }

    /** Drops the idle connections now, and the others when their transfers end. */
    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        dropIdle();
    }

    private void dropIdle() {
        ArrayDeque<Idle> remaining;
        synchronized (this) {
            remaining = new ArrayDeque<>(idle);
            idle.clear();
        }
        for (Idle entry : remaining) entry.session().discard();
    }

    /** The right to use one connection, until closed. */
    final class Lease implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile FtpSession session;

        private Lease(FtpSession session) { this.session = session; }

        /** The connection, replaced by a new one when it broke. */
        FtpSession session() throws StorageException {
            if (session.broken()) {
                session.discard();
                session = opener.open();
            }
            return session;
        }

        /** Drops the connection, which ends a transfer that is still running, and gives up the lease. */
        void discard() {
            session.discard();
            close();
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) giveBack(session);
        }
    }
}
