package com.playzone.model;

/**
 * 유저 대결에서 두 사용자의 베팅을 동시에 만든 결과. 둘 다 성공하거나 둘 다 실패한다.
 * (/경마 베팅:금액 상대:@유저 의 유저 대결에서 사용한다.)
 *
 * @param status        결과
 * @param firstBetId    첫 번째 사용자의 베팅 번호. PLACED가 아니면 0
 * @param secondBetId   두 번째 사용자의 베팅 번호. PLACED가 아니면 0
 */
public record DuelBetPlacement(Status status, long firstBetId, long secondBetId) {

    /** 결과 종류 */
    public enum Status {
        PLACED,
        AMOUNT_TOO_LOW,
        FIRST_INSUFFICIENT_FUNDS,
        SECOND_INSUFFICIENT_FUNDS,
        FIRST_ALREADY_BETTING,
        SECOND_ALREADY_BETTING
    }

    public boolean placed() {
        return status == Status.PLACED;
    }
}
