package com.playzone.model;

/**
 * /내정보 통합 전적에서 다루는 게임 종류.
 */
public enum GameType {

    HORSE_RACE("경마"),
    CARD_DUEL("카드 대결"),
    CARD21("카드21"),
    NUMBER_GUESS("숫자 맞추기");

    private final String displayName;

    GameType(String displayName) {
        this.displayName = displayName;
    }

    /** 화면에 보여줄 이름 (예: "카드 대결") */
    public String displayName() {
        return displayName;
    }

    /** 화면에 보여줄 이름 (label과 displayName은 같다) */
    public String label() {
        return displayName;
    }
}
