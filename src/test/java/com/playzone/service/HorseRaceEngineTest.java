package com.playzone.service;

import com.playzone.model.Horse;
import com.playzone.model.RaceFrame;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경주 엔진이 공정하고, 변화가 있으며, 반드시 끝나는지 검증한다. (Discord, DB 없이 계산만 확인) */
class HorseRaceEngineTest {

    private static final int SIMULATIONS = 20_000;

    private final HorseRaceEngine engine = new HorseRaceEngine();

    @Test
    void 경주는_출발_프레임으로_시작하고_결승선_도착_프레임으로_끝난다() {
        List<RaceFrame> frames = engine.simulate(new Random(1));

        RaceFrame first = frames.get(0);
        assertEquals(0, first.tick());
        assertEquals(0.0, first.progressOf(Horse.WHITE));
        assertEquals(0.0, first.progressOf(Horse.BLACK));
        assertNull(first.leader());
        assertFalse(first.finished());

        RaceFrame last = frames.get(frames.size() - 1);
        assertTrue(last.finished());
        assertNotNull(last.leader());
        assertTrue(last.progressOf(last.leader()) >= HorseRaceEngine.FINISH);
    }

    @Test
    void 마지막_프레임만_끝난_상태이고_그_전에는_아무도_결승선을_넘지_않았다() {
        for (int seed = 0; seed < 200; seed++) {
            List<RaceFrame> frames = engine.simulate(new Random(seed));

            for (int i = 0; i < frames.size() - 1; i++) {
                RaceFrame frame = frames.get(i);
                assertFalse(frame.finished(), "seed " + seed);
                assertTrue(frame.progressOf(Horse.WHITE) < HorseRaceEngine.FINISH, "seed " + seed);
                assertTrue(frame.progressOf(Horse.BLACK) < HorseRaceEngine.FINISH, "seed " + seed);
            }
        }
    }

    @Test
    void 순간은_순서대로_이어지고_진행률은_줄어들지_않는다() {
        for (int seed = 0; seed < 200; seed++) {
            List<RaceFrame> frames = engine.simulate(new Random(seed));

            for (int i = 1; i < frames.size(); i++) {
                RaceFrame before = frames.get(i - 1);
                RaceFrame after = frames.get(i);
                assertEquals(i, after.tick());
                for (Horse horse : Horse.values()) {
                    assertTrue(after.progressOf(horse) > before.progressOf(horse),
                            "seed " + seed + " tick " + i);
                }
            }
        }
    }

    @Test
    void 우승한_말은_결승선을_넘었고_상대보다_멀리_갔다() {
        for (int seed = 0; seed < 2_000; seed++) {
            List<RaceFrame> frames = engine.simulate(new Random(seed));
            RaceFrame last = frames.get(frames.size() - 1);

            Horse winner = last.leader();
            assertTrue(last.progressOf(winner) >= HorseRaceEngine.FINISH, "seed " + seed);
            assertTrue(last.progressOf(winner) >= last.progressOf(winner.opposite()),
                    "seed " + seed);
        }
    }

    @Test
    void 모든_경주가_제한_횟수_안에_끝난다() {
        Random random = new Random(7);
        for (int i = 0; i < SIMULATIONS; i++) {
            List<RaceFrame> frames = engine.simulate(random);
            assertTrue(frames.size() - 1 <= HorseRaceEngine.MAX_TICKS);
        }
    }

    @Test
    void 속도가_일정하지_않고_매번_달라진다() {
        List<RaceFrame> frames = engine.simulate(new Random(3));

        Set<Long> distinctSteps = new HashSet<>();
        for (int i = 1; i < frames.size(); i++) {
            double step = frames.get(i).progressOf(Horse.WHITE)
                    - frames.get(i - 1).progressOf(Horse.WHITE);
            distinctSteps.add(Math.round(step * 100));
        }
        // 한 걸음 크기가 계속 같다면 개수가 1이다.
        assertTrue(distinctSteps.size() >= frames.size() / 2,
                "서로 다른 걸음 수: " + distinctSteps.size() + " / " + (frames.size() - 1));
    }

    @Test
    void 두_말은_같은_순간에도_서로_다르게_움직인다() {
        List<RaceFrame> frames = engine.simulate(new Random(11));
        RaceFrame middle = frames.get(frames.size() / 2);

        assertTrue(middle.progressOf(Horse.WHITE) != middle.progressOf(Horse.BLACK));
    }

    @Test
    void 두_말_중_어느_쪽도_유리하지_않다() {
        Random random = new Random(42);
        int whiteWins = 0;
        for (int i = 0; i < SIMULATIONS; i++) {
            List<RaceFrame> frames = engine.simulate(random);
            if (frames.get(frames.size() - 1).leader() == Horse.WHITE) {
                whiteWins++;
            }
        }
        double whiteRate = whiteWins / (double) SIMULATIONS;

        // 공정하다면 50%이다. 2만 번이면 오차가 대략 ±0.35%p라서 47~53%는 매우 넉넉한 범위이다.
        assertTrue(whiteRate > 0.47 && whiteRate < 0.53, "1번 백마 승률: " + whiteRate);
    }

