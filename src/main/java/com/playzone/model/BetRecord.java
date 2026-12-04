package com.playzone.model;

/**
 * 저장된 베팅 한 건.
 *
 * @param id       베팅 번호
 * @param guildId  서버 ID
 * @param userId   베팅한 사용자 ID
 * @param raceType 경주 유형
 * @param amount   베팅 금액(원)
 * @param payout   정산으로 지급된 금액(원). 이겼으면 amount의 2배, 환불이면 amount, 졌거나 아직 진행 중이면 0
 * @param status   베팅 상태
 */
public record BetRecord(long id, long guildId, long userId, RaceType raceType,
                        long amount, long payout, BetStatus status) {
}
