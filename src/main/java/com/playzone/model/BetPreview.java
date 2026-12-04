package com.playzone.model;

/**
 * 베팅 금액이 유효한지 미리 확인한 결과. (재화를 차감하지 않는다)
 *
 * @param status  확인 결과
 * @param amount  입력한 베팅 금액(원)
 * @param balance 현재 잔액(원)
 */
public record BetPreview(Status status, long amount, long balance) {

    /** 확인 결과 종류 */
    public enum Status {
        OK,
        AMOUNT_TOO_LOW,
        INSUFFICIENT_FUNDS
    }

    public boolean ok() {
        return status == Status.OK;
    }

    /** 베팅 후 예상 잔액(원) */
    public long balanceAfter() {
        return balance - amount;
    }
}
