package com.playzone.command;

import java.util.Optional;

/**
 * 카드 대결 버튼의 ID 규칙.
 *
 * - 시작 버튼:     card-start:사용자ID:만료시각:베팅금액
 *                  (예전 무료 게임 형식 card-start:사용자ID:만료시각 도 해석되며 베팅 금액은 0이다.
 *                   베팅 금액이 0인 시작 버튼은 게임을 시작하지 않고 안내만 한다.)
 * - 결과 확인 버튼: card-reveal:게임번호:사용자ID
 *
 * 주의: 버튼 ID는 Discord 클라이언트에서 읽을 수 있으므로 카드 값이나 점수, 결과를 절대 담지 않는다.
 * 숨겨진 카드는 서버의 DB에만 있고, 버튼에는 게임 번호만 들어간다.
 * 시작 버튼의 베팅 금액은 안내용일 뿐이고, 실제 차감 전에 서비스가 금액과 잔액을 다시 검사한다.
 */
public final class CardDuelCustomId {

    private static final String START_PREFIX = "card-start:";
    private static final String REVEAL_PREFIX = "card-reveal:";

    private CardDuelCustomId() {
    }

    /**
     * 시작 버튼에 담기는 정보.
     *
     * @param userId          /카드대결을 실행한 사용자 (이 사용자만 시작할 수 있다)
     * @param expiresAtMillis 이 시각이 지나면 시작 버튼이 유효하지 않다
     * @param betAmount       베팅 금액(원). 0이면 예전에 게시된 무료 버튼(지금은 시작할 수 없다)
     */
    public record Start(long userId, long expiresAtMillis, long betAmount) {

        /** 베팅이 걸린 버튼인지. false이면 예전 무료 버튼이다. */
        public boolean hasBet() {
            return betAmount > 0;
        }
    }

    /**
     * 결과 확인 버튼에 담기는 정보.
     *
     * @param gameId 게임 번호
     * @param userId 게임을 시작한 사용자 (이 사용자만 결과를 확인할 수 있다)
     */
    public record Reveal(long gameId, long userId) {
    }

    public static String startId(long userId, long expiresAtMillis, long betAmount) {
        return START_PREFIX + userId + ":" + expiresAtMillis + ":" + betAmount;
    }

    public static String revealId(long gameId, long userId) {
        return REVEAL_PREFIX + gameId + ":" + userId;
    }

    public static boolean isStart(String componentId) {
        return componentId != null && componentId.startsWith(START_PREFIX);
    }

    public static boolean isReveal(String componentId) {
        return componentId != null && componentId.startsWith(REVEAL_PREFIX);
    }

    /** 카드 대결의 버튼인지 */
    public static boolean isCardDuelButton(String componentId) {
        return isStart(componentId) || isReveal(componentId);
    }

    /** 시작 버튼 ID를 해석한다. 형식이 올바르지 않으면 비어 있다. */
    public static Optional<Start> parseStart(String componentId) {
        if (!isStart(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 3 && parts.length != 4) {
            return Optional.empty();
        }
        try {
            long betAmount = parts.length == 4 ? Long.parseLong(parts[3]) : 0;
            if (betAmount < 0) {
                return Optional.empty();
            }
            return Optional.of(new Start(Long.parseLong(parts[1]), Long.parseLong(parts[2]), betAmount));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 결과 확인 버튼 ID를 해석한다. 형식이 올바르지 않으면 비어 있다. */
    public static Optional<Reveal> parseReveal(String componentId) {
        if (!isReveal(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Reveal(Long.parseLong(parts[1]), Long.parseLong(parts[2])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
