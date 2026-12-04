package com.playzone;

import com.playzone.model.Horse;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;

import java.util.List;
import java.util.Map;

/** 경마 테스트에서 "누가 이기는 경주"를 원하는 대로 만들기 위한 도우미. */
public final class RaceTestSupport {

    private RaceTestSupport() {
    }

    /**
     * 우승자를 지정한 경주를 만든다. AI는 항상 userHorse의 반대 말이다.
     *
     * @param userHorse 사용자가 고른 말
     * @param winner    우승하는 말
     */
    public static RaceMatch match(Horse userHorse, Horse winner) {
        boolean whiteWins = winner == Horse.WHITE;
        Map<Horse, Double> start = Map.of(Horse.WHITE, 0.0, Horse.BLACK, 0.0);
        Map<Horse, Double> middle = whiteWins
                ? Map.of(Horse.WHITE, 60.0, Horse.BLACK, 50.0)
                : Map.of(Horse.WHITE, 50.0, Horse.BLACK, 60.0);
        Map<Horse, Double> end = whiteWins
                ? Map.of(Horse.WHITE, 104.0, Horse.BLACK, 95.0)
                : Map.of(Horse.WHITE, 95.0, Horse.BLACK, 104.0);

        return new RaceMatch(userHorse, userHorse.opposite(), List.of(
                new RaceFrame(0, start, null, List.of("출발!"), false),
                new RaceFrame(1, middle, winner, List.of(), false),
                new RaceFrame(2, end, winner, List.of(winner.label() + " 결승선 통과!"), true)));
    }
}
