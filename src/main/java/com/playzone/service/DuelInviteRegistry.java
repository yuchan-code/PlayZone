package com.playzone.service;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 같은 서버 사용자끼리의 1대1 대결(경마, 카드 대결) 초대를 관리하는 공통 클래스.
 *
 * - 초대 단계에서는 재화가 이동하지 않으므로 상태를 메모리에만 둔다. 봇이 다시 시작되어 사라져도 손해가 없다.
 * - 한 사용자는 한 서버에서 "초대 중이거나 대결 중인 건"을 하나만 가진다. (초대한 쪽, 받은 쪽 모두)
 * - 수락은 초대받은 사용자만 할 수 있고, 한 초대는 한 번만 수락된다. (버튼 연타, 동시 클릭 방지)
 * - 대결 중 표시는 대결이 끝날 때 finish()로 풀린다. 혹시 풀지 못해도 DUEL_LOCK_TIMEOUT 뒤에는 자동으로 풀린다.
 *
 * 여러 스레드가 동시에 호출하므로 모든 메서드가 synchronized이다.
 */
public class DuelInviteRegistry {

    /** 초대가 유효한 시간 */
    public static final Duration INVITE_TIMEOUT = Duration.ofSeconds(60);

    /** 수락 후 대결 중 표시가 자동으로 풀리기까지의 최대 시간 (정상이라면 그 전에 finish()로 풀린다) */
    public static final Duration DUEL_LOCK_TIMEOUT = Duration.ofMinutes(15);

    /** 대결 종류 */
    public enum Game {
        HORSE_RACE,
        CARD_DUEL
    }

    /** 초대 한 건 */
    public record Invite(long id, Game game, long guildId, long challengerId, long opponentId,
                         long amount, long expiresAtMillis) {

        public boolean involves(long userId) {
            return challengerId == userId || opponentId == userId;
        }
    }

    public enum CreateStatus {
        CREATED,
        SELF,
        CHALLENGER_BUSY,
        OPPONENT_BUSY
    }

    public record CreateResult(CreateStatus status, Invite invite) {
    }

    public enum AnswerStatus {

        /** 이번 호출로 수락(또는 거절)되었다 */
        DONE,

        /** 초대받은 사용자가 아니다 */
        NOT_OPPONENT,

        /** 이미 수락, 거절, 만료된 초대이거나 없는 초대이다 */
        NOT_PENDING,

        /** 유효 시간이 지났다 (이번 호출로 만료 처리되었다) */
        EXPIRED
    }

    public record AnswerResult(AnswerStatus status, Invite invite) {
    }

    private final Clock clock;
    /** 초대 번호. 봇을 다시 시작해도 예전 버튼의 번호와 겹치지 않도록 시작 시각부터 센다. */
    private final AtomicLong ids;
    private final Map<Long, Invite> pending = new HashMap<>();
    /** "서버:사용자" → 이 시각까지 바쁨(초대 중 또는 대결 중) */
    private final Map<String, Long> busyUntil = new HashMap<>();

    public DuelInviteRegistry() {
        this(Clock.systemUTC());
    }

    public DuelInviteRegistry(Clock clock) {
        this.clock = clock;
        this.ids = new AtomicLong(clock.millis());
    }

    /** 초대를 만든다. 두 사용자 모두 다른 초대나 대결이 없어야 한다. */
    public synchronized CreateResult create(Game game, long guildId, long challengerId, long opponentId,
                                            long amount) {
        if (challengerId == opponentId) {
            return new CreateResult(CreateStatus.SELF, null);
        }
        if (isBusy(guildId, challengerId)) {
            return new CreateResult(CreateStatus.CHALLENGER_BUSY, null);
        }
        if (isBusy(guildId, opponentId)) {
            return new CreateResult(CreateStatus.OPPONENT_BUSY, null);
        }
        long expiresAt = clock.millis() + INVITE_TIMEOUT.toMillis();
        Invite invite = new Invite(ids.incrementAndGet(), game, guildId, challengerId, opponentId, amount, expiresAt);
        pending.put(invite.id(), invite);
        // 초대가 만료되면 바쁨 표시도 자연히 풀리도록 만료 시각까지만 바쁘게 둔다.
        busyUntil.put(key(guildId, challengerId), expiresAt);
        busyUntil.put(key(guildId, opponentId), expiresAt);
        return new CreateResult(CreateStatus.CREATED, invite);
    }

    /** 초대받은 사용자가 수락한다. 한 초대는 한 번만 수락된다. 수락하면 두 사용자는 대결 중이 된다. */
    public synchronized AnswerResult accept(long inviteId, long userId) {
        AnswerResult check = checkAnswer(inviteId, userId);
        if (check != null) {
            return check;
        }
        Invite invite = pending.remove(inviteId);
        long lockUntil = clock.millis() + DUEL_LOCK_TIMEOUT.toMillis();
        busyUntil.put(key(invite.guildId(), invite.challengerId()), lockUntil);
        busyUntil.put(key(invite.guildId(), invite.opponentId()), lockUntil);
        return new AnswerResult(AnswerStatus.DONE, invite);
    }

    /** 초대받은 사용자가 거절한다. 두 사용자의 바쁨 표시가 풀린다. 재화는 이동하지 않는다. */
    public synchronized AnswerResult decline(long inviteId, long userId) {
        AnswerResult check = checkAnswer(inviteId, userId);
        if (check != null) {
            return check;
        }
        Invite invite = pending.remove(inviteId);
        release(invite);
        return new AnswerResult(AnswerStatus.DONE, invite);
    }

    /** 아직 응답이 없는 초대를 만료시킨다. 이번 호출로 만료되었으면 그 초대를 돌려준다. */
    public synchronized Optional<Invite> expire(long inviteId) {
        Invite invite = pending.remove(inviteId);
        if (invite == null) {
            return Optional.empty();
        }
        release(invite);
        return Optional.of(invite);
    }

    /** 수락한 대결이 끝났다(정산, 환불, 취소). 두 사용자의 대결 중 표시를 푼다. 여러 번 호출해도 안전하다. */
    public synchronized void finish(Invite invite) {
        release(invite);
    }

    /** 이 사용자가 지금 초대 중이거나 대결 중인지 */
    public synchronized boolean isBusy(long guildId, long userId) {
        Long until = busyUntil.get(key(guildId, userId));
        if (until == null) {
            return false;
        }
        if (until < clock.millis()) {
            busyUntil.remove(key(guildId, userId));
            return false;
        }
        return true;
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    private AnswerResult checkAnswer(long inviteId, long userId) {
        Invite invite = pending.get(inviteId);
        if (invite == null) {
            return new AnswerResult(AnswerStatus.NOT_PENDING, null);
        }
        if (invite.opponentId() != userId) {
            return new AnswerResult(AnswerStatus.NOT_OPPONENT, invite);
        }
        if (clock.millis() > invite.expiresAtMillis()) {
            pending.remove(inviteId);
            release(invite);
            return new AnswerResult(AnswerStatus.EXPIRED, invite);
        }
        return null;
    }

    private void release(Invite invite) {
        busyUntil.remove(key(invite.guildId(), invite.challengerId()));
        busyUntil.remove(key(invite.guildId(), invite.opponentId()));
    }

    private static String key(long guildId, long userId) {
        return guildId + ":" + userId;
    }
}
