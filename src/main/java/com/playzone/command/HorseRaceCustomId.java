package com.playzone.command;

import com.playzone.model.Horse;

import java.util.Optional;

/**
 * 말 선택 버튼의 ID에 담기는 정보.
 *
 * 형식: horse-pick:사용자ID:말번호:만료시각:베팅금액
 * (예전 무료 경주 형식인 horse-pick:사용자ID:말번호:만료시각 도 해석하고, 이때 베팅 금액은 0이다.
 *  베팅 금액이 0인 버튼은 예전에 게시된 무료 버튼이므로 경주를 시작하지 않고 안내만 한다.)
 * 버튼 자체에 정보를 담아 두면 선택 화면을 위해 서버에 따로 상태를 저장하지 않아도 된다.
 * 베팅 금액은 안내용일 뿐이다. 실제 차감 전에 서비스가 금액과 잔액을 다시 검사한다.
 *
 * @param userId          /경마를 실행한 사용자 (이 사용자만 버튼을 누를 수 있다)
 * @param horse           이 버튼이 선택하는 말
 * @param expiresAtMillis 이 시각이 지나면 버튼을 눌러도 경주가 시작되지 않는다
 * @param betAmount       베팅 금액(원). 0이면 예전에 게시된 무료 버튼(지금은 시작할 수 없다)
 */
public record HorseRaceCustomId(long userId, Horse horse, long expiresAtMillis, long betAmount) {

    private static final String PREFIX = "horse-pick";

    /** 베팅이 걸린 버튼인지. false이면 예전 무료 버튼이다. */
    public boolean hasBet() {
        return betAmount > 0;
    }

    /** 버튼 ID 문자열 */
    public String toId() {
        return PREFIX + ":" + userId + ":" + horse.number() + ":" + expiresAtMillis + ":" + betAmount;
    }

    /** 말 선택 버튼의 ID인지 */
    public static boolean isHorsePick(String componentId) {
        return componentId != null && componentId.startsWith(PREFIX + ":");
    }

    /** 버튼 ID를 해석한다. 형식이 올바르지 않으면 비어 있다. */
    public static Optional<HorseRaceCustomId> parse(String componentId) {
        if (!isHorsePick(componentId)) {
            return Optional.empty();
        }
        String[] parts = componentId.split(":");
        if (parts.length != 4 && parts.length != 5) {
            return Optional.empty();
        }
        try {
            long userId = Long.parseLong(parts[1]);
            Horse horse = Horse.fromNumber(Integer.parseInt(parts[2]));
            long expiresAt = Long.parseLong(parts[3]);
            long betAmount = parts.length == 5 ? Long.parseLong(parts[4]) : 0;
            if (betAmount < 0) {
                return Optional.empty();
            }
            return Optional.of(new HorseRaceCustomId(userId, horse, expiresAt, betAmount));
        } catch (IllegalArgumentException e) {
            return Optional.empty();   // 숫자가 아니거나 존재하지 않는 말 번호
        }
    }
}
