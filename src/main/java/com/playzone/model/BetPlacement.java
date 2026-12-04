package com.playzone.model;

/**
 * 베팅을 시도한 결과.
 *
 * @param status  결과
 * @param betId   만들어진 베팅 번호. PLACED가 아니면 0
 * @param balance PLACED이면 차감 직후의 잔액, 그 외에는 현재 잔액(원)
 */
public record BetPlacement(Status status, long betId, long balance) {

    /** 베팅 시도의 결과 종류 */
    public enum Status {

        /** 베팅 금액이 차감되고 베팅이 만들어졌다 */
        PLACED,

        /** 최소 베팅 금액(1,000원) 미만이다 */
        AMOUNT_TOO_LOW,

        /** 잔액이 부족하다 */
        INSUFFICIENT_FUNDS,

        /** 이미 진행 중인 베팅이 있다 (버튼 중복 클릭 등) */
        ALREADY_BETTING
    }

    public boolean placed() {
        return status == Status.PLACED;
    }
}
