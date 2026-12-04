package com.playzone.service;

import com.playzone.model.Horse;
import com.playzone.model.RaceFrame;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * 경주를 시뮬레이션하는 클래스. Discord와 DB를 전혀 모르고 계산만 한다.
 *
 * - 두 말은 각자 독립적인 진행률을 가지고, 완전히 같은 규칙으로 움직인다.
 *   (그래서 어느 말이 유리하지 않다. 말 번호나 색은 승률에 영향을 주지 않는다.)
 * - 경주는 MIN_TICKS ~ MAX_TICKS번(1초 간격이면 5~9초) 안에 끝난다.
 * - 한쪽이 결승선(진행률 100)을 넘는 순간 경주가 끝난다.
 *   같은 순간에 둘 다 넘었다면 더 멀리 간 말이 이기고, 정확히 같으면 동전 던지기로 정한다.
 *
 * 무작위 요소 (모두 두 말에 같은 확률로 적용된다)
 * - 날씨: 경주마다 하나. 맑음(효과 없음), 순풍(모두 빨라짐), 비(주춤, 비틀거림이 잦아짐)
 * - 출발 반응: 첫 순간에 쾌조의 스타트 또는 출발 지연
 * - 스퍼트(급가속), 주춤(감속), 돌부리(크게 감속)
 * - 맹추격: 뒤처진 말은 스퍼트할 확률이 높아진다. (역전이 잘 일어나도록)
 * - 막판 스퍼트: MAX_TICKS가 되도록 아무도 도착하지 못하면 두 말이 같은 거리만큼 더 달려
 *   앞선 말이 결승선을 넘는다. (순위는 바뀌지 않는다)
 * - 간발의 차: 두 말의 차이가 아주 작으면 사진 판독 실황이 나온다.
 *
 * 난수를 외부에서 받으므로, 테스트에서는 같은 시드로 같은 경주를 다시 만들 수 있다.
 */
public final class HorseRaceEngine {

    /** 결승선 위치 (진행률) */
    public static final double FINISH = 100.0;

    /** 평균 한 걸음 이동량 */
    static final double BASE_STEP = 15.0;

    /** 아무리 느려도 한 번에 이만큼은 전진한다. */
    static final double MIN_STEP = 4.0;

    /** 한 번에 이보다 많이 전진하지 않는다. (MAX_STEP × (MIN_TICKS - 1) < FINISH 이므로 너무 빨리 끝나지 않는다) */
    static final double MAX_STEP = 24.0;

    /** 가장 짧은 경주의 갱신 횟수 */
    static final int MIN_TICKS = 5;

    /** 이 횟수 안에는 반드시 경주가 끝난다. (막판 스퍼트로 보장) */
    static final int MAX_TICKS = 9;

    /** 두 말의 차이가 이보다 작게 끝나면 "간발의 차" 실황을 보여준다. */
    static final double PHOTO_FINISH_GAP = 2.0;

    /** 이만큼 이상 뒤처지면 맹추격 확률이 적용된다. */
    static final double CHASE_GAP = 12.0;

    private static final double BURST_CHANCE = 0.12;
    private static final double CHASE_CHANCE = 0.30;
    private static final double STALL_CHANCE = 0.10;
    private static final double STUMBLE_CHANCE = 0.05;
    private static final double GOOD_START_CHANCE = 0.15;
    private static final double BAD_START_CHANCE = 0.12;

    private static final double BURST_MULTIPLIER = 1.6;
    private static final double STALL_MULTIPLIER = 0.5;
    private static final double STUMBLE_MULTIPLIER = 0.25;
    private static final double GOOD_START_MULTIPLIER = 1.4;
    private static final double BAD_START_MULTIPLIER = 0.55;

    /** 경주 날씨. 두 말에 똑같이 적용된다. */
    enum Weather {
        SUNNY("날씨: 맑음", 1.0, 0, 0),
        TAILWIND("날씨: 순풍! 두 말 모두 속도가 붙습니다.", 1.12, 0, 0),
        RAIN("날씨: 비! 트랙이 미끄러워 주춤하거나 비틀거리기 쉽습니다.", 0.95, 0.06, 0.05);

