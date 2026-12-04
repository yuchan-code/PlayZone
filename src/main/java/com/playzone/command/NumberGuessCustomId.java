package com.playzone.command;

import java.util.Optional;

/**
 * 숫자 맞추기 버튼의 ID 규칙.
 *
 * - 시작 버튼: ng-start:사용자ID:만료시각:베팅금액
 * - 숫자 버튼: ng-pick:게임번호:사용자ID:고른숫자
 *
 * 주의: 버튼 ID는 Discord 클라이언트에서 읽을 수 있으므로 정답이나 결과를 절대 담지 않는다.
 * 숫자 버튼에는 그 버튼이 고르는 숫자만 들어간다. (모든 숫자 버튼이 같은 형식이라 정답을 알 수 없다)
 */
public final class NumberGuessCustomId {

    private static final String START_PREFIX = "ng-start:";
    private static final String PICK_PREFIX = "ng-pick:";

    private NumberGuessCustomId() {
    }

    /** 시작 버튼에 담기는 정보 */
    public record Start(long userId, long expiresAtMillis, long betAmount) {
    }

    /** 숫자 버튼에 담기는 정보 */
    public record Pick(long gameId, long userId, int number) {
    }

    public static String startId(long userId, long expiresAtMillis, long betAmount) {
        return START_PREFIX + userId + ":" + expiresAtMillis + ":" + betAmount;
    }

    public static String pickId(long gameId, long userId, int number) {
        return PICK_PREFIX + gameId + ":" + userId + ":" + number;
    }

    public static boolean isStart(String componentId) {
        return componentId != null && componentId.startsWith(START_PREFIX);
    }

    public static boolean isPick(String componentId) {
        return componentId != null && componentId.startsWith(PICK_PREFIX);
    }

    /** 숫자 맞추기의 버튼인지 */
    public static boolean isNumberGuessButton(String componentId) {
        return isStart(componentId) || isPick(componentId);
    }

    public static Optional<Start> parseStart(String componentId) {
        if (!isStart(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            long bet = Long.parseLong(parts[3]);
            if (bet < 0) {
                return Optional.empty();
            }
            return Optional.of(new Start(Long.parseLong(parts[1]), Long.parseLong(parts[2]), bet));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    public static Optional<Pick> parsePick(String componentId) {
        if (!isPick(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Pick(Long.parseLong(parts[1]), Long.parseLong(parts[2]),
                    Integer.parseInt(parts[3])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
