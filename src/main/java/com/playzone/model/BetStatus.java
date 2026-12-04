package com.playzone.model;

/**
 * 베팅 한 건의 상태. 한 번 HELD를 벗어나면 다시 바뀌지 않는다. (중복 정산 방지)
 * name()은 DB의 horse_race_bets.status 값과 같다.
 */
public enum BetStatus {

    /** 베팅 금액이 차감되어 경주 결과를 기다리는 중 */
    HELD,

    /** 이겼다: 원금을 포함해 베팅 금액의 2배를 지급받았다 */
    WON,

    /** 졌다: 베팅 금액을 돌려받지 못한다 */
    LOST,

    /** 환불됨: 경주 취소, 오류, 재시작 등으로 베팅 금액을 전액 돌려받았다 */
    REFUNDED
}
