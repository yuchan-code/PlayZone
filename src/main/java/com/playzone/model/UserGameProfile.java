package com.playzone.model;

import java.util.EnumMap;
import java.util.Map;

/**
 * 한 사용자의 한 서버 내 통합 게임 기록 (/내정보).
 *
 * @param records              게임별 전적. 모든 GameType이 들어 있다. (기록이 없으면 empty)
 * @param cardDuelMaxWinStreak 카드 대결 최대 연승. 연승은 카드 대결만 기록하고 있어서 다른 게임은 없다.
 */
public record UserGameProfile(Map<GameType, GameRecord> records, long cardDuelMaxWinStreak) {

    public UserGameProfile {
        Map<GameType, GameRecord> copy = new EnumMap<>(GameType.class);
        for (GameType type : GameType.values()) {
            copy.put(type, records.getOrDefault(type, GameRecord.empty()));
        }
        records = Map.copyOf(copy);
    }

    public GameRecord record(GameType type) {
        return records.get(type);
    }

    /** 모든 게임을 합친 전적 */
    public GameRecord total() {
        GameRecord total = GameRecord.empty();
        for (GameType type : GameType.values()) {
            total = total.plus(records.get(type));
        }
        return total;
    }
}
