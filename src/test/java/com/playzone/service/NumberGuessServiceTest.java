package com.playzone.service;

import com.playzone.command.NumberGuessEmbedFactory;
import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.NumberGuessRecord;
import com.playzone.model.RacePlayer;
import com.playzone.repository.NumberGuessRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.NumberGuessService.GuessResult;
import com.playzone.service.NumberGuessService.StartResult;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 숫자 맞추기의 배당, 평균 손익, 힌트 없음, 중복 방지, 소유자 확인, 오류와 롤백, 방치와 재시작 복구,
 * 서버별 분리, 전적을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다.
 */
class NumberGuessServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "player1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "player2", "플레이어2");

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private MutableClock clock;
    private ScriptedRandom random;
    private NumberGuessService service;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        clock = new MutableClock(Instant.parse("2026-11-29T03:00:00Z"));
        random = new ScriptedRandom();
        service = newService(economy);
    }

    // ===== 배당표 =====

    @Test
    void 시도별_지급액과_순손익이_배당표와_같다() {
        long b = 1_000;
        long[] payouts = {7_000, 6_000, 5_000, 4_000, 3_000};
        long[] nets = {4_000, 3_000, 2_000, 1_000, 0};
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(payouts[attempt - 1], NumberGuessRules.payoutForSuccess(b, attempt), "지급 " + attempt);
            assertEquals(nets[attempt - 1], NumberGuessRules.payoutForSuccess(b, attempt) - NumberGuessRules.heldAmount(b));
        }
        assertEquals(0, NumberGuessRules.payoutForFailure(b));
        assertEquals(3_000, NumberGuessRules.heldAmount(b));
        assertThrows(IllegalArgumentException.class, () -> NumberGuessRules.netMultiplier(0));
        assertThrows(IllegalArgumentException.class, () -> NumberGuessRules.netMultiplier(6));
    }

    @Test
    void n번째에_맞히면_보관액을_포함한_지급액을_받는다() throws Exception {
        long[] expectedBalance = {7_000, 6_000, 5_000, 4_000, 3_000};
        for (int attempt = 1; attempt <= 5; attempt++) {
            RacePlayer player = new RacePlayer(100 + attempt, "u" + attempt, "n" + attempt);
            fund(GUILD_A, player, 3_000);
            random.answer(10);
            NumberGuessGame game = start(GUILD_A, player, 1_000).game();
            assertEquals(0, balance(GUILD_A, player));   // 보관 금액 3B 차감

            GuessResult last = null;
            for (int miss = 1; miss < attempt; miss++) {
                last = service.guess(GUILD_A, player.userId(), game.id(), miss);
                assertEquals(GuessResult.Status.CONTINUE, last.status());
            }
            last = service.guess(GUILD_A, player.userId(), game.id(), 10);

            assertEquals(GuessResult.Status.FINISHED, last.status());
            assertEquals(NumberGuessGame.Status.SUCCESS, last.game().status());
            assertEquals(attempt, last.game().solvedAttempt());
            assertEquals(expectedBalance[attempt - 1], last.settlement().payout());
            assertEquals(expectedBalance[attempt - 1] - 3_000, last.settlement().netProfit());
            assertEquals(expectedBalance[attempt - 1], balance(GUILD_A, player));
        }
    }

    @Test
    void 다섯_번_모두_틀리면_보관액_3배를_모두_잃는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        random.answer(10);
        NumberGuessGame game = start(GUILD_A, P1, 2_000).game();

        GuessResult result = null;
        for (int n = 1; n <= 5; n++) {
            result = service.guess(GUILD_A, P1.userId(), game.id(), n);
        }

        assertEquals(GuessResult.Status.FINISHED, result.status());
        assertEquals(NumberGuessGame.Status.FAILED, result.game().status());
        assertEquals(0, result.settlement().payout());
        assertEquals(-6_000, result.settlement().netProfit());
        assertEquals(4_000, balance(GUILD_A, P1));
        assertEquals(List.of("EARN TEST_FUNDS 10000", "SPEND NUMBER_GUESS_BET 6000"), transactions(GUILD_A, P1));
    }

    // ===== 베팅 한도 =====

    @Test
    void 최소_1000원은_가능하고_1000원_미만_0원_음수는_거부되며_아무것도_바뀌지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        for (long amount : new long[]{999, 1, 0, -1, -1_000}) {
            StartResult result = start(GUILD_A, P1, amount);
            assertEquals(StartResult.Status.AMOUNT_TOO_LOW, result.status(), "amount " + amount);
            assertNull(result.game());
            assertEquals(NumberGuessPreview.Status.AMOUNT_TOO_LOW,
                    service.previewBet(GUILD_A, P1.userId(), amount).status());
        }
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("number_guess_games"));
        assertEquals(StartResult.Status.STARTED, start(GUILD_A, P1, 1_000).status());
    }

    @Test
    void 최대_베팅은_잔액을_3으로_나눈_몫이다() throws Exception {
        fund(GUILD_A, P1, 10_000);   // 최대 3,333원

        NumberGuessPreview ok = service.previewBet(GUILD_A, P1.userId(), 3_333);
        NumberGuessPreview over = service.previewBet(GUILD_A, P1.userId(), 3_334);

        assertEquals(NumberGuessPreview.Status.OK, ok.status());
        assertEquals(9_999, ok.heldAmount());
        assertEquals(1, ok.balanceAfterStart());
        assertEquals(3_333, ok.maxBet());
        assertEquals(NumberGuessPreview.Status.INSUFFICIENT_FUNDS, over.status());
        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, start(GUILD_A, P1, 3_334).status());
        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(0, count("number_guess_games"));   // 잔액이 부족하면 게임도 남지 않는다
        assertEquals(StartResult.Status.STARTED, start(GUILD_A, P1, 3_333).status());
        assertEquals(1, balance(GUILD_A, P1));
    }

    @Test
    void 잔액이_3000원_미만이면_최소_베팅도_할_수_없다() throws Exception {
        fund(GUILD_A, P1, 2_999);

        assertEquals(999, service.previewBet(GUILD_A, P1.userId(), 1_000).maxBet());   // floor(2,999 / 3)
        assertEquals(NumberGuessPreview.Status.INSUFFICIENT_FUNDS,
                service.previewBet(GUILD_A, P1.userId(), 1_000).status());
        StartResult result = start(GUILD_A, P1, 1_000);
        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, result.status());
        assertEquals(2_999, result.balance());
        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, start(GUILD_A, P2, 1_000).status());   // 지갑 없음
    }

    @Test
    void 안내_확인은_재화를_차감하지_않는다() throws Exception {
        fund(GUILD_A, P1, 9_000);

        NumberGuessPreview preview = service.previewBet(GUILD_A, P1.userId(), 2_000);

        assertEquals(6_000, preview.heldAmount());
        assertEquals(3_000, preview.balanceAfterStart());
        assertEquals(9_000, balance(GUILD_A, P1));
        assertEquals(1, count("wallet_transactions"));
    }

    // ===== 평균 손익 =====

    @Test
    void 상수로_계산한_이론적_평균_손익은_마이너스_50퍼센트이다() {
        assertEquals(-0.5, NumberGuessRules.expectedNetMultiplier(), 1e-12);
    }

    @Test
    void 시뮬레이션_평균_손익은_선택_전략과_무관하게_약_마이너스_50퍼센트이다() {
        int games = 40_000;
        List<IntBinaryOperator> strategies = List.of(
                (attempt, seed) -> 7,                                   // 항상 같은 숫자부터 (이미 고른 숫자는 건너뜀)
                (attempt, seed) -> attempt,                             // 1, 2, 3, 4, 5 순서대로
                (attempt, seed) -> 1 + Math.floorMod(seed, 10));        // 무작위
        String[] names = {"고정", "순서대로", "무작위"};
        for (int s = 0; s < strategies.size(); s++) {
            Random answers = new Random(20261129L + s);
            Random picks = new Random(77L + s);
            long[] successAt = new long[6];
            long failures = 0;
            long net = 0;
            for (int g = 0; g < games; g++) {
                int answer = 1 + answers.nextInt(10);
                List<Integer> guessed = new ArrayList<>();
                int solved = 0;
                for (int attempt = 1; attempt <= 5 && solved == 0; attempt++) {
                    int pick = strategies.get(s).applyAsInt(attempt, picks.nextInt());
                    while (guessed.contains(pick)) {
                        pick = pick % 10 + 1;   // 이미 고른 숫자는 고를 수 없으므로 다음 숫자
                    }
                    guessed.add(pick);
                    if (pick == answer) {
                        solved = attempt;
                    }
                }
                if (solved > 0) {
                    successAt[solved]++;
                    net += NumberGuessRules.payoutForSuccess(1_000, solved) - NumberGuessRules.heldAmount(1_000);
                } else {
                    failures++;
                    net += NumberGuessRules.payoutForFailure(1_000) - NumberGuessRules.heldAmount(1_000);
                }
            }
            double mean = net / (double) games / 1_000;
            System.out.printf("[숫자맞추기 시뮬레이션] 전략=%s, 판=%d, 시도별 성공률=%.3f/%.3f/%.3f/%.3f/%.3f, "
                            + "실패율=%.3f, 평균 손익=%.4fB%n", names[s], games,
                    successAt[1] / (double) games, successAt[2] / (double) games, successAt[3] / (double) games,
                    successAt[4] / (double) games, successAt[5] / (double) games, failures / (double) games, mean);
            for (int attempt = 1; attempt <= 5; attempt++) {
                assertEquals(0.10, successAt[attempt] / (double) games, 0.01, names[s] + " " + attempt + "번째");
            }
            assertEquals(0.50, failures / (double) games, 0.015, names[s] + " 실패율");
            assertEquals(-0.5, mean, 0.04, names[s] + " 평균 손익");
        }
    }

    @Test
    void 서비스로_진행한_게임의_평균_손익도_약_마이너스_50퍼센트이다() throws Exception {
        NumberGuessService randomService = new NumberGuessService(new NumberGuessRepository(), new UserRepository(),
                economy, databaseManager, clock, new Random(5));
        fund(GUILD_A, P1, 10_000_000);
        int games = 400;
        long before = balance(GUILD_A, P1);
        for (int g = 0; g < games; g++) {
            NumberGuessGame game = randomService.start(GUILD_A, "서버A", P1, 1_000).game();
            GuessResult result;
            int n = 1;
            do {
                result = randomService.guess(GUILD_A, P1.userId(), game.id(), n++);   // 순서대로 고른다
            } while (result.status() == GuessResult.Status.CONTINUE);
            assertEquals(GuessResult.Status.FINISHED, result.status());
        }
        double mean = (balance(GUILD_A, P1) - before) / (double) games / 1_000;
        NumberGuessRecord record = service.getRecord(GUILD_A, P1.userId());
        System.out.printf("[숫자맞추기 서비스 %d판] 성공률=%.3f, 평균 손익=%.4fB%n", games,
                record.successes() / (double) games, mean);
        assertEquals(games, record.totalGames());
        assertEquals(balance(GUILD_A, P1) - before, record.netProfit());   // 전적의 누적 순손익 = 실제 잔액 변화
        assertEquals(-0.5, mean, 0.25);
    }

    // ===== 힌트 없음 =====

    @Test
    void 진행_화면과_버튼에는_정답이_드러나지_않는다() throws Exception {
        NumberGuessService randomService = new NumberGuessService(new NumberGuessRepository(), new UserRepository(),
                economy, databaseManager, clock, new Random(11));
        for (int i = 0; i < 200; i++) {
            RacePlayer player = new RacePlayer(10_000 + i, "u" + i, "n" + i);
            fund(GUILD_A, player, 3_000);
            NumberGuessGame game = randomService.start(GUILD_A, "서버A", player, 1_000).game();
            GuessResult first = randomService.guess(GUILD_A, player.userId(), game.id(), 1 + i % 10);
            if (first.status() != GuessResult.Status.CONTINUE) {
                continue;   // 바로 맞힌 게임은 결과 화면이라 정답을 보여줘도 된다
            }
            NumberGuessGame shown = first.game();
            // 정답만 다른 같은 게임과 화면, 버튼이 완전히 같아야 정답을 알 수 없다.
            int other = shown.answer() % 10 + 1;
            if (shown.alreadyGuessed(other)) {
                other = other % 10 + 1;
            }
            NumberGuessGame otherAnswer = new NumberGuessGame(shown.id(), shown.guildId(), shown.userId(),
                    shown.betAmount(), shown.heldAmount(), other,
                    shown.guesses(), shown.status(), 0, 0, shown.startedAtMillis(), shown.lastActionAtMillis());

            assertEquals(NumberGuessEmbedFactory.inProgress("n", shown).toData().toString(),
                    NumberGuessEmbedFactory.inProgress("n", otherAnswer).toData().toString());
            assertEquals(buttonIds(shown), buttonIds(otherAnswer));
            String text = NumberGuessEmbedFactory.inProgress("n", shown).toData().toString();
            assertFalse(text.contains("높") || text.contains("낮") || text.contains("UP") || text.contains("DOWN"));
            randomService.cancelAndRefund(game.id());
        }
    }

    @Test
    void 틀린_숫자는_다시_고를_수_없고_버튼이_비활성화된다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(10);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();

        GuessResult first = service.guess(GUILD_A, P1.userId(), game.id(), 4);
        GuessResult again = service.guess(GUILD_A, P1.userId(), game.id(), 4);

        assertEquals(GuessResult.Status.CONTINUE, first.status());
        assertEquals(GuessResult.Status.IGNORED, again.status());
        assertEquals(1, game(game.id()).attemptsUsed());
        for (ActionRow row : NumberGuessEmbedFactory.numberRows(game(game.id()))) {
            for (Button button : row.getButtons()) {
                assertEquals("4".equals(button.getLabel()), button.isDisabled(), button.getLabel());
            }
        }
        assertEquals(GuessResult.Status.INVALID_NUMBER, service.guess(GUILD_A, P1.userId(), game.id(), 11).status());
        assertEquals(GuessResult.Status.INVALID_NUMBER, service.guess(GUILD_A, P1.userId(), game.id(), 0).status());
    }

    // ===== 중복 방지 =====

    @Test
    void 시작_버튼을_여러_번_눌러도_게임은_하나이고_한_번만_차감된다() throws Exception {
        fund(GUILD_A, P1, 30_000);

        StartResult first = start(GUILD_A, P1, 1_000);
        StartResult second = start(GUILD_A, P1, 1_000);

        assertEquals(StartResult.Status.STARTED, first.status());
        assertEquals(StartResult.Status.ALREADY_ACTIVE, second.status());
        assertEquals(first.game().id(), second.game().id());
        assertEquals(27_000, balance(GUILD_A, P1));
    }

    @Test
    void 시작을_동시에_8번_눌러도_게임은_하나이고_한_번만_차감된다() throws Exception {
        fund(GUILD_A, P1, 30_000);

        List<StartResult> results = runConcurrently(8, () -> start(GUILD_A, P1, 1_000));

        assertEquals(1, results.stream().filter(r -> r.status() == StartResult.Status.STARTED).count());
        assertEquals(1, count("number_guess_games"));
        assertEquals(27_000, balance(GUILD_A, P1));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'NUMBER_GUESS_BET'"));
    }

    @Test
    void 같은_틀린_숫자를_동시에_8번_눌러도_시도는_한_번만_소모된다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(10);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();

        List<GuessResult> results = runConcurrently(8, () -> service.guess(GUILD_A, P1.userId(), game.id(), 3));

        assertEquals(1, results.stream().filter(r -> r.status() == GuessResult.Status.CONTINUE).count());
        assertEquals(List.of(3), game(game.id()).guesses());
    }

    @Test
    void 정답을_동시에_8번_눌러도_정산과_지급과_전적은_한_번만_처리된다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(6);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();

        List<GuessResult> results = runConcurrently(8, () -> service.guess(GUILD_A, P1.userId(), game.id(), 6));

        assertEquals(1, results.stream().filter(r -> r.status() == GuessResult.Status.FINISHED).count());
        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'NUMBER_GUESS_PAYOUT'"));
        assertEquals(1, service.getRecord(GUILD_A, P1.userId()).totalGames());
        // 끝난 뒤에 다시 눌러도 아무 것도 바뀌지 않는다.
        assertEquals(GuessResult.Status.ALREADY_FINISHED, service.guess(GUILD_A, P1.userId(), game.id(), 6).status());
        assertEquals(7_000, balance(GUILD_A, P1));
    }

    @Test
    void 서로_다른_숫자를_동시에_눌러도_각_시도는_한_번씩만_기록되고_정산은_한_번이다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(10);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();

        List<Integer> numbers = List.of(1, 2, 3, 4, 5, 6, 7, 8);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<GuessResult>> futures = new ArrayList<>();
        for (int n : numbers) {
            futures.add(pool.submit(() -> {
                go.await();
                return service.guess(GUILD_A, P1.userId(), game.id(), n);
            }));
        }
        go.countDown();
        for (Future<GuessResult> f : futures) {
            f.get();
        }
        pool.shutdownNow();

        NumberGuessGame after = game(game.id());
        assertTrue(after.attemptsUsed() >= 1 && after.attemptsUsed() <= 5);
        assertEquals(after.guesses().stream().distinct().count(), after.attemptsUsed());   // 같은 숫자 두 번 없음
        long paid = countWhere("wallet_transactions", "reason = 'NUMBER_GUESS_PAYOUT'");
        assertTrue(paid == 0, "정답(10)을 누르지 않았으므로 지급이 없다");
        assertEquals(after.active() ? 0 : 1, service.getRecord(GUILD_A, P1.userId()).totalGames());
    }

    // ===== 소유자 확인 =====

    @Test
    void 다른_사용자의_클릭은_게임에_영향이_없다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(5);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();

        GuessResult other = service.guess(GUILD_A, P2.userId(), game.id(), 5);

        assertEquals(GuessResult.Status.NOT_OWNER, other.status());
        assertNull(other.game());   // 정답이 담긴 게임 정보를 돌려주지 않는다
        assertEquals(0, game(game.id()).attemptsUsed());
        assertTrue(game(game.id()).active());
        assertEquals(GuessResult.Status.NOT_FOUND, service.guess(GUILD_B, P1.userId(), game.id(), 5).status());
        assertEquals(GuessResult.Status.NOT_FOUND, service.guess(GUILD_A, P1.userId(), 999_999, 5).status());
    }

    // ===== 오류와 롤백 =====

    @Test
    void 차감이_실패하면_게임_기록도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 30_000);
        NumberGuessService broken = newService(failingSpend());

        assertThrows(SQLException.class, () -> broken.start(GUILD_A, "서버A", P1, 1_000));

        assertEquals(0, count("number_guess_games"));
        assertEquals(30_000, balance(GUILD_A, P1));
    }

    @Test
    void 정산_중_지급이_실패하면_시도까지_모두_취소되고_다시_시도할_수_있다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(2);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        NumberGuessService brokenPayout = newService(failingCredit(NumberGuessService.PAYOUT_REASON));

        assertThrows(SQLException.class, () -> brokenPayout.guess(GUILD_A, P1.userId(), game.id(), 2));

        NumberGuessGame after = game(game.id());
        assertTrue(after.active());
        assertEquals(0, after.attemptsUsed());   // 시도도 기록되지 않았다
        assertEquals(0, balance(GUILD_A, P1));
        assertEquals(0, count("number_guess_stats"));

        GuessResult retry = service.guess(GUILD_A, P1.userId(), game.id(), 2);
        assertEquals(GuessResult.Status.FINISHED, retry.status());
        assertEquals(1, retry.game().solvedAttempt());
        assertEquals(7_000, balance(GUILD_A, P1));
    }

    @Test
    void 취소하면_보관액이_전액_환불되고_전적에서_제외되며_두_번_환불되지_않는다() throws Exception {
        fund(GUILD_A, P1, 9_000);
        NumberGuessGame game = start(GUILD_A, P1, 3_000).game();
        assertEquals(0, balance(GUILD_A, P1));

        assertTrue(service.cancelAndRefund(game.id()));
        assertFalse(service.cancelAndRefund(game.id()));

        assertEquals(9_000, balance(GUILD_A, P1));
        assertEquals(NumberGuessGame.Status.VOIDED, game(game.id()).status());
        assertEquals(1, countWhere("wallet_transactions", "reason = 'NUMBER_GUESS_REFUND'"));
        assertEquals(0, count("number_guess_stats"));
        assertEquals(GuessResult.Status.ALREADY_FINISHED, service.guess(GUILD_A, P1.userId(), game.id(), 1).status());
    }

    @Test
    void 이미_정산된_게임은_취소할_수_없다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(1);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        service.guess(GUILD_A, P1.userId(), game.id(), 1);

        assertFalse(service.cancelAndRefund(game.id()));
        assertEquals(7_000, balance(GUILD_A, P1));
    }

    // ===== 방치와 복구 =====

    @Test
    void 삼분이_지나면_남은_기회를_자동으로_진행해_정산한다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(10);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        service.guess(GUILD_A, P1.userId(), game.id(), 9);

        clock.advance(Duration.ofMinutes(2));
        assertTrue(service.finishIfIdle(game.id()).isEmpty());   // 아직 방치가 아니다
        assertTrue(game(game.id()).active());

        clock.advance(Duration.ofMinutes(2));
        GuessResult result = service.finishIfIdle(game.id()).orElseThrow();   // 남은 숫자 중 작은 순서(1,2,3,4)

        assertEquals(GuessResult.Status.FINISHED, result.status());
        assertEquals(List.of(9, 1, 2, 3, 4), result.game().guesses());
        assertEquals(NumberGuessGame.Status.FAILED, result.game().status());
        assertEquals(0, balance(GUILD_A, P1));
        assertTrue(service.finishIfIdle(game.id()).isEmpty());   // 두 번 정산되지 않는다
    }

    @Test
    void 자동_진행에서_정답이_나오면_그_시도에_맞게_정산한다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(3);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        clock.advance(Duration.ofMinutes(4));

        GuessResult result = service.finishIfIdle(game.id()).orElseThrow();   // 1, 2, 3 → 3번째 성공

        assertEquals(3, result.game().solvedAttempt());
        assertEquals(5_000, balance(GUILD_A, P1));
    }

    @Test
    void 방치된_게임은_다음_시작_때_먼저_정산된다() throws Exception {
        fund(GUILD_A, P1, 6_000);
        random.answer(10);
        NumberGuessGame old = start(GUILD_A, P1, 1_000).game();
        clock.advance(Duration.ofMinutes(4));

        StartResult fresh = start(GUILD_A, P1, 1_000);

        assertEquals(StartResult.Status.STARTED, fresh.status());
        assertEquals(NumberGuessGame.Status.FAILED, game(old.id()).status());
        assertEquals(0, balance(GUILD_A, P1));
    }

    @Test
    void 봇_재시작_복구는_끝나지_않은_모든_게임을_정산하고_다시_실행해도_변화가_없다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        fund(GUILD_B, P2, 3_000);
        random.answer(1);
        NumberGuessGame g1 = start(GUILD_A, P1, 1_000).game();
        random.answer(10);
        NumberGuessGame g2 = start(GUILD_B, P2, 1_000).game();

        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        NumberGuessService restartedService = new NumberGuessService(new NumberGuessRepository(),
                new UserRepository(), restartedEconomy, restarted, clock, new ScriptedRandom());

        assertEquals(2, restartedService.recoverPendingGames());
        assertEquals(0, restartedService.recoverPendingGames());

        assertEquals(NumberGuessGame.Status.SUCCESS, game(g1.id()).status());   // 1번째 자동 선택 1 = 정답
        assertEquals(NumberGuessGame.Status.FAILED, game(g2.id()).status());
        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(0, balance(GUILD_B, P2));
    }

    @Test
    void 복구_중_한_게임이_실패해도_나머지는_계속_처리된다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        fund(GUILD_A, P2, 3_000);
        random.answer(1);    // 자동 진행 첫 선택(1)이 정답 → 지급이 필요하다
        NumberGuessGame g1 = start(GUILD_A, P1, 1_000).game();
        random.answer(10);   // 1~5 모두 틀림 → 지급이 없다
        NumberGuessGame g2 = start(GUILD_A, P2, 1_000).game();
        NumberGuessService allCreditsFail = newService(failingCredit(""));

        assertEquals(1, allCreditsFail.recoverPendingGames());

        assertTrue(game(g1.id()).active());   // 지급도 환불도 실패한 게임은 안전하게 남는다
        assertEquals(0, game(g1.id()).attemptsUsed());
        assertEquals(NumberGuessGame.Status.FAILED, game(g2.id()).status());
        assertEquals(1, service.recoverPendingGames());
        assertEquals(7_000, balance(GUILD_A, P1));
    }

    @Test
    void 정산이_기술적으로_불가능하면_취소하고_전액_환불한다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(1);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        NumberGuessService brokenPayout = newService(failingCredit(NumberGuessService.PAYOUT_REASON));

        assertEquals(1, brokenPayout.recoverPendingGames());

        assertEquals(NumberGuessGame.Status.VOIDED, game(game.id()).status());
        assertEquals(3_000, balance(GUILD_A, P1));
        assertEquals(0, count("number_guess_stats"));
    }

    // ===== 서버별 분리, 여러 사용자 =====

    @Test
    void 서버가_다르면_잔액과_진행_중_게임과_전적이_분리된다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        fund(GUILD_B, P1, 6_000);
        random.answer(1);
        NumberGuessGame a = start(GUILD_A, P1, 1_000).game();
        random.answer(1);
        NumberGuessGame b = start(GUILD_B, P1, 2_000).game();   // 같은 사용자라도 서버마다 하나씩

        service.guess(GUILD_A, P1.userId(), a.id(), 1);

        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(0, balance(GUILD_B, P1));
        assertEquals(1, service.getRecord(GUILD_A, P1.userId()).totalGames());
        assertEquals(0, service.getRecord(GUILD_B, P1.userId()).totalGames());
        assertTrue(game(b.id()).active());
    }

    @Test
    void 여러_사용자가_동시에_진행해도_잔액이_정확하다() throws Exception {
        NumberGuessService randomService = new NumberGuessService(new NumberGuessRepository(), new UserRepository(),
                economy, databaseManager, clock, new Random(3));
        int users = 8;
        for (int i = 0; i < users; i++) {
            fund(GUILD_A, new RacePlayer(500 + i, "u" + i, "n" + i), 30_000);
        }
        // 각 사용자가 독립 스레드에서 한 판씩 끝까지 진행한다.
        ExecutorService pool = Executors.newFixedThreadPool(users);
        List<Future<Long>> futures = new ArrayList<>();
        for (int i = 0; i < users; i++) {
            RacePlayer player = new RacePlayer(500 + i, "u" + i, "n" + i);
            futures.add(pool.submit(() -> {
                NumberGuessGame game = randomService.start(GUILD_A, "서버A", player, 2_000).game();
                GuessResult result;
                int n = 1;
                do {
                    result = randomService.guess(GUILD_A, player.userId(), game.id(), n++);
                } while (result.status() == GuessResult.Status.CONTINUE);
                return result.settlement().netProfit();
            }));
        }
        long totalNet = 0;
        for (Future<Long> f : futures) {
            totalNet += f.get();
        }
        pool.shutdownNow();

        long totalBalance = 0;
        for (int i = 0; i < users; i++) {
            long b = economy.getBalance(GUILD_A, 500 + i);
            totalBalance += b;
            assertEquals(30_000 + service.getRecord(GUILD_A, 500 + i).netProfit(), b);
        }
        assertEquals(users * 30_000L + totalNet, totalBalance);
    }

    // ===== 전적 =====

    @Test
    void 전적은_성공_실패_시도별_성공_누적_순손익_연속_성공을_기록한다() throws Exception {
        fund(GUILD_A, P1, 100_000);
        playTo(P1, 1);   // 1번째 성공 +4,000
        playTo(P1, 3);   // 3번째 성공 +2,000
        playTo(P1, 0);   // 실패 -3,000
        playTo(P1, 5);   // 5번째 성공 0
        playTo(P1, 2);   // 2번째 성공 +3,000

        NumberGuessRecord record = service.getRecord(GUILD_A, P1.userId());

        assertEquals(5, record.totalGames());
        assertEquals(4, record.successes());
        assertEquals(1, record.failures());
        assertEquals(List.of(1L, 1L, 1L, 0L, 1L), record.successByAttempt());
        assertEquals(6_000, record.netProfit());
        assertEquals(2, record.currentStreak());
        assertEquals(2, record.maxStreak());
        assertEquals(80.0, record.winRatePercent(), 1e-9);
        assertEquals(106_000, balance(GUILD_A, P1));
    }

    @Test
    void 같은_게임의_결과는_전적에_두_번_기록되지_않는다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(1);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        service.guess(GUILD_A, P1.userId(), game.id(), 1);

        boolean again = databaseManager.executeInTransaction(connection ->
                new NumberGuessRepository().recordOutcome(connection, game(game.id())));

        assertFalse(again);
        assertEquals(1, service.getRecord(GUILD_A, P1.userId()).totalGames());
    }

    @Test
    void 전적이_없으면_모두_0이다() throws Exception {
        assertEquals(NumberGuessRecord.empty(), service.getRecord(GUILD_A, P1.userId()));
        assertEquals(0.0, NumberGuessRecord.empty().winRatePercent());
    }

    @Test
    void DB는_한_사용자의_진행_중_게임_두_개와_잘못된_정답을_허용하지_않는다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        start(GUILD_A, P1, 1_000);

        assertThrows(SQLException.class, () -> execute("INSERT INTO number_guess_games (guild_id, user_id, "
                + "bet_amount, held_amount, answer, status, started_at, last_action_at) VALUES ("
                + GUILD_A + ", 1, 1000, 3000, 5, 'ACTIVE', 0, 0)"));
        assertThrows(SQLException.class, () -> execute("INSERT INTO number_guess_games (guild_id, user_id, "
                + "bet_amount, held_amount, answer, status, started_at, last_action_at) VALUES ("
                + GUILD_A + ", 1, 1000, 3000, 11, 'FAILED', 0, 0)"));
    }

    @Test
    void 숫자_맞추기는_다른_게임의_기록과_거래_사유를_섞지_않는다() throws Exception {
        fund(GUILD_A, P1, 3_000);
        random.answer(1);
        NumberGuessGame game = start(GUILD_A, P1, 1_000).game();
        service.guess(GUILD_A, P1.userId(), game.id(), 1);

        assertEquals(0, count("card_duel_games"));
        assertEquals(0, count("horse_race_bets"));
        assertEquals(0, countWhere("wallet_transactions",
                "reason NOT IN ('TEST_FUNDS', 'NUMBER_GUESS_BET', 'NUMBER_GUESS_PAYOUT')"));
    }

    // ===== 도우미 =====

    private NumberGuessService newService(EconomyService economyService) {
        return new NumberGuessService(new NumberGuessRepository(), new UserRepository(), economyService,
                databaseManager, clock, random);
    }

    private StartResult start(long guildId, RacePlayer player, long amount) throws SQLException {
        return service.start(guildId, "서버" + guildId, player, amount);
    }

    /** 1,000원을 걸고 attempt번째(0이면 실패)에 맞히도록 진행한다. */
    private void playTo(RacePlayer player, int attempt) throws SQLException {
        random.answer(attempt == 0 ? 10 : attempt);
        NumberGuessGame game = start(GUILD_A, player, 1_000).game();
        GuessResult result;
        int n = 1;
        do {
            result = service.guess(GUILD_A, player.userId(), game.id(), n++);
        } while (result.status() == GuessResult.Status.CONTINUE);
    }

    private void fund(long guildId, RacePlayer player, long amount) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버" + guildId,
                    player.userId(), player.username(), player.displayName());
            return economy.credit(connection, guildId, player.userId(), amount, "TEST_FUNDS");
        });
    }

    private long balance(long guildId, RacePlayer player) throws SQLException {
        return economy.getBalance(guildId, player.userId());
    }

    private NumberGuessGame game(long gameId) throws SQLException {
        return service.findGame(gameId).orElseThrow();
    }

    private static List<String> buttonIds(NumberGuessGame game) {
        List<String> ids = new ArrayList<>();
        for (ActionRow row : NumberGuessEmbedFactory.numberRows(game)) {
            for (Button button : row.getButtons()) {
                ids.add(button.getCustomId() + "|" + button.getLabel() + "|" + button.isDisabled());
            }
        }
        return ids;
    }

    private List<String> transactions(long guildId, RacePlayer player) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT transaction_type, reason, amount FROM wallet_transactions "
                     + "WHERE guild_id = " + guildId + " AND user_id = " + player.userId() + " ORDER BY id")) {
            while (rs.next()) {
                rows.add(rs.getString(1) + " " + rs.getString(2) + " " + rs.getLong(3));
            }
        }
        return rows;
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private int count(String table) throws SQLException {
        return countWhere(table, "1 = 1");
    }

    private int countWhere(String table, String condition) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE " + condition)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private EconomyService failingCredit(String onlyReason) {
        return new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId,
                               long amount, String reason) throws SQLException {
                if (onlyReason == null || onlyReason.isEmpty() || onlyReason.equals(reason)) {
                    throw new SQLException("테스트용 지급 실패");
                }
                return super.credit(connection, guildId, userId, amount, reason);
            }
        };
    }

    private EconomyService failingSpend() {
        return new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public OptionalLong spend(Connection connection, long guildId, long userId,
                                      long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 차감 실패");
            }
        };
    }

    private <T> List<T> runConcurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 정답과 자동 선택을 정할 수 있는 난수. answer(n)으로 다음 게임의 정답을 정하고,
     * 그 밖의 nextInt(bound)는 0을 돌려준다. (자동 진행은 남은 숫자 중 가장 작은 수를 고른다)
     */
    private static final class ScriptedRandom extends Random {
        private final Deque<Integer> queue = new ArrayDeque<>();

        synchronized void answer(int number) {
            queue.add(number - 1);
        }

        @Override
        public synchronized int nextInt(int bound) {
            Integer next = queue.poll();
            return next == null ? 0 : Math.min(next, bound - 1);
        }
    }

    /** 테스트에서 시간을 원하는 만큼 앞으로 움직일 수 있는 시계 */
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
