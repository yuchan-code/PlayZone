package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.BetPreview;
import com.playzone.model.Card;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;
import com.playzone.model.RacePlayer;
import com.playzone.repository.CardDuelRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.CardDuelService.RevealResult;
import com.playzone.service.CardDuelService.StartResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 카드 대결의 카드 배분, 결과 공개, 베팅(차감, 정산, 환불), 중복 클릭 방지, 방치와 재시작 복구,
 * 서버별 분리, 전적을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다.
 */
class CardDuelServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "player1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "player2", "플레이어2");

    private static final Card K_SPADE = new Card(CardRank.KING, CardSuit.SPADE);
    private static final Card K_HEART = new Card(CardRank.KING, CardSuit.HEART);
    private static final Card Q_HEART = new Card(CardRank.QUEEN, CardSuit.HEART);
    private static final Card TWO_CLUB = new Card(CardRank.TWO, CardSuit.CLUB);
    private static final Card THREE_DIAMOND = new Card(CardRank.THREE, CardSuit.DIAMOND);
    private static final Card FIVE_HEART = new Card(CardRank.FIVE, CardSuit.HEART);
    private static final Card FIVE_SPADE = new Card(CardRank.FIVE, CardSuit.SPADE);

    /** 뽑는 순서: 사용자 첫 카드, PlayZone 첫 카드, 사용자 둘째 카드, PlayZone 둘째 카드 */
    private static final List<Card> USER_WINS = List.of(K_SPADE, TWO_CLUB, Q_HEART, THREE_DIAMOND);     // 25 vs 5
    private static final List<Card> PLAYZONE_WINS = List.of(TWO_CLUB, K_SPADE, THREE_DIAMOND, Q_HEART); // 5 vs 25
    private static final List<Card> DRAW = List.of(K_SPADE, K_HEART, FIVE_HEART, FIVE_SPADE);           // 18 vs 18

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private CardDuelRepository gameRepository;
    private MutableClock clock;
    private CardDuelService service;

    private volatile List<Card> nextDeal = USER_WINS;
    private final AtomicInteger deckRequests = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        gameRepository = new CardDuelRepository();
        clock = new MutableClock(Instant.parse("2026-11-28T03:00:00Z"));
        service = newService(economy);
    }

    // ===== 카드 배분 =====

    @Test
    void 게임을_시작하면_두_장씩_네_장이_서로_다르게_배분되고_결과가_계산된다() throws Exception {
        CardDuelService randomService = new CardDuelService(gameRepository, new UserRepository(),
                economy, databaseManager, clock, randomDecks(new Random(8)));

        for (int i = 0; i < 200; i++) {
            RacePlayer player = new RacePlayer(1_000 + i, "user" + i, "닉네임" + i);
            fund(GUILD_A, player, CardDuelService.MIN_BET);
            CardDuelGame game = randomService.startGame(GUILD_A, "서버A", player, CardDuelService.MIN_BET).game();

            Set<Card> four = new HashSet<>(List.of(
                    game.userHand().first(), game.userHand().second(),
                    game.playzoneHand().first(), game.playzoneHand().second()));
            assertEquals(4, four.size(), "게임 " + i + ": 같은 카드가 두 번 배분되었습니다.");
            assertEquals(CardDuelOutcome.decide(game.userHand().score(), game.playzoneHand().score()),
                    game.outcome());
        }
    }

    @Test
    void 매_게임마다_덱을_새로_섞는다() throws Exception {
        startPaid(GUILD_A, P1);
        startPaid(GUILD_A, P2);

        assertEquals(2, deckRequests.get());   // 게임 시작마다 덱을 새로 요청한다.
    }

    @Test
    void 카드와_결과는_결과_확인_전_배분_시점에_이미_결정되어_저장된다() throws Exception {
        nextDeal = PLAYZONE_WINS;

        CardDuelGame game = startPaid(GUILD_A, P1).game();

        assertEquals(CardDuelGame.Status.DEALT, game.status());
        assertEquals(CardDuelOutcome.PLAYZONE_WIN, game.outcome());
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT user_card1, user_card2, playzone_card1, playzone_card2, outcome, status "
                             + "FROM card_duel_games WHERE id = ?")) {
            ps.setLong(1, game.id());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("2C", rs.getString("user_card1"));
                assertEquals("3D", rs.getString("user_card2"));
                assertEquals("KS", rs.getString("playzone_card1"));
                assertEquals("QH", rs.getString("playzone_card2"));
                assertEquals("PLAYZONE_WIN", rs.getString("outcome"));
                assertEquals("DEALT", rs.getString("status"));
            }
        }
    }

    // ===== 결과 확인: 재추첨 없음, 소유자 확인 =====

    @Test
    void 결과를_확인하면_미리_배분된_카드가_그대로_공개되고_다시_뽑지_않는다() throws Exception {
        CardDuelGame dealt = startPaid(GUILD_A, P1).game();
        int requestsAfterStart = deckRequests.get();

        RevealResult reveal = service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(RevealResult.Status.REVEALED, reveal.status());
        assertEquals(dealt.userHand(), reveal.game().userHand());
        assertEquals(dealt.playzoneHand(), reveal.game().playzoneHand());
        assertEquals(dealt.outcome(), reveal.game().outcome());
        assertEquals(requestsAfterStart, deckRequests.get());   // 결과 확인은 덱을 다시 요청하지 않는다
    }

    @Test
    void 결과_확인을_여러_번_눌러도_카드가_바뀌지_않는다() throws Exception {
        CardDuelGame dealt = startPaid(GUILD_A, P1).game();
        service.reveal(GUILD_A, P1.userId(), dealt.id());
        nextDeal = PLAYZONE_WINS;   // 혹시 다시 뽑는다면 다른 카드가 나오도록 덱을 바꿔 둔다.

        RevealResult again = service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(RevealResult.Status.ALREADY_REVEALED, again.status());
        assertEquals(dealt.userHand(), again.game().userHand());
        assertEquals(dealt.playzoneHand(), again.game().playzoneHand());
        assertEquals(1, deckRequests.get());
    }

    @Test
    void 게임을_시작한_사용자만_결과를_확인할_수_있고_다른_사용자는_정산을_일으킬_수_없다() throws Exception {
        fund(GUILD_A, P1, 20_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        RevealResult other = service.reveal(GUILD_A, P2.userId(), dealt.id());

        assertEquals(RevealResult.Status.NOT_OWNER, other.status());
        assertNull(other.game());   // 공개되지 않은 카드를 돌려주지 않는다
        assertEquals(CardDuelGame.Status.DEALT, game(dealt.id()).status());
        assertEquals(CardDuelGame.BetStatus.HELD, game(dealt.id()).betStatus());
        assertEquals(10_000, balance(GUILD_A, P1));   // 정산되지 않았다
        assertEquals(0, count("card_duel_stats"));
        assertEquals(RevealResult.Status.REVEALED, service.reveal(GUILD_A, P1.userId(), dealt.id()).status());
    }

    @Test
    void 다른_서버에서는_게임을_찾을_수_없다() throws Exception {
        CardDuelGame dealt = startPaid(GUILD_A, P1).game();

        assertEquals(RevealResult.Status.NOT_FOUND, service.reveal(GUILD_B, P1.userId(), dealt.id()).status());
        assertEquals(RevealResult.Status.NOT_FOUND, service.reveal(GUILD_A, P1.userId(), 999_999).status());
        assertEquals(CardDuelGame.Status.DEALT, game(dealt.id()).status());
    }

    // ===== 무료 모드 제거 =====

    @Test
    void 베팅_없이_0원으로는_게임을_시작할_수_없고_아무것도_바뀌지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        int transactionsBefore = count("wallet_transactions");

        StartResult start = service.startGame(GUILD_A, "서버A", P1, 0);

        assertEquals(StartResult.Status.AMOUNT_TOO_LOW, start.status());
        assertNull(start.game());
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_games"));
        assertEquals(transactionsBefore, count("wallet_transactions"));
    }

    @Test
    void 예전에_저장된_무료_게임_기록은_복구되어_전적에_남고_재화는_움직이지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        int transactionsBefore = count("wallet_transactions");
        insertDealtDirectly(GUILD_A, P1.userId(), "'NONE'", 0);   // 예전 무료 게임 (USER_WIN)

        assertEquals(1, service.recoverPendingGames());

        assertEquals(new CardDuelRecord(1, 1, 0, 0, 1, 1), record(GUILD_A, P1));
        assertEquals(5_000, balance(GUILD_A, P1));                        // 보상이 없다
        assertEquals(transactionsBefore, count("wallet_transactions"));   // 거래도 없다
        assertEquals(CardDuelGame.BetStatus.NONE, game(1).betStatus());
        // 예전 무료 게임이 끝난 뒤에는 베팅 게임을 시작할 수 있다.
        assertEquals(StartResult.Status.STARTED, startBet(GUILD_A, P1, 1_000, USER_WINS).status());
    }

    // ===== 베팅 금액 규칙 =====

    @Test
    void 최소_베팅_금액_1000원은_정상_처리되고_시작할_때_차감된다() throws Exception {
        fund(GUILD_A, P1, 1_000);

        StartResult start = startBet(GUILD_A, P1, 1_000, USER_WINS);

        assertEquals(StartResult.Status.STARTED, start.status());
        assertEquals(0, start.balance());
        assertEquals(0, balance(GUILD_A, P1));
        assertEquals(1_000, start.game().betAmount());
        assertEquals(CardDuelGame.BetStatus.HELD, start.game().betStatus());
        assertEquals(List.of("EARN TEST_FUNDS 1000 -> 1000", "SPEND CARD_DUEL_BET 1000 -> 0"),
                transactions(GUILD_A, P1));
    }

    @Test
    void 천원_미만이거나_음수인_금액은_거부되고_아무것도_바뀌지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        int transactionsBefore = count("wallet_transactions");

        for (long amount : new long[]{999, 1, -1, -1_000}) {
            StartResult start = startBet(GUILD_A, P1, amount, USER_WINS);

            assertEquals(StartResult.Status.AMOUNT_TOO_LOW, start.status(), "amount " + amount);
            assertNull(start.game());
        }
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_games"));
        assertEquals(transactionsBefore, count("wallet_transactions"));
    }

    @Test
    void 잔액보다_큰_금액은_거부되고_게임도_차감도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        int transactionsBefore = count("wallet_transactions");

        StartResult start = startBet(GUILD_A, P1, 5_001, USER_WINS);

        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, start.status());
        assertEquals(5_000, start.balance());
        assertNull(start.game());
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_games"));   // 먼저 만든 게임 기록도 함께 취소된다
        assertEquals(transactionsBefore, count("wallet_transactions"));
        // 잔액 부족 뒤에도 새로 시작할 수 있다.
        assertEquals(StartResult.Status.STARTED, startBet(GUILD_A, P1, 5_000, USER_WINS).status());
    }

    @Test
    void 최대_베팅_금액은_보유_잔액_전부이다() throws Exception {
        fund(GUILD_A, P1, 5_000);

        StartResult start = startBet(GUILD_A, P1, 5_000, USER_WINS);

        assertEquals(StartResult.Status.STARTED, start.status());
        assertEquals(0, balance(GUILD_A, P1));
    }

    @Test
    void 지갑이_없는_사용자는_베팅할_수_없다() throws Exception {
        StartResult start = startBet(GUILD_A, P1, 1_000, USER_WINS);

        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, start.status());
        assertEquals(0, count("card_duel_games"));
        assertEquals(0, count("wallets"));
    }

    @Test
    void 베팅_전_확인은_금액을_차감하지_않고_예상_잔액을_알려준다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        BetPreview ok = service.previewBet(GUILD_A, P1.userId(), 10_000);
        BetPreview low = service.previewBet(GUILD_A, P1.userId(), 999);
        BetPreview insufficient = service.previewBet(GUILD_A, P1.userId(), 50_001);

        assertEquals(BetPreview.Status.OK, ok.status());
        assertEquals(40_000, ok.balanceAfter());
        assertEquals(BetPreview.Status.AMOUNT_TOO_LOW, low.status());
        assertEquals(BetPreview.Status.INSUFFICIENT_FUNDS, insufficient.status());
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_games"));
    }

    // ===== 승리, 패배, 무승부 정산 =====

    @Test
    void 승리하면_베팅액의_2배가_원금_포함으로_지급된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        assertEquals(40_000, balance(GUILD_A, P1));   // 게임 시작 시점에 이미 차감되어 있다

        RevealResult reveal = service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(CardDuelGame.BetStatus.WON, reveal.bet().status());
        assertEquals(10_000, reveal.bet().amount());
        assertEquals(20_000, reveal.bet().payout());      // 원금 10,000 + 순이익 10,000
        assertEquals(10_000, reveal.bet().netProfit());
        assertEquals(60_000, reveal.bet().balanceAfter());
        assertEquals(60_000, balance(GUILD_A, P1));
        assertEquals(CardDuelGame.BetStatus.WON, reveal.game().betStatus());
        assertEquals(20_000, reveal.game().betPayout());
        assertEquals(1, record(GUILD_A, P1).wins());
    }

    @Test
    void 패배하면_베팅_금액을_돌려받지_못한다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, PLAYZONE_WINS).game();
        int transactionsBefore = count("wallet_transactions");

        RevealResult reveal = service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(CardDuelGame.BetStatus.LOST, reveal.bet().status());
        assertEquals(0, reveal.bet().payout());
        assertEquals(-10_000, reveal.bet().netProfit());
        assertEquals(40_000, reveal.bet().balanceAfter());
        assertEquals(40_000, balance(GUILD_A, P1));
        assertEquals(transactionsBefore, count("wallet_transactions"));   // 패배는 지급 거래가 없다
        assertEquals(1, record(GUILD_A, P1).losses());
    }

    @Test
    void 무승부이면_베팅_금액이_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, DRAW).game();

        RevealResult reveal = service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(CardDuelGame.BetStatus.REFUNDED, reveal.bet().status());
        assertEquals(10_000, reveal.bet().payout());
        assertEquals(0, reveal.bet().netProfit());
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(1, record(GUILD_A, P1).draws());   // 전적에는 무승부로 기록된다
    }

    @Test
    void 거래_내역에_베팅_차감_승리_지급_환불이_카드_전용_사유로_구분되어_기록된다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        playBet(P1, 10_000, USER_WINS);      // 승리
        playBet(P1, 4_000, DRAW);            // 무승부(환불)
        playBet(P1, 6_000, PLAYZONE_WINS);   // 패배

        assertEquals(List.of(
                "EARN TEST_FUNDS 50000 -> 50000",
                "SPEND CARD_DUEL_BET 10000 -> 40000",
                "EARN CARD_DUEL_BET_WIN 20000 -> 60000",
                "SPEND CARD_DUEL_BET 4000 -> 56000",
                "EARN CARD_DUEL_BET_REFUND 4000 -> 60000",
                "SPEND CARD_DUEL_BET 6000 -> 54000"), transactions(GUILD_A, P1));
        assertEquals(0, countWhere("wallet_transactions", "reason LIKE 'HORSE_%'"));   // 경마 사유와 섞이지 않는다
    }

    // ===== 중복 차감, 중복 지급 방지 =====

    @Test
    void 결과_확인을_여러_번_눌러도_정산은_한_번만_된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        service.reveal(GUILD_A, P1.userId(), dealt.id());
        service.reveal(GUILD_A, P1.userId(), dealt.id());
        service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(60_000, balance(GUILD_A, P1));
        assertEquals(3, count("wallet_transactions"));   // 처음 지급, 차감, 승리 지급
        assertEquals(1, record(GUILD_A, P1).totalGames());
    }

    @Test
    void 동시에_여러_번_눌러도_정산과_전적은_한_번만_처리된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        List<RevealResult> results = runConcurrently(8,
                () -> service.reveal(GUILD_A, P1.userId(), dealt.id()));

        assertEquals(1, results.stream().filter(r -> r.status() == RevealResult.Status.REVEALED).count());
        assertEquals(7, results.stream().filter(r -> r.status() == RevealResult.Status.ALREADY_REVEALED).count());
        assertEquals(60_000, balance(GUILD_A, P1));
        assertEquals(3, count("wallet_transactions"));
        assertEquals(1, record(GUILD_A, P1).totalGames());
    }

    @Test
    void 진행_중인_게임이_있으면_다시_시작해도_차감되지_않고_기존_게임을_알려준다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        StartResult first = startBet(GUILD_A, P1, 10_000, USER_WINS);

        StartResult second = startBet(GUILD_A, P1, 10_000, USER_WINS);

        assertEquals(StartResult.Status.STARTED, first.status());
        assertEquals(StartResult.Status.ALREADY_ACTIVE, second.status());
        assertEquals(first.game().id(), second.game().id());
        assertEquals(40_000, balance(GUILD_A, P1));   // 한 번만 차감
        assertEquals(1, count("card_duel_games"));
    }

    @Test
    void 시작을_동시에_여러_번_눌러도_게임은_하나이고_한_번만_차감된다() throws Exception {
        fund(GUILD_A, P1, 50_000);

        List<StartResult> results = runConcurrently(8,
                () -> service.startGame(GUILD_A, "서버A", P1, 10_000));

        assertEquals(1, results.stream().filter(r -> r.status() == StartResult.Status.STARTED).count());
        assertEquals(40_000, balance(GUILD_A, P1));
        assertEquals(1, count("card_duel_games"));
        assertEquals(1, countWhere("wallet_transactions", "reason = 'CARD_DUEL_BET'"));
    }

    @Test
    void 결과를_확인하면_같은_사용자가_새_게임을_시작하고_다시_베팅할_수_있다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame first = startBet(GUILD_A, P1, 10_000, PLAYZONE_WINS).game();
        service.reveal(GUILD_A, P1.userId(), first.id());

        StartResult second = startBet(GUILD_A, P1, 10_000, USER_WINS);

        assertEquals(StartResult.Status.STARTED, second.status());
        assertEquals(30_000, balance(GUILD_A, P1));
    }

    @Test
    void 여러_사용자가_동시에_베팅하고_정산해도_잔액이_정확하다() throws Exception {
        int users = 12;
        List<RacePlayer> players = new ArrayList<>();
        for (int i = 0; i < users; i++) {
            RacePlayer player = new RacePlayer(2_000 + i, "user" + i, "닉네임" + i);
            players.add(player);
            fund(GUILD_A, player, 10_000);
        }
        nextDeal = USER_WINS;

        List<Long> gameIds = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(users);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<StartResult>> starts = new ArrayList<>();
            for (RacePlayer player : players) {
                starts.add(pool.submit(() -> {
                    start.await();
                    return service.startGame(GUILD_A, "서버A", player, 5_000);
                }));
            }
            start.countDown();
            for (Future<StartResult> future : starts) {
                StartResult result = future.get();
                assertEquals(StartResult.Status.STARTED, result.status());
                gameIds.add(result.game().id());
            }

            CountDownLatch revealStart = new CountDownLatch(1);
            List<Future<RevealResult>> reveals = new ArrayList<>();
            for (int i = 0; i < users; i++) {
                RacePlayer player = players.get(i);
                long gameId = gameIds.get(i);
                reveals.add(pool.submit(() -> {
                    revealStart.await();
                    return service.reveal(GUILD_A, player.userId(), gameId);
                }));
            }
            revealStart.countDown();
            for (Future<RevealResult> future : reveals) {
                assertEquals(RevealResult.Status.REVEALED, future.get().status());
            }
        } finally {
            pool.shutdownNow();
        }

        for (RacePlayer player : players) {
            assertEquals(15_000, balance(GUILD_A, player));   // 10,000 - 5,000 + 10,000
        }
    }

    // ===== 서버별 분리 =====

    @Test
    void 서버가_다르면_잔액과_베팅이_분리된다() throws Exception {
        fund(GUILD_A, P1, 10_000);

        StartResult inB = service.startGame(GUILD_B, "서버B", P1, 1_000);   // 서버 B에는 잔액이 없다
        StartResult inA = service.startGame(GUILD_A, "서버A", P1, 4_000);

        assertEquals(StartResult.Status.INSUFFICIENT_FUNDS, inB.status());
        assertEquals(StartResult.Status.STARTED, inA.status());
        assertEquals(6_000, balance(GUILD_A, P1));
        assertEquals(0, balance(GUILD_B, P1));
    }

    @Test
    void 서로_다른_서버에서_같은_사용자가_베팅하고_정산해도_섞이지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P1, 20_000);

        nextDeal = USER_WINS;
        CardDuelGame inA = service.startGame(GUILD_A, "서버A", P1, 5_000).game();
        nextDeal = PLAYZONE_WINS;
        CardDuelGame inB = service.startGame(GUILD_B, "서버B", P1, 8_000).game();
        service.reveal(GUILD_A, P1.userId(), inA.id());   // 서버A 승리
        service.reveal(GUILD_B, P1.userId(), inB.id());   // 서버B 패배

        assertEquals(15_000, balance(GUILD_A, P1));   // 10,000-5,000+10,000
        assertEquals(12_000, balance(GUILD_B, P1));   // 20,000-8,000
    }

    @Test
    void 한_사용자의_베팅은_다른_사용자의_잔액에_영향을_주지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);

        playBet(P1, 5_000, USER_WINS);

        assertEquals(10_000, balance(GUILD_A, P2));
        assertEquals(1, transactions(GUILD_A, P2).size());
    }

    // ===== 오류 상황: 롤백과 환불 =====

    @Test
    void 정산_중_지급이_실패하면_전체가_취소되어_진행_중으로_남고_다시_시도할_수_있다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        CardDuelService failing = newService(failingCredit(null));

        assertThrows(SQLException.class, () -> failing.reveal(GUILD_A, P1.userId(), dealt.id()));

        // 결과만 공개되고 지급은 안 나가는 일이 없어야 한다.
        assertEquals(CardDuelGame.Status.DEALT, game(dealt.id()).status());
        assertEquals(CardDuelGame.BetStatus.HELD, game(dealt.id()).betStatus());
        assertEquals(40_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_stats"));
        // 정상 상태에서 다시 누르면 한 번만 지급된다.
        assertEquals(RevealResult.Status.REVEALED, service.reveal(GUILD_A, P1.userId(), dealt.id()).status());
        assertEquals(60_000, balance(GUILD_A, P1));
    }

    @Test
    void 차감이_실패하면_게임_기록도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelService failing = newService(failingSpend());

        assertThrows(SQLException.class, () -> failing.startGame(GUILD_A, "서버A", P1, 10_000));

        // 게임 기록 생성과 차감은 한 트랜잭션이다. 게임만 남는 일이 없어야 한다.
        assertEquals(0, count("card_duel_games"));
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(StartResult.Status.STARTED, startBet(GUILD_A, P1, 10_000, USER_WINS).status());
    }

    @Test
    void 게임을_취소하면_베팅_금액이_전액_환불되고_전적에는_기록되지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        assertTrue(service.cancelAndRefund(dealt.id()));

        CardDuelGame cancelled = game(dealt.id());
        assertTrue(cancelled.voided());
        assertEquals(CardDuelGame.Status.REVEALED, cancelled.status());   // 새 게임을 막지 않는다
        assertEquals(CardDuelGame.BetStatus.REFUNDED, cancelled.betStatus());
        assertEquals(10_000, cancelled.betPayout());
        assertEquals(50_000, balance(GUILD_A, P1));
        assertEquals(0, count("card_duel_stats"));   // 취소된 게임은 전적에 없다
        assertEquals("EARN CARD_DUEL_BET_REFUND 10000 -> 50000", transactions(GUILD_A, P1).get(2));
        // 취소 뒤에는 새 게임을 시작할 수 있고, 취소된 게임의 결과를 공개할 수 없다.
        assertEquals(RevealResult.Status.ALREADY_REVEALED,
                service.reveal(GUILD_A, P1.userId(), dealt.id()).status());
        assertEquals(StartResult.Status.STARTED, startBet(GUILD_A, P1, 10_000, USER_WINS).status());
    }

    @Test
    void 취소와_환불은_두_번_실행되지_않고_이미_공개된_게임은_취소할_수_없다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame cancelled = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        assertTrue(service.cancelAndRefund(cancelled.id()));
        CardDuelGame revealed = startBet(GUILD_A, P1, 10_000, PLAYZONE_WINS).game();
        service.reveal(GUILD_A, P1.userId(), revealed.id());

        assertEquals(false, service.cancelAndRefund(cancelled.id()));   // 중복 환불 불가
        assertEquals(false, service.cancelAndRefund(revealed.id()));    // 공개된 게임은 취소 불가(손실 확정 유지)
        assertEquals(false, service.cancelAndRefund(999_999));

        assertEquals(40_000, balance(GUILD_A, P1));   // 50,000 → 환불 → 베팅 10,000 손실
    }

    @Test
    void 동시에_취소와_결과_확인이_겹쳐도_둘_중_하나만_적용된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<RevealResult> reveal = pool.submit(() -> {
                start.await();
                return service.reveal(GUILD_A, P1.userId(), dealt.id());
            });
            Future<Boolean> cancel = pool.submit(() -> {
                start.await();
                return service.cancelAndRefund(dealt.id());
            });
            start.countDown();

            boolean revealed = reveal.get().status() == RevealResult.Status.REVEALED;
            boolean cancelled = cancel.get();
            assertTrue(revealed ^ cancelled, "둘 중 정확히 하나만 적용되어야 합니다.");
            long finalBalance = balance(GUILD_A, P1);
            assertTrue(finalBalance == 60_000 || finalBalance == 50_000, "잔액: " + finalBalance);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 예전_무료_게임을_취소하면_진행_중_상태만_풀리고_재화는_그대로이다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        insertDealtDirectly(GUILD_A, P1.userId(), "'NONE'", 0);

        assertTrue(service.cancelAndRefund(1));

        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(1, count("wallet_transactions"));
        assertEquals(StartResult.Status.STARTED, startBet(GUILD_A, P1, 1_000, USER_WINS).status());
    }

    // ===== 3분 자동 공개, 봇 재시작 복구 =====

    @Test
    void 방치한_게임은_다음_시작_때_이미_정해진_결과대로_정산된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        startBet(GUILD_A, P1, 10_000, USER_WINS);
        CardDuelGame abandoned = service.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET).game();   // 진행 중이라 같은 게임

        // 3분이 지나기 전에는 새로 시작할 수 없고 정산도 되지 않는다.
        clock.advance(Duration.ofMinutes(2));
        assertEquals(StartResult.Status.ALREADY_ACTIVE,
                service.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET).status());
        assertEquals(CardDuelGame.BetStatus.HELD, game(abandoned.id()).betStatus());
        assertEquals(40_000, balance(GUILD_A, P1));

        clock.advance(Duration.ofMinutes(2));   // 총 4분: 방치로 본다
        StartResult fresh = service.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET);

        assertEquals(StartResult.Status.STARTED, fresh.status());
        assertEquals(CardDuelGame.Status.REVEALED, game(abandoned.id()).status());
        assertEquals(CardDuelGame.BetStatus.WON, game(abandoned.id()).betStatus());
        assertEquals(59_000, balance(GUILD_A, P1));   // 승리 지급(60,000원) 후 새 게임 베팅 1,000원 차감
        assertEquals(1, record(GUILD_A, P1).totalGames());
    }

    @Test
    void 질_것_같다고_방치해도_손실이_그대로_확정되어_이득이_없다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame abandoned = startBet(GUILD_A, P1, 10_000, PLAYZONE_WINS).game();
        clock.advance(Duration.ofMinutes(4));

        service.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET);

        assertEquals(CardDuelGame.BetStatus.LOST, game(abandoned.id()).betStatus());
        assertEquals(39_000, balance(GUILD_A, P1));   // 환불되지 않는다 (새 게임 베팅 1,000원 차감)
        assertEquals(1, record(GUILD_A, P1).losses());
    }

    @Test
    void 방치된_무승부_게임은_자동_공개되어_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame abandoned = startBet(GUILD_A, P1, 10_000, DRAW).game();
        clock.advance(Duration.ofMinutes(4));

        service.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET);

        assertEquals(CardDuelGame.BetStatus.REFUNDED, game(abandoned.id()).betStatus());
        assertEquals(49_000, balance(GUILD_A, P1));   // 전액 환불 후 새 게임 베팅 1,000원 차감
    }

    @Test
    void 봇을_재시작해도_진행_중인_게임은_유지되어_결과를_확인할_수_있다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame dealt = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        // 재시작 시뮬레이션: 같은 DB 파일을 새 객체들로 다시 열고 초기화도 다시 실행한다.
        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        CardDuelService restartedService = new CardDuelService(new CardDuelRepository(), new UserRepository(),
                restartedEconomy, restarted, clock, () -> CardDeck.stacked(USER_WINS));

        RevealResult reveal = restartedService.reveal(GUILD_A, P1.userId(), dealt.id());

        assertEquals(RevealResult.Status.REVEALED, reveal.status());
        assertEquals(dealt.userHand(), reveal.game().userHand());   // 저장된 카드 그대로
        assertEquals(60_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));
    }

    @Test
    void 봇_시작_복구는_결과가_공개되지_않은_모든_게임을_정산하고_다시_실행해도_변화가_없다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_B, P2, 5_000);
        CardDuelGame oldGame = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        clock.advance(Duration.ofMinutes(4));
        CardDuelGame recentGame = startBet(GUILD_B, P2, 5_000, PLAYZONE_WINS).game();   // 방금 시작한 게임
        clock.advance(Duration.ofSeconds(10));

        // 재시작 시뮬레이션
        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        CardDuelService restartedService = new CardDuelService(new CardDuelRepository(), new UserRepository(),
                restartedEconomy, restarted, clock, () -> CardDeck.stacked(USER_WINS));

        assertEquals(2, restartedService.recoverPendingGames());

        assertEquals(CardDuelGame.BetStatus.WON, game(oldGame.id()).betStatus());
        assertEquals(CardDuelGame.BetStatus.LOST, game(recentGame.id()).betStatus());
        assertEquals(20_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));
        assertEquals(0, restartedEconomy.getBalance(GUILD_B, P2.userId()));
        assertEquals(0, restartedService.recoverPendingGames());   // 다시 실행해도 아무 변화 없음
        assertEquals(20_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));
    }

    @Test
    void 오래된_게임만_정리하는_방식은_최근_게임을_건드리지_않는다() throws Exception {
        CardDuelGame old1 = startPaid(GUILD_A, P1).game();
        clock.advance(Duration.ofMinutes(4));
        CardDuelGame recent = startPaid(GUILD_A, P2).game();

        assertEquals(1, service.resolveStaleGames());

        assertEquals(CardDuelGame.Status.REVEALED, game(old1.id()).status());
        assertEquals(CardDuelGame.Status.DEALT, game(recent.id()).status());
        assertEquals(0, service.resolveStaleGames());
    }

    @Test
    void 정산이_기술적으로_불가능하면_취소하고_전액_환불한다_시작_때_정리() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame stuck = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        clock.advance(Duration.ofMinutes(4));
        // 승리 지급만 항상 실패하고 환불은 가능한 상황
        CardDuelService brokenWinPayout = newService(failingCredit(CardDuelService.WIN_REASON));

        StartResult fresh = brokenWinPayout.startGame(GUILD_A, "서버A", P1, CardDuelService.MIN_BET);

        assertEquals(StartResult.Status.STARTED, fresh.status());
        CardDuelGame recovered = game(stuck.id());
        assertTrue(recovered.voided());
        assertEquals(CardDuelGame.BetStatus.REFUNDED, recovered.betStatus());
        assertEquals(49_000, balance(GUILD_A, P1));   // 지급 오류 대신 전액 환불 후 새 게임 1,000원 차감
        assertEquals(0, count("card_duel_stats"));    // 취소된 게임은 전적에 없다
    }

    @Test
    void 정산이_기술적으로_불가능하면_취소하고_전액_환불한다_봇_시작_복구() throws Exception {
        fund(GUILD_A, P1, 50_000);
        CardDuelGame stuck = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        CardDuelService brokenWinPayout = newService(failingCredit(CardDuelService.WIN_REASON));

        assertEquals(1, brokenWinPayout.recoverPendingGames());

        assertTrue(game(stuck.id()).voided());
        assertEquals(CardDuelGame.BetStatus.REFUNDED, game(stuck.id()).betStatus());
        assertEquals(50_000, balance(GUILD_A, P1));
    }

    @Test
    void 복구_중_한_게임이_실패해도_나머지_게임은_계속_처리된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        CardDuelGame g1 = startBet(GUILD_A, P1, 10_000, USER_WINS).game();
        CardDuelGame g2 = startBet(GUILD_A, P2, 10_000, PLAYZONE_WINS).game();
        // 모든 지급(credit)이 실패하는 서비스: 승리 정산도, 환불도 못 한다. 패배는 지급이 없어 정산된다.
        CardDuelService allCreditsFail = newService(failingCredit(""));

        int recovered = allCreditsFail.recoverPendingGames();

        assertEquals(1, recovered);   // 패배 게임(g2)만 마무리된다
        assertEquals(CardDuelGame.Status.DEALT, game(g1.id()).status());   // 실패한 게임은 안전하게 남는다
        assertEquals(CardDuelGame.BetStatus.HELD, game(g1.id()).betStatus());
        assertEquals(CardDuelGame.BetStatus.LOST, game(g2.id()).betStatus());
        assertEquals(0, balance(GUILD_A, P1));   // 차감된 상태 그대로. 이후 정상 복구로 지급된다.
        assertEquals(1, service.recoverPendingGames());
        assertEquals(20_000, balance(GUILD_A, P1));
    }

    // ===== 전적 =====

    @Test
    void 승리_패배_무승부가_각각_정확히_기록된다() throws Exception {
        playMin(P1, USER_WINS);
        playMin(P1, USER_WINS);
        playMin(P1, PLAYZONE_WINS);
        playMin(P1, DRAW);

        CardDuelRecord record = record(GUILD_A, P1);

        assertEquals(4, record.totalGames());
        assertEquals(2, record.wins());
        assertEquals(1, record.losses());
        assertEquals(1, record.draws());
    }

    @Test
    void 예전_무료_게임과_베팅_게임이_같은_전적에_기록된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        insertDealtDirectly(GUILD_A, P1.userId(), "'NONE'", 0);   // 예전 무료 게임 (USER_WIN)
        service.recoverPendingGames();
        playBet(P1, 10_000, USER_WINS);
        playBet(P1, 10_000, PLAYZONE_WINS);

        assertEquals(new CardDuelRecord(3, 2, 1, 0, 0, 2), record(GUILD_A, P1));
    }

    @Test
    void 승률은_승수를_총_게임_수로_나눈_값이고_무승부도_총_게임에_포함된다() throws Exception {
        playMin(P1, USER_WINS);
        playMin(P1, USER_WINS);
        playMin(P1, USER_WINS);
        playMin(P1, DRAW);

        assertEquals(75.0, record(GUILD_A, P1).winRatePercent(), 0.001);
        assertEquals(0.0, CardDuelRecord.empty().winRatePercent());
    }

    @Test
    void 연승과_최대_연승이_정확하다() throws Exception {
        // 승 승 패 승 무 승 승 승 → 연승: 1 2 0 1 0 1 2 3
        List<List<Card>> sequence = List.of(USER_WINS, USER_WINS, PLAYZONE_WINS, USER_WINS, DRAW,
                USER_WINS, USER_WINS, USER_WINS);
        long[] expectedCurrent = {1, 2, 0, 1, 0, 1, 2, 3};
        long[] expectedMax = {1, 2, 2, 2, 2, 2, 2, 3};

        for (int i = 0; i < sequence.size(); i++) {
            playMin(P1, sequence.get(i));
            CardDuelRecord record = record(GUILD_A, P1);
            assertEquals(expectedCurrent[i], record.currentWinStreak(), "게임 " + (i + 1) + " 현재 연승");
            assertEquals(expectedMax[i], record.maxWinStreak(), "게임 " + (i + 1) + " 최대 연승");
        }
    }

    @Test
    void 서버와_사용자별로_전적이_분리된다() throws Exception {
        playMin(GUILD_A, P1, USER_WINS);
        playMin(GUILD_A, P1, USER_WINS);
        playMin(GUILD_B, P1, PLAYZONE_WINS);
        playMin(GUILD_A, P2, DRAW);

        assertEquals(new CardDuelRecord(2, 2, 0, 0, 2, 2), record(GUILD_A, P1));
        assertEquals(new CardDuelRecord(1, 0, 1, 0, 0, 0), record(GUILD_B, P1));
        assertEquals(new CardDuelRecord(1, 0, 0, 1, 0, 0), record(GUILD_A, P2));
    }

    @Test
    void 전적이_없으면_모두_0이고_조회만으로_기록이_만들어지지_않는다() throws Exception {
        assertEquals(CardDuelRecord.empty(), record(GUILD_A, P1));
        assertEquals(0, count("card_duel_stats"));
    }

    @Test
    void 봇을_재시작해도_전적과_잔액이_유지된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        playBet(P1, 10_000, USER_WINS);
        playBet(P1, 10_000, PLAYZONE_WINS);

        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        CardDuelService restartedService = new CardDuelService(new CardDuelRepository(),
                new UserRepository(), restartedEconomy, restarted);

        assertEquals(new CardDuelRecord(2, 1, 1, 0, 0, 1), restartedService.getRecord(GUILD_A, P1.userId()));
        assertEquals(50_000, restartedEconomy.getBalance(GUILD_A, P1.userId()));   // -10,000 +20,000 -10,000
    }

    // ===== 기존 기능과의 분리, DB 제약 =====

    @Test
    void 카드_대결은_경마_출석_쿨다운_기록을_만들거나_바꾸지_않는다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        playBet(P1, 10_000, USER_WINS);
        playBet(P1, 10_000, PLAYZONE_WINS);

        assertEquals(0, count("horse_race_stats"));
        assertEquals(0, count("horse_race_bets"));
        assertEquals(0, count("horse_race_records"));
        assertEquals(0, count("attendance_records"));
        assertEquals(0, count("user_cooldowns"));
        assertEquals(0, countWhere("wallet_transactions", "reason NOT IN ('TEST_FUNDS', 'CARD_DUEL_BET', 'CARD_DUEL_BET_WIN')"));
    }

    @Test
    void DB도_한_사용자의_진행_중_게임_두_개를_허용하지_않는다() throws Exception {
        CardDuelGame dealt = startPaid(GUILD_A, P1).game();

        assertThrows(SQLException.class, () -> insertDealtDirectly(GUILD_A, P1.userId(), "'NONE'", 0));

        service.reveal(GUILD_A, P1.userId(), dealt.id());
        insertDealtDirectly(GUILD_A, P1.userId(), "'NONE'", 0);   // 공개된 뒤에는 새 진행 중 게임이 가능
        assertEquals(2, count("card_duel_games"));
    }

    @Test
    void DB는_잘못된_베팅_값을_저장하지_않는다() throws Exception {
        // 진행 중인 게임이 없고 users 행도 있는 상태에서 넣어야 CHECK 제약만 검증된다.
        CardDuelGame dealt = startPaid(GUILD_A, P1).game();
        service.reveal(GUILD_A, P1.userId(), dealt.id());

        assertThrows(SQLException.class, () -> insertDealtDirectly(GUILD_A, P1.userId(), "'INVALID'", 0));
        assertThrows(SQLException.class, () -> insertDealtDirectly(GUILD_A, P1.userId(), "'HELD'", -5));
        insertDealtDirectly(GUILD_A, P1.userId(), "'HELD'", 5_000);   // 올바른 값은 저장된다
        assertEquals(2, count("card_duel_games"));
    }

    @Test
    void DB는_전적_횟수가_어긋나는_값을_저장하지_않는다() throws Exception {
        playMin(P1, USER_WINS);

        assertThrows(SQLException.class, () -> {
            try (Connection connection = databaseManager.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE card_duel_stats SET wins = wins + 5");
            }
        });
        assertEquals(1, record(GUILD_A, P1).wins());
    }

    @Test
    void 저장된_카드_코드는_모두_올바른_카드로_복원된다() throws Exception {
        CardDuelService randomService = new CardDuelService(gameRepository, new UserRepository(),
                economy, databaseManager, clock, randomDecks(new Random(3)));
        for (int i = 0; i < 100; i++) {
            RacePlayer player = new RacePlayer(5_000 + i, "u" + i, "n" + i);
            fund(GUILD_A, player, CardDuelService.MIN_BET);
            CardDuelGame started = randomService.startGame(GUILD_A, "서버A", player, CardDuelService.MIN_BET).game();

            CardDuelGame loaded = game(started.id());   // DB에서 다시 읽은 카드

            assertEquals(started.userHand(), loaded.userHand());
            assertEquals(started.playzoneHand(), loaded.playzoneHand());
        }
    }

    @Test
    void 초기화를_다시_실행해도_게임과_베팅과_전적과_잔액이_유지된다() throws Exception {
        fund(GUILD_A, P1, 50_000);
        playBet(P1, 10_000, USER_WINS);
        CardDuelGame active = startBet(GUILD_A, P1, 10_000, USER_WINS).game();

        new DatabaseInitializer(databaseManager).initialize();

        CardDuelGame loaded = game(active.id());
        assertEquals(CardDuelGame.Status.DEALT, loaded.status());
        assertEquals(CardDuelGame.BetStatus.HELD, loaded.betStatus());
        assertEquals(10_000, loaded.betAmount());
        assertEquals(1, record(GUILD_A, P1).totalGames());
        assertEquals(50_000, balance(GUILD_A, P1));   // 50,000 -10,000 +20,000 -10,000
    }

    // ===== 도우미 =====

    private CardDuelService newService(EconomyService economyService) {
        return new CardDuelService(gameRepository, new UserRepository(), economyService, databaseManager,
                clock, () -> {
                    deckRequests.incrementAndGet();
                    return CardDeck.stacked(nextDeal);
                });
    }

    private static Supplier<CardDeck> randomDecks(Random random) {
        return () -> CardDeck.shuffled(random);
    }

    /** 지급(credit)이 실패하는 경제 서비스. onlyReason이 null이면 모든 지급이, 비어 있지 않으면 그 사유의 지급만 실패한다. */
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

    /** 차감(spend)이 항상 실패하는 경제 서비스 */
    private EconomyService failingSpend() {
        return new EconomyService(new WalletRepository(databaseManager), databaseManager) {
            @Override
            public OptionalLong spend(Connection connection, long guildId, long userId,
                                      long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 차감 실패");
            }
        };
    }

    private StartResult startBet(long guildId, RacePlayer player, long amount, List<Card> deal) throws SQLException {
        nextDeal = deal;
        return service.startGame(guildId, "서버" + guildId, player, amount);
    }

    private RevealResult playBet(RacePlayer player, long amount, List<Card> deal) throws SQLException {
        CardDuelGame dealt = startBet(GUILD_A, player, amount, deal).game();
        return service.reveal(GUILD_A, player.userId(), dealt.id());
    }

    /** 최소 금액을 충전하고 최소 금액으로 한 판을 끝까지 진행한다. (전적 검증용) */
    private RevealResult playMin(RacePlayer player, List<Card> deal) throws SQLException {
        return playMin(GUILD_A, player, deal);
    }

    private RevealResult playMin(long guildId, RacePlayer player, List<Card> deal) throws SQLException {
        nextDeal = deal;
        fund(guildId, player, CardDuelService.MIN_BET);
        CardDuelGame dealt = service.startGame(guildId, "서버" + guildId, player, CardDuelService.MIN_BET).game();
        return service.reveal(guildId, player.userId(), dealt.id());
    }

    /** 최소 금액을 충전하고 최소 금액으로 게임을 시작한다. */
    private StartResult startPaid(long guildId, RacePlayer player) throws SQLException {
        fund(guildId, player, CardDuelService.MIN_BET);
        return service.startGame(guildId, "서버" + guildId, player, CardDuelService.MIN_BET);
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

    private CardDuelGame game(long gameId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return gameRepository.findById(connection, gameId).orElseThrow();
        }
    }

    private CardDuelRecord record(long guildId, RacePlayer player) throws SQLException {
        return service.getRecord(guildId, player.userId());
    }

    private List<String> transactions(long guildId, RacePlayer player) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT transaction_type, reason, amount, balance_after FROM wallet_transactions "
                             + "WHERE guild_id = ? AND user_id = ? ORDER BY id")) {
            ps.setLong(1, guildId);
            ps.setLong(2, player.userId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getString(1) + " " + rs.getString(2) + " "
                            + rs.getLong(3) + " -> " + rs.getLong(4));
                }
            }
        }
        return rows;
    }

    /** 서비스를 거치지 않고 진행 중(DEALT) 게임을 직접 넣는다. betStatusSql은 SQL 리터럴(예: 'NONE')이다. */
    private void insertDealtDirectly(long guildId, long userId, String betStatusSql, long betAmount)
            throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "INSERT INTO card_duel_games (guild_id, user_id, user_card1, user_card2, "
                             + "playzone_card1, playzone_card2, outcome, status, dealt_at, bet_amount, bet_status) "
                             + "VALUES (?, ?, 'KS', 'QH', '2C', '3D', 'USER_WIN', 'DEALT', 0, ?, " + betStatusSql + ")")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, betAmount);
            ps.executeUpdate();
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
