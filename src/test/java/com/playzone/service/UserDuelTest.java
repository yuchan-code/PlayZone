package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.BetSettlement;
import com.playzone.model.Card;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardPvpGame;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;
import com.playzone.model.DuelBetPlacement;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceMatch;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.repository.CardPvpRepository;
import com.playzone.repository.HorseRaceBetRepository;
import com.playzone.repository.HorseRaceRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import com.playzone.service.DuelInviteRegistry.AnswerStatus;
import com.playzone.service.DuelInviteRegistry.CreateStatus;
import com.playzone.service.DuelInviteRegistry.Game;
import com.playzone.service.DuelInviteRegistry.Invite;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 유저 대 유저 1대1 대결(초대, 경마 대결, 카드 대결)을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다.
 */
class UserDuelTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final RacePlayer P1 = new RacePlayer(1L, "player1", "플레이어1");
    private static final RacePlayer P2 = new RacePlayer(2L, "player2", "플레이어2");
    private static final RacePlayer P3 = new RacePlayer(3L, "player3", "플레이어3");

    private static final Card K_SPADE = new Card(CardRank.KING, CardSuit.SPADE);
    private static final Card K_HEART = new Card(CardRank.KING, CardSuit.HEART);
    private static final Card Q_HEART = new Card(CardRank.QUEEN, CardSuit.HEART);
    private static final Card TWO_CLUB = new Card(CardRank.TWO, CardSuit.CLUB);
    private static final Card THREE_DIAMOND = new Card(CardRank.THREE, CardSuit.DIAMOND);
    private static final Card FIVE_HEART = new Card(CardRank.FIVE, CardSuit.HEART);
    private static final Card FIVE_SPADE = new Card(CardRank.FIVE, CardSuit.SPADE);

    /** 뽑는 순서: 도전자 첫 카드, 상대 첫 카드, 도전자 둘째, 상대 둘째 */
    private static final List<Card> CHALLENGER_WINS = List.of(K_SPADE, TWO_CLUB, Q_HEART, THREE_DIAMOND);
    private static final List<Card> OPPONENT_WINS = List.of(TWO_CLUB, K_SPADE, THREE_DIAMOND, Q_HEART);
    private static final List<Card> DRAW = List.of(K_SPADE, K_HEART, FIVE_HEART, FIVE_SPADE);

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economy;
    private MutableClock clock;
    private DuelInviteRegistry registry;
    private HorseBettingService betting;
    private HorseRaceRepository raceRepository;
    private CardPvpService cards;
    private volatile List<Card> nextDeal = CHALLENGER_WINS;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        clock = new MutableClock(Instant.parse("2026-11-30T03:00:00Z"));
        registry = new DuelInviteRegistry(clock);
        betting = new HorseBettingService(new HorseRaceBetRepository(), economy, new UserRepository(),
                databaseManager, clock);
        raceRepository = new HorseRaceRepository(databaseManager);
        cards = newCardService(economy);
    }

    // ===== 초대 =====

    @Test
    void 자기_자신은_초대할_수_없다() {
        assertEquals(CreateStatus.SELF, registry.create(Game.HORSE_RACE, GUILD_A, 1, 1, 1_000).status());
        assertFalse(registry.isBusy(GUILD_A, 1));
    }

    @Test
    void 초대받은_사용자만_수락하거나_거절할_수_있다() {
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();

        assertEquals(AnswerStatus.NOT_OPPONENT, registry.accept(invite.id(), 1).status());   // 초대한 사람
        assertEquals(AnswerStatus.NOT_OPPONENT, registry.accept(invite.id(), 3).status());   // 다른 사람
        assertEquals(AnswerStatus.NOT_OPPONENT, registry.decline(invite.id(), 3).status());
        assertEquals(AnswerStatus.DONE, registry.accept(invite.id(), 2).status());
    }

    @Test
    void 거절하면_두_사람_모두_다시_초대할_수_있고_재화는_움직이지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();

        assertEquals(AnswerStatus.DONE, registry.decline(invite.id(), 2).status());

        assertFalse(registry.isBusy(GUILD_A, 1));
        assertFalse(registry.isBusy(GUILD_A, 2));
        assertEquals(AnswerStatus.NOT_PENDING, registry.accept(invite.id(), 2).status());   // 거절 뒤 수락 불가
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(5_000, balance(GUILD_A, P2));
    }

    @Test
    void 초대는_60초가_지나면_만료되고_수락할_수_없다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        Invite invite = registry.create(Game.CARD_DUEL, GUILD_A, 1, 2, 1_000).invite();

        clock.advance(Duration.ofSeconds(61));

        assertEquals(AnswerStatus.EXPIRED, registry.accept(invite.id(), 2).status());
        assertTrue(registry.expire(invite.id()).isEmpty());   // 이미 만료 처리됨
        assertFalse(registry.isBusy(GUILD_A, 1));
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(5_000, balance(GUILD_A, P2));
    }

    @Test
    void 만료_예약이_실행되면_응답_없는_초대는_만료된다() {
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();

        assertTrue(registry.expire(invite.id()).isPresent());
        assertTrue(registry.expire(invite.id()).isEmpty());
        assertEquals(AnswerStatus.NOT_PENDING, registry.accept(invite.id(), 2).status());
    }

    @Test
    void 초대_중이거나_대결_중인_사용자는_다른_초대를_하거나_받을_수_없다() {
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();

        assertEquals(CreateStatus.CHALLENGER_BUSY, registry.create(Game.CARD_DUEL, GUILD_A, 1, 3, 1_000).status());
        assertEquals(CreateStatus.CHALLENGER_BUSY, registry.create(Game.CARD_DUEL, GUILD_A, 2, 3, 1_000).status());
        assertEquals(CreateStatus.OPPONENT_BUSY, registry.create(Game.CARD_DUEL, GUILD_A, 3, 1, 1_000).status());
        assertEquals(CreateStatus.OPPONENT_BUSY, registry.create(Game.CARD_DUEL, GUILD_A, 3, 2, 1_000).status());

        registry.accept(invite.id(), 2);   // 대결 중
        assertEquals(CreateStatus.OPPONENT_BUSY, registry.create(Game.CARD_DUEL, GUILD_A, 3, 2, 1_000).status());

        registry.finish(invite);           // 대결 끝
        assertEquals(CreateStatus.CREATED, registry.create(Game.CARD_DUEL, GUILD_A, 3, 2, 1_000).status());
    }

    @Test
    void 서로_다른_서버의_같은_사용자_쌍은_독립적으로_초대할_수_있다() {
        assertEquals(CreateStatus.CREATED, registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).status());
        assertEquals(CreateStatus.CREATED, registry.create(Game.HORSE_RACE, GUILD_B, 1, 2, 1_000).status());
    }

    @Test
    void 수락_버튼을_동시에_8번_눌러도_한_번만_수락된다() throws Exception {
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();

        List<AnswerStatus> results = runConcurrently(8, () -> registry.accept(invite.id(), 2).status());

        assertEquals(1, results.stream().filter(s -> s == AnswerStatus.DONE).count());
        assertEquals(7, results.stream().filter(s -> s == AnswerStatus.NOT_PENDING).count());
    }

    @Test
    void 대결_중_표시는_정리되지_않아도_일정_시간_뒤_자동으로_풀린다() {
        Invite invite = registry.create(Game.HORSE_RACE, GUILD_A, 1, 2, 1_000).invite();
        registry.accept(invite.id(), 2);

        clock.advance(DuelInviteRegistry.DUEL_LOCK_TIMEOUT.plusSeconds(1));

        assertFalse(registry.isBusy(GUILD_A, 1));
        assertFalse(registry.isBusy(GUILD_A, 2));
    }

    // ===== 경마 말 선택 =====

    @Test
    void 서로_다른_말만_고를_수_있고_본인_선택만_가능하다() {
        HorseDuelSelection selection = new HorseDuelSelection(1, 2);

        assertEquals(HorseDuelSelection.PickStatus.NOT_PARTICIPANT, selection.pick(3, Horse.WHITE));
        assertEquals(HorseDuelSelection.PickStatus.PICKED, selection.pick(1, Horse.WHITE));
        assertEquals(HorseDuelSelection.PickStatus.ALREADY_PICKED, selection.pick(1, Horse.BLACK));
        assertEquals(HorseDuelSelection.PickStatus.HORSE_TAKEN, selection.pick(2, Horse.WHITE));
        assertEquals(HorseDuelSelection.PickStatus.BOTH_PICKED, selection.pick(2, Horse.BLACK));
        assertEquals(Horse.WHITE, selection.horseOf(1).orElseThrow());
        assertEquals(Horse.BLACK, selection.horseOf(2).orElseThrow());
        assertFalse(selection.close());   // 둘 다 고른 뒤에는 시간 초과로 취소되지 않는다
    }

    @Test
    void 두_사람이_동시에_같은_말을_눌러도_한_명만_선택된다() throws Exception {
        for (int round = 0; round < 200; round++) {
            HorseDuelSelection selection = new HorseDuelSelection(1, 2);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<HorseDuelSelection.PickStatus> a = pool.submit(() -> {
                go.await();
                return selection.pick(1, Horse.WHITE);
            });
            Future<HorseDuelSelection.PickStatus> b = pool.submit(() -> {
                go.await();
                return selection.pick(2, Horse.WHITE);
            });
            go.countDown();
            List<HorseDuelSelection.PickStatus> results = List.of(a.get(), b.get());
            pool.shutdownNow();

            assertEquals(1, results.stream().filter(s -> s == HorseDuelSelection.PickStatus.PICKED).count());
            assertEquals(1, results.stream().filter(s -> s == HorseDuelSelection.PickStatus.HORSE_TAKEN).count());
        }
    }

    @Test
    void 선택_시간이_지나면_닫히고_더_이상_고를_수_없다() {
        HorseDuelSelection selection = new HorseDuelSelection(1, 2);
        selection.pick(1, Horse.BLACK);

        assertTrue(selection.close());
        assertFalse(selection.close());
        assertEquals(HorseDuelSelection.PickStatus.CLOSED, selection.pick(2, Horse.WHITE));
    }

    // ===== 경마 유저 대결 (베팅, 경주, 정산, 전적) =====

    @Test
    void 경마_대결은_양쪽을_동시에_차감하고_승자가_두_금액을_받으며_총량이_보존된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        DuelBetPlacement placement = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 4_000);
        assertTrue(placement.placed());
        assertEquals(6_000, balance(GUILD_A, P1));
        assertEquals(6_000, balance(GUILD_A, P2));

        HorseRaceService raceService = new HorseRaceService(raceRepository, () -> new Random(9));
        RaceMatch match = raceService.createMatch(Horse.BLACK);   // P1 = 흑마, P2 = 백마
        boolean p1Won = match.userWon();
        List<BetSettlement> settled = betting.settleDuel(placement.firstBetId(), placement.secondBetId(), p1Won)
                .orElseThrow();
        RacePlayer winner = p1Won ? P1 : P2;
        RacePlayer loser = p1Won ? P2 : P1;
        raceRepository.recordDuelResult(GUILD_A, "서버A", winner, loser);

        assertEquals(14_000, balance(GUILD_A, winner));
        assertEquals(6_000, balance(GUILD_A, loser));
        assertEquals(20_000, balance(GUILD_A, P1) + balance(GUILD_A, P2));   // 총량 보존
        assertEquals(8_000, (p1Won ? settled.get(0) : settled.get(1)).payout());
        assertEquals(new HorseRaceRecord(1, 1, 0), raceRepository.findRecords(GUILD_A, winner.userId()).get(RaceType.VS_USER));
        assertEquals(new HorseRaceRecord(1, 0, 1), raceRepository.findRecords(GUILD_A, loser.userId()).get(RaceType.VS_USER));
        // PlayZone 대결 전적은 바뀌지 않는다.
        assertEquals(HorseRaceRecord.empty(), raceRepository.findRecords(GUILD_A, P1.userId()).get(RaceType.VS_PLAYZONE));
        assertTrue(betting.settleDuel(placement.firstBetId(), placement.secondBetId(), p1Won).isEmpty());   // 중복 정산 불가
        assertTrue(betting.refundDuel(placement.firstBetId(), placement.secondBetId()).isEmpty());          // 정산 후 환불 불가
        assertEquals(20_000, balance(GUILD_A, P1) + balance(GUILD_A, P2));
    }

    @Test
    void 경마_대결_정산과_전적은_한_트랜잭션이고_한_번만_처리된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        DuelBetPlacement placement = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 4_000);

        HorseBettingService.DuelOutcome outcome = betting.settleDuelAndRecord(placement.firstBetId(),
                placement.secondBetId(), false,
                connection -> raceRepository.recordDuelResult(connection, GUILD_A, "서버A", P2, P1)).orElseThrow();

        assertEquals(6_000, outcome.settlements().get(0).balanceAfter());
        assertEquals(14_000, outcome.settlements().get(1).balanceAfter());
        assertEquals(new HorseRaceRecord(1, 1, 0), outcome.records().get(0));   // 승자(P2) 전적
        assertTrue(betting.settleDuelAndRecord(placement.firstBetId(), placement.secondBetId(), true,
                connection -> List.of()).isEmpty());   // 두 번째 호출은 아무 것도 하지 않는다
        assertEquals(1, raceRepository.findRecords(GUILD_A, P2.userId()).get(RaceType.VS_USER).totalRaces());
        assertEquals(20_000, balance(GUILD_A, P1) + balance(GUILD_A, P2));
    }

    @Test
    void 경마_대결_전적_기록이_실패하면_정산도_취소되어_양쪽_베팅이_진행_중으로_남는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        DuelBetPlacement placement = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 4_000);

        assertThrows(SQLException.class, () -> betting.settleDuelAndRecord(placement.firstBetId(),
                placement.secondBetId(), true, connection -> {
                    throw new SQLException("테스트용 전적 기록 실패");
                }));

        assertEquals(6_000, balance(GUILD_A, P1));   // 지급되지 않았다
        assertEquals(6_000, balance(GUILD_A, P2));
        assertEquals(0, count("horse_race_stats"));
        assertEquals(2, countWhere("horse_race_bets", "status = 'HELD'"));
        assertEquals(2, betting.refundOrphanedBets());   // 다음 봇 시작 때 양쪽 모두 환불된다
        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(10_000, balance(GUILD_A, P2));
    }

    @Test
    void 경마_대결_한쪽_잔액이_부족하면_양쪽_모두_차감되지_않는다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 3_000);

        DuelBetPlacement placement = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 4_000);

        assertEquals(DuelBetPlacement.Status.SECOND_INSUFFICIENT_FUNDS, placement.status());
        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(3_000, balance(GUILD_A, P2));
        assertEquals(0, count("horse_race_bets"));
    }

    @Test
    void 경마_대결_선택_시간_초과나_시작_실패는_양쪽_모두_환불되고_한_번만_환불된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        DuelBetPlacement placement = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);
        HorseDuelSelection selection = new HorseDuelSelection(P1.userId(), P2.userId());
        selection.pick(P1.userId(), Horse.WHITE);

        assertTrue(selection.close());   // 시간 초과
        assertTrue(betting.refundDuel(placement.firstBetId(), placement.secondBetId()).isPresent());
        assertTrue(betting.refundDuel(placement.firstBetId(), placement.secondBetId()).isEmpty());

        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(10_000, balance(GUILD_A, P2));
        assertEquals(2, countWhere("wallet_transactions", "reason = 'DUEL_REFUND'"));
    }

    @Test
    void 경마_대결은_봇_재시작_시_남은_베팅이_양쪽_모두_환불된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 5_000);

        assertEquals(2, betting.refundOrphanedBets());

        assertEquals(10_000, balance(GUILD_A, P1));
        assertEquals(10_000, balance(GUILD_A, P2));
    }

    @Test
    void 경마_대결_거래_사유는_DUEL_코드이고_서버별로_독립이다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        fund(GUILD_B, P1, 10_000);
        fund(GUILD_B, P2, 10_000);
        DuelBetPlacement a = betting.placeDuelBets(GUILD_A, "서버A", P1, P2, 2_000);
        DuelBetPlacement b = betting.placeDuelBets(GUILD_B, "서버B", P1, P2, 3_000);   // 다른 서버는 동시에 가능
        assertTrue(a.placed() && b.placed());

        betting.settleDuel(a.firstBetId(), a.secondBetId(), true);

        assertEquals(12_000, balance(GUILD_A, P1));
        assertEquals(7_000, balance(GUILD_B, P1));   // B 서버는 아직 진행 중
        assertEquals(0, countWhere("wallet_transactions",
                "reason NOT IN ('TEST_FUNDS', 'DUEL_BET', 'DUEL_WIN')"));
    }

    // ===== 카드 유저 대결 =====

    @Test
    void 카드_대결은_한_덱에서_서로_다른_4장을_받고_결과가_시작_시점에_확정된다() throws Exception {
        CardPvpService random = new CardPvpService(new CardPvpRepository(), new UserRepository(), economy,
                databaseManager, clock, () -> CardDeck.shuffled(new Random(4)));
        for (int i = 0; i < 100; i++) {
            RacePlayer a = new RacePlayer(1_000 + i, "a" + i, "a" + i);
            RacePlayer b = new RacePlayer(2_000 + i, "b" + i, "b" + i);
            fund(GUILD_A, a, 1_000);
            fund(GUILD_A, b, 1_000);
            CardPvpGame game = random.start(GUILD_A, "서버A", a, b, 1_000).game();
            Set<Card> four = new HashSet<>(List.of(game.challengerHand().first(), game.challengerHand().second(),
                    game.opponentHand().first(), game.opponentHand().second()));
            assertEquals(4, four.size());
            assertEquals(CardPvpGame.Outcome.decide(game.challengerHand().score(), game.opponentHand().score()),
                    game.outcome());
            assertEquals(CardPvpGame.Status.DEALT, game.status());
        }
    }

    @Test
    void 카드_대결_승자는_두_금액을_받고_전적이_양쪽에_기록된다() throws Exception {
        fund(GUILD_A, P1, 10_000);
        fund(GUILD_A, P2, 10_000);
        nextDeal = OPPONENT_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 3_000).game();
        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(7_000, balance(GUILD_A, P2));

        CardPvpService.RevealResult result = cards.reveal(GUILD_A, P2.userId(), game.id());   // 상대가 눌러도 된다

        assertEquals(CardPvpService.RevealResult.Status.REVEALED, result.status());
        assertEquals(7_000, result.challengerBalance());
        assertEquals(13_000, result.opponentBalance());
        assertEquals(20_000, balance(GUILD_A, P1) + balance(GUILD_A, P2));
        assertEquals(new CardDuelRecord(1, 0, 1, 0, 0, 0), cards.getRecord(GUILD_A, P1.userId()));
        assertEquals(new CardDuelRecord(1, 1, 0, 0, 0, 0), cards.getRecord(GUILD_A, P2.userId()));
        assertEquals(0, count("card_duel_stats"));   // PlayZone 카드 대결 전적은 바뀌지 않는다
        assertEquals(CardPvpService.RevealResult.Status.ALREADY_DONE,
                cards.reveal(GUILD_A, P1.userId(), game.id()).status());
        assertEquals(1, countWhere("wallet_transactions", "reason = 'CARD_PVP_WIN'"));
    }

    @Test
    void 카드_대결_무승부는_양쪽_모두_전액_환불된다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = DRAW;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 5_000).game();

        cards.reveal(GUILD_A, P1.userId(), game.id());

        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(5_000, balance(GUILD_A, P2));
        assertEquals(2, countWhere("wallet_transactions", "reason = 'CARD_PVP_REFUND'"));
        assertEquals(new CardDuelRecord(1, 0, 0, 1, 0, 0), cards.getRecord(GUILD_A, P1.userId()));
    }

    @Test
    void 카드_대결_한쪽_잔액이_부족하면_게임도_차감도_남지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 999);

        CardPvpService.StartResult result = cards.start(GUILD_A, "서버A", P1, P2, 1_000);

        assertEquals(CardPvpService.StartResult.Status.OPPONENT_INSUFFICIENT_FUNDS, result.status());
        assertNull(result.game());
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(999, balance(GUILD_A, P2));
        assertEquals(0, count("card_pvp_games"));
        assertEquals(0, count("card_pvp_active_players"));
    }

    @Test
    void 카드_대결은_참가자만_공개할_수_있다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 1_000).game();

        CardPvpService.RevealResult other = cards.reveal(GUILD_A, P3.userId(), game.id());

        assertEquals(CardPvpService.RevealResult.Status.NOT_PARTICIPANT, other.status());
        assertNull(other.game());   // 숨겨진 카드를 돌려주지 않는다
        assertEquals(CardPvpService.RevealResult.Status.NOT_FOUND, cards.reveal(GUILD_B, P1.userId(), game.id()).status());
        assertTrue(cards.find(game.id()).orElseThrow().dealt());
    }

    @Test
    void 카드_대결_진행_중에는_같은_사용자가_다른_유저_대결을_시작할_수_없다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        fund(GUILD_A, P3, 5_000);
        cards.start(GUILD_A, "서버A", P1, P2, 1_000);

        assertEquals(CardPvpService.StartResult.Status.OPPONENT_BUSY,
                cards.start(GUILD_A, "서버A", P3, P2, 1_000).status());
        assertEquals(CardPvpService.StartResult.Status.CHALLENGER_BUSY,
                cards.start(GUILD_A, "서버A", P1, P3, 1_000).status());
        assertEquals(4_000, balance(GUILD_A, P2));   // 두 번 차감되지 않는다
        assertEquals(5_000, balance(GUILD_A, P3));
    }

    @Test
    void 카드_대결_공개를_동시에_8번_눌러도_정산은_한_번이다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = CHALLENGER_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 2_000).game();

        List<CardPvpService.RevealResult.Status> results = runConcurrently(8,
                () -> cards.reveal(GUILD_A, (Thread.currentThread().threadId() % 2 == 0 ? P1 : P2).userId(),
                        game.id()).status());

        assertEquals(1, results.stream().filter(s -> s == CardPvpService.RevealResult.Status.REVEALED).count());
        assertEquals(7_000, balance(GUILD_A, P1));
        assertEquals(3_000, balance(GUILD_A, P2));
    }

    @Test
    void 카드_대결_3분이_지나면_자동_공개되어_정해진_결과대로_정산된다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = OPPONENT_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 2_000).game();

        clock.advance(Duration.ofMinutes(2));
        assertTrue(cards.revealIfStale(game.id()).isEmpty());
        clock.advance(Duration.ofMinutes(2));
        assertTrue(cards.revealIfStale(game.id()).isPresent());

        assertEquals(3_000, balance(GUILD_A, P1));
        assertEquals(7_000, balance(GUILD_A, P2));
        assertTrue(cards.revealIfStale(game.id()).isEmpty());
    }

    @Test
    void 카드_대결_봇_재시작_복구는_공개되지_않은_게임을_정산하고_다시_실행해도_변화가_없다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = CHALLENGER_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 2_000).game();

        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        EconomyService restartedEconomy = new EconomyService(new WalletRepository(restarted), restarted);
        CardPvpService restartedService = new CardPvpService(new CardPvpRepository(), new UserRepository(),
                restartedEconomy, restarted, clock, () -> CardDeck.stacked(OPPONENT_WINS));

        assertEquals(1, restartedService.recoverPendingGames());
        assertEquals(0, restartedService.recoverPendingGames());

        assertEquals(CardPvpGame.Status.REVEALED, cards.find(game.id()).orElseThrow().status());
        assertEquals(7_000, balance(GUILD_A, P1));   // 저장된 결과(도전자 승) 그대로
        assertEquals(3_000, balance(GUILD_A, P2));
        assertEquals(0, count("card_pvp_active_players"));
    }

    @Test
    void 카드_대결_정산이_불가능하면_취소하고_양쪽_모두_환불하며_전적에서_제외된다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = CHALLENGER_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 2_000).game();
        CardPvpService brokenWin = newCardService(failingCredit(CardPvpService.WIN_REASON));

        assertEquals(1, brokenWin.recoverPendingGames());

        assertEquals(CardPvpGame.Status.VOIDED, cards.find(game.id()).orElseThrow().status());
        assertEquals(5_000, balance(GUILD_A, P1));
        assertEquals(5_000, balance(GUILD_A, P2));
        assertEquals(0, count("card_pvp_stats"));
        assertFalse(cards.cancelAndRefund(game.id()));   // 중복 환불 불가
        assertEquals(0, count("card_pvp_active_players"));
    }

    @Test
    void 카드_대결_정산_중_오류가_나면_전체가_취소되어_다시_공개할_수_있다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        nextDeal = CHALLENGER_WINS;
        CardPvpGame game = cards.start(GUILD_A, "서버A", P1, P2, 2_000).game();
        CardPvpService brokenWin = newCardService(failingCredit(CardPvpService.WIN_REASON));

        assertThrows(SQLException.class, () -> brokenWin.reveal(GUILD_A, P1.userId(), game.id()));

        assertTrue(cards.find(game.id()).orElseThrow().dealt());
        assertEquals(0, count("card_pvp_stats"));
        assertEquals(CardPvpService.RevealResult.Status.REVEALED, cards.reveal(GUILD_A, P1.userId(), game.id()).status());
        assertEquals(7_000, balance(GUILD_A, P1));
    }

    @Test
    void 카드_대결은_서버별로_독립이고_다른_카드_기록을_바꾸지_않는다() throws Exception {
        fund(GUILD_A, P1, 5_000);
        fund(GUILD_A, P2, 5_000);
        fund(GUILD_B, P1, 5_000);
        fund(GUILD_B, P2, 5_000);
        assertEquals(CardPvpService.StartResult.Status.STARTED, cards.start(GUILD_A, "서버A", P1, P2, 1_000).status());
        assertEquals(CardPvpService.StartResult.Status.STARTED, cards.start(GUILD_B, "서버B", P1, P2, 1_000).status());

        assertEquals(4_000, balance(GUILD_A, P1));
        assertEquals(4_000, balance(GUILD_B, P1));
        assertEquals(0, count("card_duel_games"));
        assertEquals(0, countWhere("wallet_transactions", "reason NOT IN ('TEST_FUNDS', 'CARD_PVP_BET')"));
    }

    // ===== 도우미 =====

    private CardPvpService newCardService(EconomyService economyService) {
        return new CardPvpService(new CardPvpRepository(), new UserRepository(), economyService, databaseManager,
                clock, () -> CardDeck.stacked(nextDeal));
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
                if (onlyReason.equals(reason)) {
                    throw new SQLException("테스트용 지급 실패");
                }
                return super.credit(connection, guildId, userId, amount, reason);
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
