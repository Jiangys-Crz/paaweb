package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Bounded, short-lived text/media references for moderation. All state is local to this bot process. */
final class BotConversationInbox {
    private static final Duration WINDOW = Duration.ofSeconds(90);
    private static final Duration QUIET = Duration.ofMillis(1500);
    private static final Duration MAX_WAIT = Duration.ofSeconds(3);
    private static final int BATCH_SIZE = 6;
    private static final int MAX_SENDERS = 2048;
    private static final int MAX_PENDING = 4096;
    private static final int MAX_PENDING_PER_SENDER = 64;
    private static final int MAX_IDS_PER_SENDER = 512;

    enum Offer { ACCEPTED, DUPLICATE, EXPIRED, SATURATED }
    record Batch(List<GroupMessage> context, List<GroupMessage> fresh) {}
    record Stats(long accepted, long duplicates, long expired, long saturated, int queued, int inFlight, int senders) {}
    private record Sender(String appId, String groupId, String userId) {
        static Sender of(GroupMessage m) { return new Sender(m.appId(), m.groupId(), m.userId()); }
    }
    private record Entry(GroupMessage message, Instant received) {}
    private record Wake(Sender sender, Instant at, long sequence) {}
    private static final class Stream {
        final ArrayDeque<Entry> pending = new ArrayDeque<>();
        final List<GroupMessage> history = new ArrayList<>(BATCH_SIZE);
        final Map<String, Instant> seen = new HashMap<>();
        Wake wake;
        Batch active;
        boolean forgetActive;
    }

    private final Clock clock;
    private final Map<Sender, Stream> streams = new HashMap<>();
    private final TreeSet<Wake> ready = new TreeSet<>(Comparator.comparing(Wake::at).thenComparingLong(Wake::sequence));
    private final int senderLimit;
    private final int pendingLimit;
    private Instant nextSweep = Instant.MIN;
    private long sequence, accepted, duplicates, expired, saturated;
    private int queued, inFlight;

    BotConversationInbox() { this(Clock.systemUTC()); }
    BotConversationInbox(Clock clock) { this(clock, MAX_SENDERS, MAX_PENDING); }
    BotConversationInbox(Clock clock, int senderLimit, int pendingLimit) {
        this.clock = clock;
        this.senderLimit = senderLimit;
        this.pendingLimit = pendingLimit;
    }

    synchronized Offer offer(GroupMessage message) {
        Instant now = clock.instant();
        sweep(now);
        if (message == null || message.sentAt() == null || message.sentAt().isAfter(now.plusSeconds(5))
                || !message.sentAt().isAfter(now.minus(WINDOW)) || message.appId() == null || message.groupId() == null
                || message.userId() == null || message.messageId() == null || message.messageId().isBlank()) {
            expired++;
            return Offer.EXPIRED;
        }
        Sender sender = Sender.of(message);
        Stream stream = streams.get(sender);
        if (stream != null && stream.seen.containsKey(message.messageId())) {
            duplicates++;
            return Offer.DUPLICATE;
        }
        if (queued >= pendingLimit || (stream == null && streams.size() >= senderLimit)
                || (stream != null && (stream.pending.size() >= MAX_PENDING_PER_SENDER || stream.seen.size() >= MAX_IDS_PER_SENDER))) {
            saturated++;
            return Offer.SATURATED;
        }
        if (stream == null) {
            stream = new Stream();
            streams.put(sender, stream);
        }
        stream.pending.addLast(new Entry(message, now));
        stream.seen.put(message.messageId(), message.sentAt());
        accepted++;
        queued++;
        schedule(sender, stream, now);
        return Offer.ACCEPTED;
    }

    private void schedule(Sender sender, Stream stream, Instant now) {
        if (stream.active != null || stream.pending.isEmpty()) return;
        Instant first = stream.pending.getFirst().received();
        Instant limit = first.plus(MAX_WAIT);
        Instant quiet = stream.pending.getLast().received().plus(QUIET);
        Instant due = quiet.isBefore(limit) ? quiet : limit;
        if (stream.wake != null) {
            if (!stream.wake.at().isAfter(now) || stream.wake.at().equals(due)) return;
            ready.remove(stream.wake);
        }
        // Rejoin after older ready senders when a busy sender completes a batch.
        stream.wake = new Wake(sender, due.isBefore(now) ? now : due, ++sequence);
        ready.add(stream.wake);
    }

