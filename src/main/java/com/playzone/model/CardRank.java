package com.playzone.model;

/**
 * 트럼프 카드의 숫자(랭크)와 점수.
 *
 * 2~10은 카드 숫자 그대로이고, J는 11점, Q는 12점, K는 13점, A는 14점이다.
 */
public enum CardRank {

    TWO("2", 2),
    THREE("3", 3),
    FOUR("4", 4),
    FIVE("5", 5),
    SIX("6", 6),
    SEVEN("7", 7),
    EIGHT("8", 8),
    NINE("9", 9),
    TEN("10", 10),
    JACK("J", 11),
    QUEEN("Q", 12),
    KING("K", 13),
    ACE("A", 14);

    private final String label;
    private final int points;

    CardRank(String label, int points) {
        this.label = label;
        this.points = points;
    }

    /** 카드에 적히는 글자 (2~10, J, Q, K, A) */
    public String label() {
        return label;
    }

    /** 카드 점수 */
    public int points() {
        return points;
    }

    /** 글자로 랭크를 찾는다. 없으면 예외를 던진다. */
    public static CardRank fromLabel(String label) {
        for (CardRank rank : values()) {
            if (rank.label.equals(label)) {
                return rank;
            }
        }
        throw new IllegalArgumentException("존재하지 않는 카드 숫자입니다: " + label);
    }
}
