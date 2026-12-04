package com.playzone.service;

import com.playzone.model.RaceType;

/**
 * 경마 베팅의 거래 사유 코드 (wallet_transactions.reason).
 *
 * 거래 종류는 기존과 같이 SPEND(차감)와 EARN(지급)이고, 구분은 reason 코드로 한다.
 *
 * | 상황                | 종류  | PlayZone 대결 | 유저 대결   |
 * |--------------------|-------|---------------|-------------|
 * | 베팅 금액 차감       | SPEND | HORSE_BET     | DUEL_BET    |
 * | 승리 보상(원금 포함) | EARN  | HORSE_WIN     | DUEL_WIN    |
 * | 취소·오류 환불       | EARN  | HORSE_REFUND  | DUEL_REFUND |
 */
public final class BetReasons {

    public static final String HORSE_BET = "HORSE_BET";
    public static final String HORSE_WIN = "HORSE_WIN";
    public static final String HORSE_REFUND = "HORSE_REFUND";

    public static final String DUEL_BET = "DUEL_BET";
    public static final String DUEL_WIN = "DUEL_WIN";
    public static final String DUEL_REFUND = "DUEL_REFUND";

    private BetReasons() {
    }

    /** 베팅 금액을 차감할 때의 사유 */
    public static String bet(RaceType type) {
        return type == RaceType.VS_USER ? DUEL_BET : HORSE_BET;
    }

    /** 이겨서 보상을 지급할 때의 사유 */
    public static String win(RaceType type) {
        return type == RaceType.VS_USER ? DUEL_WIN : HORSE_WIN;
    }

    /** 환불할 때의 사유 */
    public static String refund(RaceType type) {
        return type == RaceType.VS_USER ? DUEL_REFUND : HORSE_REFUND;
    }
}
