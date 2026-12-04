package com.playzone.model;

/**
 * 경마에 참가하는 말.
 *
 * 두 말은 이름과 모양만 다를 뿐 능력은 완전히 같다. (특정 말이 유리하지 않다)
 */
public enum Horse {

    WHITE(1, "백마", "⬜"),
    BLACK(2, "흑마", "⬛");

    private final int number;
    private final String displayName;
    private final String trailEmoji;

    Horse(int number, String displayName, String trailEmoji) {
        this.number = number;
        this.displayName = displayName;
        this.trailEmoji = trailEmoji;
    }

    /** 말 번호 (1, 2) */
    public int number() {
        return number;
    }

    /** 말 이름 (예: "백마") */
    public String displayName() {
        return displayName;
    }

    /** 말이 지나간 자리를 표시하는 이모지 */
    public String trailEmoji() {
        return trailEmoji;
    }

    /** "1번 백마" 형식의 표시 이름 */
    public String label() {
        return number + "번 " + displayName;
    }

    /** 상대 말. AI는 사용자가 고른 말의 상대 말을 선택한다. */
    public Horse opposite() {
        return this == WHITE ? BLACK : WHITE;
    }

    /** 번호로 말을 찾는다. 1 또는 2가 아니면 예외를 던진다. */
    public static Horse fromNumber(int number) {
        for (Horse horse : values()) {
            if (horse.number == number) {
                return horse;
            }
        }
        throw new IllegalArgumentException("존재하지 않는 말 번호입니다: " + number);
    }
}
