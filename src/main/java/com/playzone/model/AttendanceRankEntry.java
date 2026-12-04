package com.playzone.model;

/**
 * 출석 랭킹의 한 줄.
 *
 * @param rank       순위 (동점자는 같은 순위)
 * @param userId     Discord 사용자 ID
 * @param name       표시 이름 (서버 표시 이름이 있으면 그것, 없으면 사용자 이름)
 * @param totalCount 누적 출석 횟수
 */
public record AttendanceRankEntry(int rank, long userId, String name, long totalCount) {
}
