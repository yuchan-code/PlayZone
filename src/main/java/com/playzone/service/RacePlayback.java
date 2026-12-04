package com.playzone.service;

import com.playzone.model.RaceFrame;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 계산이 끝난 경주 프레임을 일정한 간격으로 하나씩 보여주는 클래스.
 *
 * ScheduledExecutorService로 주기적으로 다음 프레임을 frameSink에 전달한다.
 * 이 클래스는 Discord를 모른다. 프레임을 실제로 어떻게 보여줄지(메시지 수정)는 frameSink가 정한다.
 *
 * - 첫 프레임(출발)은 호출한 쪽이 이미 보여주었다고 보고, 두 번째 프레임부터 전달한다.
 * - 마지막 프레임(finished)을 전달하면 스스로 멈춘다.
 * - frameSink에서 예외가 나면 멈추고 onError를 호출한다.
 * - cancel()로 언제든 중단할 수 있다.
 */
public final class RacePlayback {

    private final ScheduledExecutorService scheduler;
    private final List<RaceFrame> frames;
    private final long intervalMillis;
    private final Consumer<RaceFrame> frameSink;
    private final Consumer<Exception> onError;

    private volatile boolean stopped = false;
    private volatile ScheduledFuture<?> future;
    private int nextIndex = 1;

    public RacePlayback(ScheduledExecutorService scheduler, List<RaceFrame> frames,
                        long intervalMillis, Consumer<RaceFrame> frameSink,
                        Consumer<Exception> onError) {
        this.scheduler = scheduler;
        this.frames = List.copyOf(frames);
        this.intervalMillis = intervalMillis;
        this.frameSink = frameSink;
        this.onError = onError;
    }

    /** 재생을 시작한다. intervalMillis 뒤에 두 번째 프레임이 전달된다. */
    public void start() {
        future = scheduler.scheduleAtFixedRate(
                this::step, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    /** 재생을 중단한다. 이미 끝났거나 중단된 상태에서 호출해도 안전하다. */
    public void cancel() {
        stopped = true;
        ScheduledFuture<?> scheduled = future;
        if (scheduled != null) {
            scheduled.cancel(false);
        }
    }

    private void step() {
        if (stopped) {
            return;
        }
        try {
            RaceFrame frame = frames.get(nextIndex++);
            if (frame.finished()) {
                cancel();   // 마지막 프레임이므로 더 이상 예약하지 않는다.
            }
            frameSink.accept(frame);
        } catch (Exception e) {
            cancel();
            onError.accept(e);
        }
    }
}
