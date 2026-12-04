package com.playzone.model;

/**
 * 경주에 참가한 Discord 사용자.
 *
 * @param userId      Discord 사용자 ID
 * @param username    Discord 사용자명
 * @param displayName 서버 표시 이름(닉네임)
 */
public record RacePlayer(long userId, String username, String displayName) {
}