        final String announcement;
        final double speedMultiplier;
        final double extraStallChance;
        final double extraStumbleChance;

        Weather(String announcement, double speedMultiplier, double extraStallChance,
                double extraStumbleChance) {
            this.announcement = announcement;
            this.speedMultiplier = speedMultiplier;
            this.extraStallChance = extraStallChance;
            this.extraStumbleChance = extraStumbleChance;
        }

        /** 맑음 50%, 순풍 25%, 비 25% */
        static Weather roll(RandomGenerator random) {
            double roll = random.nextDouble();
            if (roll < 0.50) {
                return SUNNY;
            }
            return roll < 0.75 ? TAILWIND : RAIN;
        }
    }

    /**
     * 경주 하나를 끝까지 계산한다.
     *
     * @return 출발 프레임부터 결승선 도착 프레임까지. 마지막 프레임의 leader가 우승한 말이다.
     */
    public List<RaceFrame> simulate(RandomGenerator random) {
        Weather weather = Weather.roll(random);
        Map<Horse, HorseState> states = new EnumMap<>(Horse.class);
        for (Horse horse : Horse.values()) {
            states.put(horse, new HorseState());
        }

        List<RaceFrame> frames = new ArrayList<>();
        frames.add(new RaceFrame(0, progressOf(states), null,
                List.of("출발!", weather.announcement), false));

        Horse previousLeader = null;
        for (int tick = 1; tick <= MAX_TICKS; tick++) {
            List<String> events = new ArrayList<>();

            // 맹추격 판단은 이번 순간에 움직이기 전의 위치로 한다. (먼저 움직이는 말이 유리하지 않도록)
            Map<Horse, Double> before = progressOf(states);
            for (Horse horse : Horse.values()) {
                double gapBehind = before.get(horse.opposite()) - before.get(horse);
                states.get(horse).advance(random, horse, tick, weather, gapBehind, events);
            }

            if (tick == MAX_TICKS && decideWinner(states, random) == null) {
                finalSprint(states);
                events.add("막판 스퍼트! 두 말이 결승선을 향해 전력 질주합니다!");
            }

            Horse winner = decideWinner(states, random);
            boolean finished = winner != null;
            Horse leader = finished ? winner : currentLeader(states, previousLeader);

            if (previousLeader != null && leader != null && leader != previousLeader) {
                events.add("역전! " + leader.displayName() + "가 선두로 나섰습니다!");
            }
            if (finished) {
                double gap = states.get(winner).progress - states.get(winner.opposite()).progress;
                if (gap < PHOTO_FINISH_GAP) {
                    events.add("간발의 차! 사진 판독 결과...");
                }
                events.add(winner.label() + " 결승선 통과!");
            }

            frames.add(new RaceFrame(tick, progressOf(states), leader, events, finished));
            if (finished) {
                return frames;
            }
            previousLeader = leader;
        }
        throw new IllegalStateException("경주가 제한 횟수 안에 끝나지 않았습니다.");
    }

    /** 두 말을 같은 거리만큼 더 보내서 앞선 말이 정확히 결승선에 닿게 한다. 순위는 그대로이다. */
    private void finalSprint(Map<Horse, HorseState> states) {
        double best = 0;
        for (HorseState state : states.values()) {
            best = Math.max(best, state.progress);
        }
        double extra = FINISH - best;
        for (HorseState state : states.values()) {
            state.progress += extra;
        }
    }

    /** 결승선을 넘은 말이 있으면 우승한 말, 없으면 null */
    private Horse decideWinner(Map<Horse, HorseState> states, RandomGenerator random) {
        Horse best = null;
        for (Horse horse : Horse.values()) {
            double progress = states.get(horse).progress;
            if (progress < FINISH) {
                continue;
            }
            if (best == null || progress > states.get(best).progress) {
                best = horse;
            } else if (progress == states.get(best).progress && random.nextBoolean()) {
                best = horse;   // 정확히 같은 거리면 동전 던지기
            }
        }
        return best;
    }

