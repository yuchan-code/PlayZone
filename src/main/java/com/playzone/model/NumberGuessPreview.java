package com.playzone.model;

/**
 * 숫자 맞추기를 시작하기 전에 금액과 잔액을 미리 확인한 결과. 재화는 차감되지 않는다.
 *
 * @param amount     베팅 금액 B
 * @param heldAmount 시작할 때 보관할 금액 3B
 * @param balance    현재 잔액
 * @param maxBet     이 잔액으로 걸 수 있는 최대 베팅 금액 floor(잔액 / 3)
 */
public record NumberGuessPreview(Status status, long amount, long heldAmount, long balance, long maxBet) {

    public enum Status {
        OK,
        AMOUNT_TOO_LOW,
        AMOUNT_TOO_HIGH,
        INSUFFICIENT_FUNDS
    }

    public boolean ok() {
        return status == Status.OK;
    }

    /** 시작 후(보관 금액 차감 후) 예상 잔액 */
    public long balanceAfterStart() {
        return balance - heldAmount;
    }
}
