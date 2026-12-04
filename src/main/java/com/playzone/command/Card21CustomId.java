package com.playzone.command;

import java.util.Optional;

/**
 * 21점 카드게임 버튼의 custom id를 만들고 해석하는 클래스.
 *
 * 형식
 * - 게임 시작: "c21-start:사용자ID:만료시각(epoch 밀리초):베팅금액"  (베팅금액 0 = 예전에 게시된 무료 버튼, 지금은 시작할 수 없다)
 * - 진행:     "c21-hit:게임번호:사용자ID", "c21-stand:게임번호:사용자ID"
 * 사용자 ID가 들어 있어서 리스너가 서비스를 부르기 전에 다른 사용자의 클릭을 걸러낼 수 있다.
 */
public final class Card21CustomId {

    private static final String START_PREFIX = "c21-start:";
    private static final String HIT_PREFIX = "c21-hit:";
    private static final String STAND_PREFIX = "c21-stand:";

    /** 진행 버튼 동작 */
    public enum Move {
        HIT,
        STAND
    }

    /** 해석한 진행 버튼 정보 */
    public record Parsed(Move move, long gameId, long userId) {
    }

    /** 해석한 시작 버튼 정보 */
    public record Start(long userId, long expiresAtMillis, long betAmount) {
    }

    private Card21CustomId() {
    }

    public static String startId(long userId, long expiresAtMillis, long betAmount) {
        return START_PREFIX + userId + ":" + expiresAtMillis + ":" + betAmount;
    }

    public static String hitId(long gameId, long userId) {
        return HIT_PREFIX + gameId + ":" + userId;
    }

    public static String standId(long gameId, long userId) {
        return STAND_PREFIX + gameId + ":" + userId;
    }

    /** 21점 카드게임의 버튼인지 (다른 기능의 버튼은 무시하기 위해) */
    public static boolean isCard21Button(String componentId) {
        return isStart(componentId) || (componentId != null
                && (componentId.startsWith(HIT_PREFIX) || componentId.startsWith(STAND_PREFIX)));
    }

    /** 게임 시작 버튼인지 */
    public static boolean isStart(String componentId) {
        return componentId != null && componentId.startsWith(START_PREFIX);
    }

    /** 시작 버튼을 해석한다. 형식이 올바르지 않으면 비어 있다. */
    public static Optional<Start> parseStart(String componentId) {
        if (!isStart(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            long betAmount = Long.parseLong(parts[3]);
            if (betAmount < 0) {
                return Optional.empty();
            }
            return Optional.of(new Start(Long.parseLong(parts[1]), Long.parseLong(parts[2]), betAmount));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 진행 버튼을 해석한다. 형식이 올바르지 않으면 비어 있다. */
    public static Optional<Parsed> parse(String componentId) {
        if (!isCard21Button(componentId) || isStart(componentId)) {
            return Optional.empty();
        }
        Move move = componentId.startsWith(HIT_PREFIX) ? Move.HIT : Move.STAND;
        String[] parts = componentId.split(":");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Parsed(move, Long.parseLong(parts[1]), Long.parseLong(parts[2])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