    /** 더 앞선 말. 정확히 같으면 직전 선두를 그대로 둔다. */
    private Horse currentLeader(Map<Horse, HorseState> states, Horse previousLeader) {
        double white = states.get(Horse.WHITE).progress;
        double black = states.get(Horse.BLACK).progress;
        if (white > black) {
            return Horse.WHITE;
        }
        if (black > white) {
            return Horse.BLACK;
        }
        return previousLeader;
    }

    private Map<Horse, Double> progressOf(Map<Horse, HorseState> states) {
        Map<Horse, Double> progress = new EnumMap<>(Horse.class);
        for (Horse horse : Horse.values()) {
            progress.put(horse, states.get(horse).progress);
        }
        return progress;
    }

    /** 말 한 마리의 달리는 상태 */
    private static final class HorseState {

        private double progress = 0;

        /** 컨디션. 1.0이 평균이고 매번 조금씩 흔들리며 평균으로 돌아오려 한다. */
        private double pace = 1.0;

        private double effectMultiplier = 1.0;
        private int effectTicksLeft = 0;

        /**
         * @param gapBehind 상대보다 뒤처진 거리 (앞서 있으면 음수)
         */
        void advance(RandomGenerator random, Horse horse, int tick, Weather weather,
                     double gapBehind, List<String> events) {
            pace += (1.0 - pace) * 0.25 + random.nextGaussian() * 0.25;
            pace = Math.min(1.5, Math.max(0.6, pace));

            if (tick == 1) {
                rollStart(random, horse, events);
            } else if (effectTicksLeft == 0) {
                rollEffect(random, horse, weather, gapBehind, events);
            }

            double multiplier = pace * weather.speedMultiplier
                    * (effectTicksLeft > 0 ? effectMultiplier : 1.0);
            if (effectTicksLeft > 0) {
                effectTicksLeft--;
            }
            double step = BASE_STEP * multiplier + random.nextGaussian() * 1.2;
            progress += Math.min(MAX_STEP, Math.max(MIN_STEP, step));
        }

        /** 첫 순간의 출발 반응 */
        private void rollStart(RandomGenerator random, Horse horse, List<String> events) {
            double roll = random.nextDouble();
            if (roll < GOOD_START_CHANCE) {
                setEffect(GOOD_START_MULTIPLIER, 1);
                events.add(horse.displayName() + " 쾌조의 스타트!");
            } else if (roll < GOOD_START_CHANCE + BAD_START_CHANCE) {
                setEffect(BAD_START_MULTIPLIER, 1);
                events.add(horse.displayName() + " 출발이 늦었습니다!");
            }
        }

        /** 경주 도중의 스퍼트, 맹추격, 주춤, 돌부리 */
        private void rollEffect(RandomGenerator random, Horse horse, Weather weather,
                                double gapBehind, List<String> events) {
            boolean chasing = gapBehind >= CHASE_GAP;
            double burstChance = chasing ? CHASE_CHANCE : BURST_CHANCE;
            double stallChance = STALL_CHANCE + weather.extraStallChance;
            double stumbleChance = STUMBLE_CHANCE + weather.extraStumbleChance;

            double roll = random.nextDouble();
            if (roll < burstChance) {
                setEffect(BURST_MULTIPLIER, 1 + random.nextInt(2));
                events.add(chasing
                        ? horse.displayName() + "가 맹추격합니다!"
                        : horse.displayName() + "가 스퍼트!");
            } else if (roll < burstChance + stallChance) {
                setEffect(STALL_MULTIPLIER, 1);
                events.add(horse.displayName() + "가 주춤합니다!");
            } else if (roll < burstChance + stallChance + stumbleChance) {
                setEffect(STUMBLE_MULTIPLIER, 1);
                events.add(horse.displayName() + "가 돌부리에 걸려 비틀거립니다!");
            }
        }

        private void setEffect(double multiplier, int ticks) {
            effectMultiplier = multiplier;
            effectTicksLeft = ticks;
        }
    }
}
