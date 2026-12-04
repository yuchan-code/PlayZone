package com.playzone.command;

import com.playzone.model.Horse;

import java.util.Optional;

/**
 * 유저 대결 버튼의 ID 규칙. (경마와 카드 대결 공통)
 *
 * - 초대 수락:   duel-accept:초대번호
 * - 초대 거절:   duel-decline:초대번호
 * - 경마 말 선택: hduel-pick:초대번호:말번호
 * - 카드 결과 확인: cpvp-reveal:게임번호
 *
 * 누가 누를 수 있는지는 버튼이 아니라 서버의 초대/대결 상태로 확인한다.
 * 숨겨진 카드나 결과는 버튼에 담지 않는다.
 */
public final class DuelCustomId {

    private static final String ACCEPT = "duel-accept:";
    private static final String DECLINE = "duel-decline:";
    private static final String HORSE_PICK = "hduel-pick:";
    private static final String CARD_REVEAL = "cpvp-reveal:";

    private DuelCustomId() {
    }

    /** 경마 말 선택 버튼 정보 */
    public record HorsePick(long inviteId, Horse horse) {
    }

    public static String acceptId(long inviteId) {
        return ACCEPT + inviteId;
    }

    public static String declineId(long inviteId) {
        return DECLINE + inviteId;
    }

    public static String horsePickId(long inviteId, Horse horse) {
        return HORSE_PICK + inviteId + ":" + horse.number();
    }

    public static String cardRevealId(long gameId) {
        return CARD_REVEAL + gameId;
    }

    public static boolean isAccept(String id) {
        return id != null && id.startsWith(ACCEPT);
    }

    public static boolean isDecline(String id) {
        return id != null && id.startsWith(DECLINE);
    }

    public static boolean isHorsePick(String id) {
        return id != null && id.startsWith(HORSE_PICK);
    }

    public static boolean isCardReveal(String id) {
        return id != null && id.startsWith(CARD_REVEAL);
    }

    /** 수락 또는 거절 버튼의 초대 번호 */
    public static Optional<Long> parseInviteId(String id) {
        String rest;
        if (isAccept(id)) {
            rest = id.substring(ACCEPT.length());
        } else if (isDecline(id)) {
            rest = id.substring(DECLINE.length());
        } else {
            return Optional.empty();
        }
        return parseLong(rest);
    }

    public static Optional<HorsePick> parseHorsePick(String id) {
        if (!isHorsePick(id)) {
            return Optional.empty();
        }
        String[] parts = id.substring(HORSE_PICK.length()).split(":");
        if (parts.length != 2) {
            return Optional.empty();
        }
        try {
            return Optional.of(new HorsePick(Long.parseLong(parts[0]), Horse.fromNumber(Integer.parseInt(parts[1]))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static Optional<Long> parseCardReveal(String id) {
        return isCardReveal(id) ? parseLong(id.substring(CARD_REVEAL.length())) : Optional.empty();
    }

    private static Optional<Long> parseLong(String text) {
        try {
            return Optional.of(Long.parseLong(text));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
