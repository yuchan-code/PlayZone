package com.playzone.model;

/**
 * 트럼프 카드의 문양. 문양은 화면에서 카드를 구분하는 용도로만 쓰이고 점수에는 영향을 주지 않는다.
 */
public enum CardSuit {

    /** ♠ 스페이드 (검은색) */
    SPADE("\u2660\uFE0F", 'S', "스페이드", false),

    /** ♥ 하트 (빨간색) */
    HEART("\u2665\uFE0F", 'H', "하트", true),

    /** ♦ 다이아몬드 (빨간색) */
    DIAMOND("\u2666\uFE0F", 'D', "다이아몬드", true),

    /** ♣ 클로버 (검은색) */
    CLUB("\u2663\uFE0F", 'C', "클로버", false);

    private final String emoji;
    private final char code;
    private final String displayName;
    private final boolean red;

    CardSuit(String emoji, char code, String displayName, boolean red) {
        this.emoji = emoji;
        this.code = code;
        this.displayName = displayName;
        this.red = red;
    }

    /** 화면에 표시하는 문양 (이모지 형태라서 하트, 다이아몬드는 빨간색, 스페이드, 클로버는 검은색으로 보인다) */
    public String emoji() {
        return emoji;
    }

    /** DB 저장용 한 글자 코드 (S, H, D, C) */
    public char code() {
        return code;
    }

    /** 한글 이름 */
    public String displayName() {
        return displayName;
    }

    /** 빨간색 문양인지 (하트, 다이아몬드) */
    public boolean isRed() {
        return red;
    }

    /** 코드 한 글자로 문양을 찾는다. 없으면 예외를 던진다. */
    public static CardSuit fromCode(char code) {
        for (CardSuit suit : values()) {
            if (suit.code == code) {
                return suit;
            }
        }
        throw new IllegalArgumentException("존재하지 않는 문양 코드입니다: " + code);
    }
}
