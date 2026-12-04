package com.playzone.model;

import com.playzone.service.LottoConfig;

/**
 * 로또 한 회차 (lotto_rounds 한 행). 규칙(config)은 회차를 만들 때 저장된 값이다.
 *
 * @param winning 당첨 번호. 추첨 전이거나 추첨하지 않은 회차면 null
 */
public record LottoRound(long id, long guildId, int roundNo, Status status, long closeAtMillis, long drawAtMillis,
                         LottoNumbers winning, LottoConfig config) {

    public enum Status {

        /** 판매 중 (마감 시각 이후에는 구매할 수 없고 추첨을 기다린다) */
        OPEN,

        /** 추첨과 지급이 끝났다 */
        DRAWN,

        /** 판매된 티켓이 없어 추첨하지 않았다 */
        NO_SALES,

        /** 취소되어 전액 환불되었다 (정상 운영에서는 없음) */
        CANCELED
    }

    /** 이 시각에 구매할 수 있는지 */
    public boolean onSale(long nowMillis) {
        return status == Status.OPEN && nowMillis < closeAtMillis;
    }
}
