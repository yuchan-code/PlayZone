package com.playzone.service;

import java.util.HashSet;
import java.util.Set;

/**
 * 지금 진행 중인 경주를 기록해서, 중복 시작과 과도한 동시 진행을 막는 클래스.
 *
 * - 같은 선택 메시지로 경주를 두 번 시작할 수 없다. (버튼 연타 방지)
 * - 한 서버에서 한 사용자는 동시에 경주를 하나만 진행할 수 있다.
 * - 동시에 진행되는 경주의 전체 수를 제한한다. (Discord 메시지 수정 요청이 폭증하지 않도록)
 *
 * 여러 스레드가 동시에 호출하므로 모든 메서드가 synchronized이다.
 */
public class ActiveRaceRegistry {

    /** 경주를 시작할 수 있는지에 대한 결과 */
    public enum AcquireResult {
        ACQUIRED,
        MESSAGE_ALREADY_STARTED,
        USER_BUSY,
        TOO_MANY_RACES
    }

    private final int maxConcurrentRaces;
    private final Set<String> busyUsers = new HashSet<>();
    private final Set<Long> startedMessages = new HashSet<>();

    public ActiveRaceRegistry(int maxConcurrentRaces) {
        this.maxConcurrentRaces = maxConcurrentRaces;
    }

    /** 경주 시작을 시도한다. ACQUIRED이면 경주가 끝날 때 반드시 release()를 호출해야 한다. */
    public synchronized AcquireResult tryAcquire(long guildId, long userId, long messageId) {
        if (startedMessages.contains(messageId)) {
            return AcquireResult.MESSAGE_ALREADY_STARTED;
        }
        if (busyUsers.contains(userKey(guildId, userId))) {
            return AcquireResult.USER_BUSY;
        }
        if (busyUsers.size() >= maxConcurrentRaces) {
            return AcquireResult.TOO_MANY_RACES;
        }
        startedMessages.add(messageId);
        busyUsers.add(userKey(guildId, userId));
        return AcquireResult.ACQUIRED;
    }

    /** 경주가 끝났거나 중단되었을 때 호출한다. 여러 번 호출해도 안전하다. */
    public synchronized void release(long guildId, long userId, long messageId) {
        startedMessages.remove(messageId);
        busyUsers.remove(userKey(guildId, userId));
    }

    /** 현재 진행 중인 경주 수 */
    public synchronized int activeCount() {
        return busyUsers.size();
    }

    private static String userKey(long guildId, long userId) {
        return guildId + ":" + userId;
    }
}