    synchronized Batch poll() {
        Instant now = clock.instant();
        sweep(now);
        Instant cutoff = now.minus(WINDOW);
        while (!ready.isEmpty() && !ready.first().at().isAfter(now)) {
            Wake wake = ready.pollFirst();
            Stream stream = streams.get(wake.sender());
            stream.wake = null;
            var fresh = new ArrayList<GroupMessage>(BATCH_SIZE);
            while (!stream.pending.isEmpty() && fresh.size() < BATCH_SIZE) {
                GroupMessage m = stream.pending.removeFirst().message();
                queued--;
                if (m.sentAt().isAfter(cutoff)) fresh.add(m);
                else expired++;
            }
            if (fresh.isEmpty()) continue;
            var context = new ArrayList<GroupMessage>(BATCH_SIZE);
            int historyStart = Math.max(0, stream.history.size() - (BATCH_SIZE - fresh.size()));
            for (int i = historyStart; i < stream.history.size(); i++) {
                GroupMessage prior = stream.history.get(i);
                if (prior.sentAt().isAfter(cutoff)) context.add(prior);
            }
            fresh.sort(Comparator.comparing(GroupMessage::sentAt));
            context.addAll(fresh);
            context.sort(Comparator.comparing(GroupMessage::sentAt));
            stream.active = new Batch(List.copyOf(context), List.copyOf(fresh));
            inFlight++;
            return stream.active;
        }
        return null;
    }

    /** Complete once per batch, even when the model or QQ fails. An old completion cannot unlock a newer batch. */
    synchronized void done(Batch batch) {
        if (batch == null || batch.fresh().isEmpty()) return;
        Sender sender = Sender.of(batch.fresh().getFirst());
        Stream stream = streams.get(sender);
        if (stream == null || stream.active != batch) return;
        stream.history.clear();
        if (!stream.forgetActive) stream.history.addAll(batch.context());
        stream.active = null;
        stream.forgetActive = false;
        inFlight--;
        schedule(sender, stream, clock.instant());
    }

    synchronized void clear(String appId, String groupId) {
        var iter = streams.entrySet().iterator();
        while (iter.hasNext()) {
            var entry = iter.next();
            Sender sender = entry.getKey();
            if (!sender.appId().equals(appId) || !sender.groupId().equals(groupId)) continue;
            Stream stream = entry.getValue();
            if (stream.wake != null) ready.remove(stream.wake);
            queued -= stream.pending.size();
            if (stream.active == null) iter.remove();
            else {
                stream.pending.clear();
                stream.history.clear();
                stream.forgetActive = true;
            }
        }
    }

    synchronized Stats stats() {
        sweep(clock.instant());
        return new Stats(accepted, duplicates, expired, saturated, queued, inFlight, streams.size());
    }

    private void sweep(Instant now) {
        if (now.isBefore(nextSweep)) return;
        nextSweep = now.plusSeconds(1);
        Instant cutoff = now.minus(WINDOW);
        var iter = streams.entrySet().iterator();
        while (iter.hasNext()) {
            Stream stream = iter.next().getValue();
            stream.seen.values().removeIf(at -> !at.isAfter(cutoff));
            stream.history.removeIf(m -> !m.sentAt().isAfter(cutoff));
            int before = stream.pending.size();
            stream.pending.removeIf(e -> !e.message().sentAt().isAfter(cutoff));
            int removed = before - stream.pending.size();
            queued -= removed;
            expired += removed;
            if (stream.pending.isEmpty() && stream.wake != null) {
                ready.remove(stream.wake);
                stream.wake = null;
            }
            if (stream.seen.isEmpty() && stream.active == null && stream.pending.isEmpty()) iter.remove();
        }
    }
}
