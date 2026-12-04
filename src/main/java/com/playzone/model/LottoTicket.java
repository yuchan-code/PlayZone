package com.playzone.model;

/**
 * 로또 티켓 한 장 (lotto_tickets 한 행).
 *
 * @param matchCount  일치 개수(보너스 번호 포함). 추첨 전이면 -1
 * @param rank        등수(1~5). 꽝이거나 추첨 전이면 0
 * @param payout      지급액
 * @param bonusNumber 상점에서 산 보너스 번호. 없으면 0
 * @param bonusMatched 추첨된 회차에서 보너스 번호가 당첨 번호와 일치했는지 (추첨 전이면 false)
 */
public record LottoTicket(long id, long roundId, int roundNo, long userId, LottoNumbers numbers, int matchCount,
                          int rank, long payout, boolean paid, int bonusNumber, boolean bonusMatched) {

    public boolean hasBonus() {
        return bonusNumber > 0;
    }

    /** 화면 표시: "03 07 12 15 18 20 + 보너스 9" (추첨에서 보너스가 맞았으면 "+ 보너스 9(적중)") */
    public String display() {
        if (!hasBonus()) {
            return numbers.display();
        }
        return numbers.display() + " + 보너스 " + bonusNumber + (bonusMatched ? "(적중)" : "");
    }

    /** 보너스 번호가 당첨 번호에 포함되는지 */
    public boolean bonusHit(LottoNumbers winning) {
        return hasBonus() && winning != null && winning.numbers().contains(bonusNumber);
    }

    /**
     * 당첨 번호와 일치하는 개수: 티켓 번호의 일치 수 + (보너스 번호가 당첨 번호에 있으면 1).
     * 보너스 번호가 없는 티켓은 예전과 같다.
     */
    public int matchesWith(LottoNumbers winning) {
        return numbers.matchCount(winning) + (bonusHit(winning) ? 1 : 0);
    }
}
