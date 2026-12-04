package com.playzone.model;

/**
 * 카드 대결 한 판.
 *
 * 카드와 결과는 카드를 나눠줄 때 이미 정해지고, 결과 확인 버튼은 그 값을 공개하기만 한다.
 * 이 객체에는 아직 공개되지 않은 카드가 들어 있으므로, 결과가 공개되기 전에는 화면에 그대로 내보내면 안 된다.
 *
 * @param id               게임 번호
 * @param guildId          서버 ID
 * @param userId           게임을 시작한 사용자 ID
 * @param userHand         사용자의 두 장
 * @param playzoneHand     PlayZone의 두 장
 * @param outcome          결과 (카드를 나눠줄 때 정해진 값)
 * @param status           진행 상태
 * @param rewardStatus     예전 승리 보상 처리 결과 (보상 제도 폐지 전에 저장된 게임에만 값이 있다)
 * @param rewardAmount     예전 승리 보상 지급액(원)
 * @param dealtAtMillis    카드를 나눠준 시각
 * @param revealedAtMillis 결과를 공개한 시각. 아직 공개 전이면 0
 * @param betAmount        베팅 금액(원). 0이면 베팅 없는 무료 게임
 * @param betStatus        베팅 상태
 * @param betPayout        정산으로 지급된 금액(원)
 * @param voided           기술 오류 등으로 취소된 게임이면 true (전적에 기록되지 않는다)
 */
public record CardDuelGame(long id, long guildId, long userId,
                           CardDuelHand userHand, CardDuelHand playzoneHand,
                           CardDuelOutcome outcome, Status status,
                           RewardStatus rewardStatus, long rewardAmount,
                           long dealtAtMillis, long revealedAtMillis,
                           long betAmount, BetStatus betStatus, long betPayout, boolean voided) {

    /** 게임 진행 상태. 한 번 REVEALED가 되면 다시 바뀌지 않는다. name()은 DB 값과 같다. */
    public enum Status {

        /** 카드를 나눠주었고 결과 확인을 기다리는 중 */
        DEALT,

        /** 결과가 공개되었고 전적과 정산 처리가 끝났다 (취소된 게임도 이 상태이며 voided로 구분한다) */
        REVEALED
    }

    /** 예전 승리 보상 처리 결과. 저장된 기존 게임을 읽기 위해서만 남겨 둔다. name()은 DB 값과 같다. */
    public enum RewardStatus {
        NONE,
        PAID,
        COOLDOWN
    }

    /** 베팅 상태. name()은 DB 값과 같다. */
    public enum BetStatus {

        /** 베팅 없는 무료 게임 */
        NONE,

        /** 베팅 금액이 차감되었고 결과 정산을 기다리는 중 */
        HELD,

        /** 이겨서 베팅액의 2배(원금 포함)를 지급받았다 */
        WON,

        /** 져서 베팅 금액을 돌려받지 못했다 */
        LOST,

        /** 무승부 또는 취소로 베팅 금액 전액을 환불받았다 */
        REFUNDED
    }

    /** 베팅 없는 게임으로 만든다. (기존 11개 값 생성자) */
    public CardDuelGame(long id, long guildId, long userId,
                        CardDuelHand userHand, CardDuelHand playzoneHand,
                        CardDuelOutcome outcome, Status status,
                        RewardStatus rewardStatus, long rewardAmount,
                        long dealtAtMillis, long revealedAtMillis) {
        this(id, guildId, userId, userHand, playzoneHand, outcome, status, rewardStatus,
                rewardAmount, dealtAtMillis, revealedAtMillis, 0, BetStatus.NONE, 0, false);
    }

    public boolean revealed() {
        return status == Status.REVEALED;
    }

    /** 베팅이 걸린 게임인지 */
    public boolean hasBet() {
        return betAmount > 0;
    }
}
