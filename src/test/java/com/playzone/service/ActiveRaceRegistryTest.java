package com.playzone.service;

import com.playzone.service.ActiveRaceRegistry.AcquireResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 경주 중복 시작과 동시 진행 수 제한을 검증한다. */
class ActiveRaceRegistryTest {

    private static final long GUILD_A = 1L;
    private static final long GUILD_B = 2L;
    private static final long USER_1 = 10L;
    private static final long USER_2 = 20L;

    @Test
    void 처음_시작하면_허용된다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(5);

        assertEquals(AcquireResult.ACQUIRED, registry.tryAcquire(GUILD_A, USER_1, 100));
        assertEquals(1, registry.activeCount());
    }

    @Test
    void 같은_선택_메시지로_두_번_시작할_수_없다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(5);
        registry.tryAcquire(GUILD_A, USER_1, 100);

        assertEquals(AcquireResult.MESSAGE_ALREADY_STARTED, registry.tryAcquire(GUILD_A, USER_1, 100));
        assertEquals(1, registry.activeCount());
    }

    @Test
    void 같은_사용자는_같은_서버에서_동시에_경주를_하나만_할_수_있다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(5);
        registry.tryAcquire(GUILD_A, USER_1, 100);

        assertEquals(AcquireResult.USER_BUSY, registry.tryAcquire(GUILD_A, USER_1, 101));
    }

    @Test
    void 다른_사용자나_다른_서버는_동시에_경주할_수_있다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(5);
        registry.tryAcquire(GUILD_A, USER_1, 100);

        assertEquals(AcquireResult.ACQUIRED, registry.tryAcquire(GUILD_A, USER_2, 101));
        assertEquals(AcquireResult.ACQUIRED, registry.tryAcquire(GUILD_B, USER_1, 102));
        assertEquals(3, registry.activeCount());
    }

    @Test
    void 동시에_진행되는_경주_수가_제한된다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(2);
        registry.tryAcquire(GUILD_A, USER_1, 100);
        registry.tryAcquire(GUILD_A, USER_2, 101);

        assertEquals(AcquireResult.TOO_MANY_RACES, registry.tryAcquire(GUILD_B, USER_1, 102));
    }

    @Test
    void 경주가_끝나면_다시_시작할_수_있다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(1);
        registry.tryAcquire(GUILD_A, USER_1, 100);

        registry.release(GUILD_A, USER_1, 100);

        assertEquals(0, registry.activeCount());
        assertEquals(AcquireResult.ACQUIRED, registry.tryAcquire(GUILD_A, USER_1, 101));
    }

    @Test
    void 종료_처리를_여러_번_해도_안전하다() {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(5);
        registry.tryAcquire(GUILD_A, USER_1, 100);

        registry.release(GUILD_A, USER_1, 100);
        registry.release(GUILD_A, USER_1, 100);

        assertEquals(0, registry.activeCount());
    }

    @Test
    void 동시에_여러_번_눌러도_한_번만_시작된다() throws Exception {
        ActiveRaceRegistry registry = new ActiveRaceRegistry(20);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<AcquireResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return registry.tryAcquire(GUILD_A, USER_1, 100);
                }));
            }
            start.countDown();

            int acquired = 0;
            for (Future<AcquireResult> future : futures) {
                if (future.get() == AcquireResult.ACQUIRED) {
                    acquired++;
                }
            }
            assertEquals(1, acquired);
        } finally {
            pool.shutdownNow();
        }
    }
}