    @Test
    void 경주_도중_순위가_역전되고_역전_실황도_나온다() {
        Random random = new Random(99);
        int racesWithReversal = 0;
        int racesWithReversalEvent = 0;
        for (int i = 0; i < SIMULATIONS; i++) {
            List<RaceFrame> frames = engine.simulate(random);

            boolean reversed = false;
            boolean eventShown = false;
            Horse previousLeader = null;
            for (RaceFrame frame : frames) {
                if (previousLeader != null && frame.leader() != null
                        && frame.leader() != previousLeader) {
                    reversed = true;
                    eventShown |= frame.events().stream().anyMatch(e -> e.contains("역전"));
                }
                if (frame.leader() != null) {
                    previousLeader = frame.leader();
                }
            }
            if (reversed) {
                racesWithReversal++;
            }
            if (reversed && eventShown) {
                racesWithReversalEvent++;
            }
        }
        double reversalRate = racesWithReversal / (double) SIMULATIONS;

        assertTrue(reversalRate > 0.25, "역전이 있었던 경주 비율: " + reversalRate);
        // 역전이 일어난 경주에서는 실황 문구도 함께 나와야 한다.
        assertEquals(racesWithReversal, racesWithReversalEvent);
    }

    @Test
    void 스퍼트와_주춤_실황이_나온다() {
        Random random = new Random(5);
        boolean burst = false;
        boolean stall = false;
        for (int i = 0; i < 200 && !(burst && stall); i++) {
            for (RaceFrame frame : engine.simulate(random)) {
                burst |= frame.events().stream().anyMatch(e -> e.contains("스퍼트"));
                stall |= frame.events().stream().anyMatch(e -> e.contains("주춤"));
            }
        }
        assertTrue(burst);
        assertTrue(stall);
    }

    @Test
    void 경주_길이가_너무_짧거나_길지_않다() {
        Random random = new Random(21);
        long totalTicks = 0;
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (int i = 0; i < SIMULATIONS; i++) {
            int ticks = engine.simulate(random).size() - 1;
            totalTicks += ticks;
            min = Math.min(min, ticks);
            max = Math.max(max, ticks);
        }
        double average = totalTicks / (double) SIMULATIONS;

        // 1초 간격이므로 5~9번이면 5~9초 경주이다. 평균은 6~8번(6~8초) 정도여야 한다.
        assertTrue(average > 6 && average < 8, "평균 갱신 횟수: " + average);
        assertTrue(min >= HorseRaceEngine.MIN_TICKS, "가장 짧은 경주: " + min);
        assertTrue(max <= HorseRaceEngine.MAX_TICKS, "가장 긴 경주: " + max);
    }

    @Test
    void 출발_프레임에서_날씨를_알려준다() {
        Random random = new Random(8);
        Set<String> weathers = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            List<String> events = engine.simulate(random).get(0).events();
            assertEquals("출발!", events.get(0));
            assertTrue(events.get(1).contains("날씨"), events.toString());
            weathers.add(events.get(1));
        }
        // 맑음, 순풍, 비가 모두 나온다.
        assertEquals(3, weathers.size(), weathers.toString());
    }

    @Test
    void 새로운_무작위_실황이_모두_나온다() {
        Random random = new Random(17);
        Set<String> found = new HashSet<>();
        List<String> keywords = List.of("쾌조의 스타트", "출발이 늦었", "맹추격", "돌부리",
                "막판 스퍼트", "간발의 차");
        for (int i = 0; i < 2_000 && found.size() < keywords.size(); i++) {
            for (RaceFrame frame : engine.simulate(random)) {
                for (String event : frame.events()) {
                    keywords.stream().filter(event::contains).forEach(found::add);
                }
            }
        }
        assertEquals(new HashSet<>(keywords), found);
    }

    @Test
    void 같은_시드로_계산하면_같은_경주가_나온다() {
        assertEquals(engine.simulate(new Random(123)), engine.simulate(new Random(123)));
    }

    /** 검증이 아니라 실제 수치를 눈으로 확인하기 위한 출력용 테스트이다. (assert 없음) */
    @Test
    void 경주_통계를_출력한다() {
        Random random = new Random(2026);
        int whiteWins = 0;
        int reversals = 0;
        int racesWithReversal = 0;
        long totalTicks = 0;
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (int i = 0; i < SIMULATIONS; i++) {
            List<RaceFrame> frames = engine.simulate(random);
            int ticks = frames.size() - 1;
            totalTicks += ticks;
            min = Math.min(min, ticks);
            max = Math.max(max, ticks);
            if (frames.get(frames.size() - 1).leader() == Horse.WHITE) {
                whiteWins++;
            }
            int raceReversals = 0;
            Horse previous = null;
            for (RaceFrame frame : frames) {
                if (previous != null && frame.leader() != null && frame.leader() != previous) {
                    raceReversals++;
                }
                if (frame.leader() != null) {
                    previous = frame.leader();
                }
            }
            reversals += raceReversals;
            if (raceReversals > 0) {
                racesWithReversal++;
            }
        }
        System.out.printf("[STATS] 시뮬레이션 %d회: 1번 백마 승률 %.2f%%, 역전이 있었던 경주 %.1f%%, "
                        + "경주당 평균 역전 %.2f회, 갱신 횟수 평균 %.1f (최소 %d, 최대 %d)%n",
                SIMULATIONS, whiteWins * 100.0 / SIMULATIONS,
                racesWithReversal * 100.0 / SIMULATIONS, reversals / (double) SIMULATIONS,
                totalTicks / (double) SIMULATIONS, min, max);
    }
}
