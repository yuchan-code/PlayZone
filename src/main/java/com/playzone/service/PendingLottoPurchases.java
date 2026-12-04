package com.playzone.service;

import com.playzone.model.LottoNumbers;
import com.playzone.model.RacePlayer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 구매 확인 버튼을 기다리는 로또 구매. 재화가 이동하기 전 단계라 메모리에만 둔다. (봇 재시작으로 사라져도 손해가 없다)
 * 확인과 취소는 대기 중인 구매를 원자적으로 한 번만 꺼내므로 확인 버튼을 여러 번 눌러도 한 번만 처리된다.
 * (PendingTransfers와 같은 방식이다)
 */
public class PendingLottoPurchases {

    /** 확인 버튼이 유효한 시간 */
    public static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(60);

    public record Pending(long id, long guildId, String guildName, RacePlayer buyer, List<LottoNumbers> picks,
                          long expiresAtMillis) {

        public Pending {
            picks = List.copyOf(picks);
        }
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

    public PendingLottoPurchases() {
        this(Clock.systemUTC());
    }

    public PendingLottoPurchases(Clock clock) {
        this.clock = clock;
        this.ids = new AtomicLong(clock.millis());   // 재시작해도 예전 버튼 번호와 겹치지 않게
    }

    public Pending create(long guildId, String guildName, RacePlayer buyer, List<LottoNumbers> picks) {
        Pending created = new Pending(ids.incrementAndGet(), guildId, guildName, buyer, picks,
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
        if (found.buyer().userId() != userId) {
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
