package com.playzone.model;

import java.util.List;
import java.util.Map;

/**
 * 경주의 한 순간(한 번의 화면 갱신에 해당).
 *
 * @param tick     몇 번째 순간인지 (0은 출발 직전)
 * @param progress 말별 진행률 (0 ~ 100 이상. 100 이상이면 결승선 통과)
 * @param leader   현재 선두. 출발 직전처럼 동률이면 null. 마지막 프레임에서는 우승한 말이다.
 * @param events   이번 순간의 실황 (스퍼트, 주춤, 역전 등)
 * @param finished 경주가 끝난 마지막 프레임이면 true
 */
public record RaceFrame(int tick, Map<Horse, Double> progress, Horse leader,
                        List<String> events, boolean finished) {

    public RaceFrame {
        progress = Map.copyOf(progress);
        events = List.copyOf(events);
    }

    /** 해당 말의 진행률. 결승선을 넘었더라도 화면 표시용으로는 100으로 제한해서 쓴다. */
    public double progressOf(Horse horse) {
        return progress.get(horse);
    }
}
