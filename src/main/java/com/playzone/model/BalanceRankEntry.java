package com.playzone.model;

/**
 * 잔액 랭킹의 한 줄.
 *
 * @param rank    순위 (잔액이 같으면 같은 순위)
 * @param userId  Discord 사용자 ID
 * @param name    표시 이름 (users 테이블에 마지막으로 저장된 서버 닉네임)
 * @param balance 현재 잔액(원)
 */
public record BalanceRankEntry(int rank, long userId, String name, long balance) {
}
