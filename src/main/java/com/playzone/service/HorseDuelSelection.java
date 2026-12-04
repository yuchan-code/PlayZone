package com.playzone.service;

import com.playzone.model.Horse;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 경마 유저 대결에서 두 사용자가 각자 말을 고르는 단계의 상태. (베팅은 이미 차감된 상태)
 *
 * - 각 사용자는 한 번만, 서로 다른 말만 고를 수 있다. 먼저 고른 말은 다른 사람이 고를 수 없다.
 * - 두 사람이 동시에 같은 말을 눌러도 한 명만 선택된다. (synchronized)
 * - 선택이 끝나거나(둘 다 고름) 시간 초과로 닫히면(close) 더 이상 바뀌지 않는다.
 *   "둘 다 고름"과 "시간 초과로 닫힘"은 둘 중 하나만 일어난다.
 */
public class HorseDuelSelection {

    public enum PickStatus {

        /** 선택되었고 아직 상대가 고르지 않았다 */
        PICKED,

        /** 선택되었고 이번 선택으로 두 사람 모두 골랐다 (경주를 시작하면 된다) */
        BOTH_PICKED,

        /** 대결 참가자가 아니다 */
        NOT_PARTICIPANT,

        /** 이미 말을 골랐다 */
        ALREADY_PICKED,

        /** 상대가 이미 고른 말이다 */
        HORSE_TAKEN,

        /** 선택 단계가 끝났다 (시간 초과 등) */
        CLOSED
    }

    private final long challengerId;
    private final long opponentId;
    private final Map<Long, Horse> picks = new HashMap<>();
    private final Map<Horse, Long> owners = new EnumMap<>(Horse.class);
    private boolean closed;

    public HorseDuelSelection(long challengerId, long opponentId) {
        if (challengerId == opponentId) {
            throw new IllegalArgumentException("같은 사용자끼리는 대결할 수 없습니다.");
        }
        this.challengerId = challengerId;
        this.opponentId = opponentId;
    }

    public synchronized PickStatus pick(long userId, Horse horse) {
        if (userId != challengerId && userId != opponentId) {
            return PickStatus.NOT_PARTICIPANT;
        }
        if (closed) {
            return PickStatus.CLOSED;
        }
        if (picks.containsKey(userId)) {
            return PickStatus.ALREADY_PICKED;
        }
        if (owners.containsKey(horse)) {
            return PickStatus.HORSE_TAKEN;
        }
        picks.put(userId, horse);
        owners.put(horse, userId);
        if (picks.size() == 2) {
            closed = true;   // 선택 완료: 시간 초과 처리가 더 이상 끼어들 수 없다
            return PickStatus.BOTH_PICKED;
        }
        return PickStatus.PICKED;
    }

    /**
     * 시간 초과로 선택 단계를 닫는다.
     *
     * @return 이번 호출로 닫혔으면 true (환불하면 된다). 이미 둘 다 골랐거나 닫혀 있으면 false
     */
    public synchronized boolean close() {
        if (closed) {
            return false;
        }
        closed = true;
        return true;
    }

    public synchronized Optional<Horse> horseOf(long userId) {
        return Optional.ofNullable(picks.get(userId));
    }

    /** 이 말을 고른 사용자 */
    public synchronized Optional<Long> ownerOf(Horse horse) {
        return Optional.ofNullable(owners.get(horse));
    }

    public long challengerId() {
        return challengerId;
    }

    public long opponentId() {
        return opponentId;
    }
}
