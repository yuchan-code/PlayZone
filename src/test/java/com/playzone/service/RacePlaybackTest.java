package com.playzone.service;

import com.playzone.model.RaceFrame;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 경주 프레임이 일정한 간격으로 순서대로 전달되고, 끝나면 멈추는지 검증한다. (Discord 없이) */
class RacePlaybackTest {

    private ScheduledExecutorService scheduler;
    private List<RaceFrame> frames;

    @BeforeEach
    void setUp() {
        scheduler = Executors.newSingleThreadScheduledExecutor();
        frames = new HorseRaceEngine().simulate(new Random(4));
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    void 두_번째_프레임부터_순서대로_전달되고_마지막_프레임에서_멈춘다() throws Exception {
        List<RaceFrame> shown = new CopyOnWriteArrayList<>();
        CountDownLatch finished = new CountDownLatch(1);

        RacePlayback playback = new RacePlayback(scheduler, frames, 5, frame -> {
            shown.add(frame);
            if (frame.finished()) {
                finished.countDown();
            }
        }, error -> {
        });
        playback.start();

        assertTrue(finished.await(5, TimeUnit.SECONDS), "경주가 끝나지 않았습니다.");
        Thread.sleep(100);   // 끝난 뒤에 더 전달되지 않는지 확인할 시간

        // 첫 프레임(출발)은 호출한 쪽이 이미 보여주었으므로 전달되지 않는다.
        assertEquals(frames.subList(1, frames.size()), shown);
        assertTrue(shown.get(shown.size() - 1).finished());
    }

    @Test
    void 첫_간격이_지나기_전에는_아무것도_전달되지_않는다() throws Exception {
        List<RaceFrame> shown = new CopyOnWriteArrayList<>();

        RacePlayback playback = new RacePlayback(scheduler, frames, 400, shown::add, error -> {
        });
        playback.start();
        Thread.sleep(100);

        assertTrue(shown.isEmpty());
        playback.cancel();
    }

    @Test
    void 프레임_사이에_간격이_지켜진다() throws Exception {
        List<Long> times = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch enough = new CountDownLatch(3);

        RacePlayback playback = new RacePlayback(scheduler, frames, 60, frame -> {
            times.add(System.nanoTime());
            enough.countDown();
        }, error -> {
        });
        playback.start();

        assertTrue(enough.await(5, TimeUnit.SECONDS));
        playback.cancel();

        long gapMillis = (times.get(2) - times.get(0)) / 1_000_000;
        // 프레임 3개 사이의 두 간격은 약 120ms. 타이머 오차를 감안해 절반 이상이면 통과로 본다.
        assertTrue(gapMillis >= 60, "간격: " + gapMillis + "ms");
    }

    @Test
    void 중단하면_더_이상_프레임이_전달되지_않는다() throws Exception {
        List<RaceFrame> shown = new CopyOnWriteArrayList<>();
        CountDownLatch first = new CountDownLatch(1);

        RacePlayback playback = new RacePlayback(scheduler, frames, 10, frame -> {
            shown.add(frame);
            first.countDown();
        }, error -> {
        });
        playback.start();
        assertTrue(first.await(5, TimeUnit.SECONDS));
        playback.cancel();
        int countAtCancel = shown.size();
        Thread.sleep(150);

        assertTrue(shown.size() <= countAtCancel + 1);   // 취소 직전에 이미 실행 중이던 1건까지만 허용
        assertTrue(shown.size() < frames.size() - 1 || frames.size() - 1 <= countAtCancel + 1);
    }

    @Test
    void 화면_갱신에서_오류가_나면_중단하고_오류를_알린다() throws Exception {
        List<RaceFrame> shown = new CopyOnWriteArrayList<>();
        AtomicReference<Exception> reported = new AtomicReference<>();
        CountDownLatch errorLatch = new CountDownLatch(1);

        RacePlayback playback = new RacePlayback(scheduler, frames, 5, frame -> {
            shown.add(frame);
            if (shown.size() == 2) {
                throw new IllegalStateException("테스트용 갱신 실패");
            }
        }, error -> {
            reported.set(error);
            errorLatch.countDown();
        });
        playback.start();

        assertTrue(errorLatch.await(5, TimeUnit.SECONDS));
        Thread.sleep(100);

        assertNotNull(reported.get());
        assertEquals(2, shown.size());   // 오류가 난 뒤에는 전달되지 않는다
        assertFalse(shown.get(shown.size() - 1).finished() && frames.size() > 3);
    }
}
