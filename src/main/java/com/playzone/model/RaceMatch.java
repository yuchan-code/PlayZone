package com.playzone.model;

import java.util.List;

/**
 * 한 번의 경마 대결: 누가 어느 말을 골랐고 경주가 어떻게 진행되는지.
 *
 * 경주는 시작할 때 이미 끝까지 계산되어 있고, 화면에는 frames를 순서대로 보여준다.
 *
 * @param userHorse 사용자가 고른 말
 * @param aiHorse   AI가 고른 말 (항상 사용자의 반대 말)
 * @param frames    경주 진행 프레임 (첫 프레임은 출발, 마지막 프레임은 결승선 도착)
 */
public record RaceMatch(Horse userHorse, Horse aiHorse, List<RaceFrame> frames) {

    public RaceMatch {
        frames = List.copyOf(frames);
    }

    /** 마지막 프레임 (결승선 도착) */
    public RaceFrame lastFrame() {
        return frames.get(frames.size() - 1);
    }

    /** 우승한 말 */
    public Horse winner() {
        return lastFrame().leader();
    }

    /** 사용자가 이겼는지. 아니면 AI의 승리이다. */
    public boolean userWon() {
        return winner() == userHorse;
    }
}
