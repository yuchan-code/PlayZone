package com.playzone.service;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 구매 확인 버튼을 기다리는 상점 구매(로또 보너스 번호). 재화가 이동하기 전 단계라 메모리에만 둔다.
 * 확인과 취소는 대기 중인 구매를 원자적으로 한 번만 꺼내므로 확인 버튼을 여러 번 눌러도 한 번만 처리된다.
 * (PendingLottoPurchases와 같은 방식이다)
 */
public class PendingShopPurchases {

    /** 확인 버튼이 유효한 시간 */
    public static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(60);

    /** 대기 중인 보너스 번호 구매 한 건 */
    public record Pending(long id, long guildId, long userId, long ticketId, int bonus, long expiresAtMillis) {
    }

    public enum TakeStatus {
        TAKEN,
        NOT_OWNER,
        NOT_FOUND,
        EXPIRED
    }

    public record TakeResult(TakeStatus status, Pending pending) {
    }

    private final Clock clock;
    private final AtomicLong ids;
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();

    public PendingShopPurchases() {
        this(Clock.systemUTC());
    }

    public PendingShopPurchases(Clock clock) {
        this.clock = clock;
        this.ids = new AtomicLong(clock.millis());   // 재시작해도 예전 버튼 번호와 겹치지 않게
    }

    public Pending create(long guildId, long userId, long ticketId, int bonus) {
        Pending created = new Pending(ids.incrementAndGet(), guildId, userId, ticketId, bonus,
                clock.millis() + CONFIRM_TIMEOUT.toMillis());
        pending.put(created.id(), created);
        return created;
    }

    /** 명령어를 실행한 사용자만 꺼낼 수 있고, 한 구매는 한 번만 꺼내진다. */
    public TakeResult take(long id, long userId) {
        Pending found = pending.get(id);
        if (found == null) {
            return new TakeResult(TakeStatus.NOT_FOUND, null);
        }
        if (found.userId() != userId) {
            return new TakeResult(TakeStatus.NOT_OWNER, found);
        }
        if (!pending.remove(id, found)) {
            return new TakeResult(TakeStatus.NOT_FOUND, null);
        }
        if (clock.millis() > found.expiresAtMillis()) {
            return new TakeResult(TakeStatus.EXPIRED, found);
        }
        return new TakeResult(TakeStatus.TAKEN, found);
    }

    public Optional<Pending> expire(long id) {
        return Optional.ofNullable(pending.remove(id));
    }
}
