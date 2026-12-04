package com.playzone.service;

import com.playzone.model.RacePlayer;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 확인 버튼을 기다리는 송금. 재화가 이동하기 전 단계라 메모리에만 둔다. (봇이 다시 시작되어 사라져도 손해가 없다)
 *
 * 확인과 취소는 대기 중인 송금을 원자적으로 한 번만 꺼내므로, 확인 버튼을 여러 번 동시에 눌러도 한 번만 처리된다.
 */
public class PendingTransfers {

    /** 확인 버튼이 유효한 시간 */
    public static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(60);

    /** 대기 중인 송금 한 건 */
    public record Pending(long id, long guildId, String guildName, RacePlayer sender, RacePlayer recipient,
                          long amount, long expiresAtMillis) {
    }

    public enum TakeStatus {

        /** 이번 호출로 꺼냈다 (송금을 진행하면 된다) */
        TAKEN,

        /** 명령어를 실행한 사용자가 아니다 (대기 상태는 그대로 남는다) */
        NOT_OWNER,

        /** 이미 처리, 취소, 만료된 송금이다 */
        NOT_FOUND,

        /** 유효 시간이 지났다 (이번 호출로 만료 처리되었다) */
        EXPIRED
    }

    public record TakeResult(TakeStatus status, Pending pending) {
    }

    private final Clock clock;
    private final AtomicLong ids;
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();

    public PendingTransfers() {
        this(Clock.systemUTC());
    }

    public PendingTransfers(Clock clock) {
        this.clock = clock;
        // 봇을 다시 시작해도 예전 버튼의 번호와 겹치지 않도록 시작 시각부터 센다.
        this.ids = new AtomicLong(clock.millis());
    }

    public Pending create(long guildId, String guildName, RacePlayer sender, RacePlayer recipient, long amount) {
        Pending created = new Pending(ids.incrementAndGet(), guildId, guildName, sender, recipient, amount,
                clock.millis() + CONFIRM_TIMEOUT.toMillis());
        pending.put(created.id(), created);
        return created;
    }

    /** 명령어를 실행한 사용자만 꺼낼 수 있다. 한 송금은 한 번만 꺼내진다. (확인과 취소 공통) */
    public TakeResult take(long id, long userId) {
        Pending found = pending.get(id);
        if (found == null) {
            return new TakeResult(TakeStatus.NOT_FOUND, null);
        }
        if (found.sender().userId() != userId) {
            return new TakeResult(TakeStatus.NOT_OWNER, found);
        }
        if (!pending.remove(id, found)) {
            return new TakeResult(TakeStatus.NOT_FOUND, null);   // 다른 요청이 먼저 꺼냈다
        }
        if (clock.millis() > found.expiresAtMillis()) {
            return new TakeResult(TakeStatus.EXPIRED, found);
        }
        return new TakeResult(TakeStatus.TAKEN, found);
    }

    /** 응답이 없는 송금을 만료시킨다. 이번 호출로 만료되었으면 그 송금을 돌려준다. */
    public Optional<Pending> expire(long id) {
        return Optional.ofNullable(pending.remove(id));
    }

    public int size() {
        return pending.size();
    }
}
