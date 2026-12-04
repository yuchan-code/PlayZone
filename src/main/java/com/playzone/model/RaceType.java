package com.playzone.model;

/**
 * 경마 경주의 유형. 전적은 유형별로 따로 저장된다.
 * name()은 DB의 horse_race_stats.race_type 값과 같다.
 */
public enum RaceType {

    /** 사용자 vs PlayZone */
    VS_PLAYZONE("PlayZone 대결"),

    /** 사용자 vs 같은 서버의 다른 사용자 */
    VS_USER("유저 대결");

    private final String displayName;

    RaceType(String displayName) {
        this.displayName = displayName;
    }

    /** 화면에 보여줄 이름 */
    public String displayName() {
        return displayName;
    }
}
