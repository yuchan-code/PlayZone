package com.playzone.model;

/**
 * 베팅 정산 결과.
 *
 * @param betId        베팅 번호
 * @param status       정산 결과 (WON, LOST, REFUNDED)
 * @param amount       베팅 금액(원)
 * @param payout       이번 정산으로 지급된 금액(원). 이겼으면 amount의 2배, 환불이면 amount, 졌으면 0
 * @param balanceAfter 정산 직후의 잔액(원)
 */
public record BetSettlement(long betId, BetStatus status, long amount, long payout,
                            long balanceAfter) {

    /** 이번 베팅의 순이익(원). 이기면 +amount, 지면 -amount, 환불이면 0 */
    public long netProfit() {
        return payout - amount;
    }
}
