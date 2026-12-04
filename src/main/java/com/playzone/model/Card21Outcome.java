package com.playzone.model;

/** 21점 카드게임의 승패. 플레이어 기준이다. */
public enum Card21Outcome {

    /** 플레이어 승리 */
    PLAYER_WIN,

    /** 딜러 승리 (플레이어 패배) */
    DEALER_WIN,

    /** 무승부 */
    DRAW
}
