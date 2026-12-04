package com.playzone.model;

/**
 * 트럼프 카드 한 장 (조커 제외 52장 중 하나).
 *
 * @param rank 숫자 (점수를 결정한다)
 * @param suit 문양 (화면 구분용이고 점수에 영향이 없다)
 */
public record Card(CardRank rank, CardSuit suit) {

    /** 카드 점수. 문양과 무관하다. */
    public int points() {
        return rank.points();
    }

    /** 화면 표시용. 예: "Q ♥️", "10 ♠️", "A ♦️" */
    public String display() {
        return rank.label() + " " + suit.emoji();
    }

    /** DB 저장용 코드. 숫자 글자 + 문양 한 글자. 예: "QH", "10S", "AD" */
    public String code() {
        return rank.label() + suit.code();
    }

    /** 코드로 카드를 만든다. 형식이 올바르지 않으면 예외를 던진다. */
    public static Card fromCode(String code) {
        if (code == null || code.length() < 2 || code.length() > 3) {
            throw new IllegalArgumentException("올바르지 않은 카드 코드입니다: " + code);
        }
        CardRank rank = CardRank.fromLabel(code.substring(0, code.length() - 1));
        CardSuit suit = CardSuit.fromCode(code.charAt(code.length() - 1));
        return new Card(rank, suit);
    }
}
