package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.BalanceRankEntry;
import com.playzone.model.GameRecord;
import com.playzone.model.GameType;
import com.playzone.model.UserGameProfile;
import com.playzone.repository.Card21Repository;
import com.playzone.repository.CardDuelRepository;
import com.playzone.repository.CardPvpRepository;
import com.playzone.repository.NumberGuessRepository;
import com.playzone.repository.BalanceRankingRepository;
import com.playzone.repository.HorseRaceRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 통합 전적이 기존 전적 테이블을 정확히 합산하고 잔액 랭킹이 올바른지 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class UserStatsServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private EconomyService economy;
    private UserStatsService service;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        service = new UserStatsService(
                new HorseRaceService(new HorseRaceRepository(databaseManager)),
                new CardDuelService(new CardDuelRepository(), new UserRepository(), economy, databaseManager),
                new Card21Service(new Card21Repository(), new UserRepository(), economy, databaseManager),
                new CardPvpService(new CardPvpRepository(), new UserRepository(), economy, databaseManager),
                new NumberGuessService(new NumberGuessRepository(), new UserRepository(), economy, databaseManager),
                new BalanceRankingRepository(databaseManager));
    }

    // ----- 기존 전적 테이블에 직접 기록을 넣는 도우미 -----

    private void user(long guildId, long userId, String name) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, guildId, "서버", userId,
                    "user" + userId, name);
            return null;
        });
    }

    private void horse(long guildId, long userId, String type, int wins, int losses) throws SQLException {
        execute("INSERT INTO horse_race_stats (guild_id, user_id, race_type, total_races, wins, losses) "
                + "VALUES (?, ?, '" + type + "', ?, ?, ?)", guildId, userId, wins + losses, wins, losses);
    }

    private void cardDuel(long guildId, long userId, int wins, int losses, int draws, int maxStreak)
            throws SQLException {
        execute("INSERT INTO card_duel_stats (guild_id, user_id, total_games, wins, losses, draws, "
                        + "current_win_streak, max_win_streak) VALUES (?, ?, ?, ?, ?, ?, 0, ?)",
                guildId, userId, wins + losses + draws, wins, losses, draws, maxStreak);
    }

    private void card21(long guildId, long userId, int wins, int losses, int draws) throws SQLException {
        execute("INSERT INTO card21_stats (guild_id, user_id, total_games, wins, losses, draws) "
                + "VALUES (?, ?, ?, ?, ?, ?)", guildId, userId, wins + losses + draws, wins, losses, draws);
    }

    private void execute(String sql, long... values) throws SQLException {
        databaseManager.executeInTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (int i = 0; i < values.length; i++) {
                    ps.setLong(i + 1, values[i]);
                }
                ps.executeUpdate();
            }
            return null;
        });
    }

    // ===== /내정보 =====

    @Test
    void 기록이_없으면_모든_게임이_비어_있다() throws SQLException {
        UserGameProfile profile = service.getProfile(GUILD_A, 1L);

        assertTrue(profile.total().isEmpty());
        for (GameType type : GameType.values()) {
            assertEquals(GameRecord.empty(), profile.record(type));
        }
        assertEquals(0, profile.cardDuelMaxWinStreak());
    }

    @Test
    void 게임별_전적과_전체_합계와_카드_대결_최고_연승을_보여준다() throws SQLException {
        user(GUILD_A, 1L, "가");
        horse(GUILD_A, 1L, "VS_PLAYZONE", 3, 2);
        horse(GUILD_A, 1L, "VS_USER", 1, 1);   // 경마는 유형을 모두 합산한다.
        cardDuel(GUILD_A, 1L, 4, 1, 1, 3);
        card21(GUILD_A, 1L, 2, 3, 1);

        UserGameProfile profile = service.getProfile(GUILD_A, 1L);

        assertEquals(new GameRecord(7, 4, 3, 0), profile.record(GameType.HORSE_RACE));
        assertEquals(new GameRecord(6, 4, 1, 1), profile.record(GameType.CARD_DUEL));
        assertEquals(new GameRecord(6, 2, 3, 1), profile.record(GameType.CARD21));
        assertEquals(new GameRecord(19, 10, 7, 2), profile.total());
        assertEquals(10 * 100.0 / 19, profile.total().winRatePercent(), 1e-9);
        assertEquals(3, profile.cardDuelMaxWinStreak());
    }

    @Test
    void 숫자_맞추기와_카드_유저_대결_전적도_반영된다() throws SQLException {
        user(GUILD_A, 1L, "가");
        user(GUILD_A, 2L, "나");
        cardDuel(GUILD_A, 1L, 1, 1, 0, 1);
        execute("INSERT INTO card_pvp_stats (guild_id, user_id, total_games, wins, losses, draws) "
                + "VALUES (?, ?, 3, 2, 0, 1)", GUILD_A, 1L);
        execute("INSERT INTO number_guess_stats (guild_id, user_id, total_games, successes, failures, "
                + "success_at_2) VALUES (?, ?, 3, 1, 2, 1)", GUILD_A, 1L);

        UserGameProfile profile = service.getProfile(GUILD_A, 1L);

        assertEquals(new GameRecord(5, 3, 1, 1), profile.record(GameType.CARD_DUEL));   // PlayZone + 유저 대결
        assertEquals(new GameRecord(3, 1, 2, 0), profile.record(GameType.NUMBER_GUESS));
        assertEquals(new GameRecord(8, 4, 3, 1), profile.total());
        assertEquals(1, profile.cardDuelMaxWinStreak());
    }

    @Test
    void 다른_서버의_기록은_섞이지_않는다() throws SQLException {
        user(GUILD_A, 1L, "가");
        user(GUILD_B, 1L, "가");
        cardDuel(GUILD_A, 1L, 5, 0, 0, 5);
        card21(GUILD_B, 1L, 1, 0, 0);

        assertEquals(new GameRecord(5, 5, 0, 0), service.getProfile(GUILD_A, 1L).total());
        assertEquals(new GameRecord(1, 1, 0, 0), service.getProfile(GUILD_B, 1L).total());
    }

    // ===== /랭킹 (잔액 순) =====

    private void money(long guildId, long userId, String name, long amount) throws SQLException {
        user(guildId, userId, name);
        economy.credit(guildId, userId, amount, "TEST");
    }

    @Test
    void 잔액이_많은_순서이고_승패와는_무관하다() throws SQLException {
        money(GUILD_A, 1L, "가", 5_000);
        money(GUILD_A, 2L, "나", 20_000);
        money(GUILD_A, 3L, "다", 10_000);
        card21(GUILD_A, 1L, 50, 0, 0);   // 승리가 많아도 잔액 순위에는 영향이 없다.

        List<BalanceRankEntry> ranking = service.getRanking(GUILD_A);

        assertEquals(List.of(2L, 3L, 1L), ranking.stream().map(BalanceRankEntry::userId).toList());
        assertEquals(List.of(1, 2, 3), ranking.stream().map(BalanceRankEntry::rank).toList());
        assertEquals("나", ranking.get(0).name());
        assertEquals(20_000, ranking.get(0).balance());
    }

    @Test
    void 잔액이_같으면_같은_순위이다() throws SQLException {
        money(GUILD_A, 1L, "가", 3_000);
        money(GUILD_A, 2L, "나", 3_000);
        money(GUILD_A, 3L, "다", 1_000);

        assertEquals(List.of(1, 1, 3),
                service.getRanking(GUILD_A).stream().map(BalanceRankEntry::rank).toList());
    }

    @Test
    void 잔액을_다_쓴_유저는_제외되고_다른_서버와_섞이지_않는다() throws SQLException {
        money(GUILD_A, 1L, "가", 1_000);
        money(GUILD_A, 2L, "나", 2_000);
        economy.spend(GUILD_A, 1L, 1_000, "TEST");
        money(GUILD_B, 3L, "다", 99_000);

        List<BalanceRankEntry> ranking = service.getRanking(GUILD_A);

        assertEquals(List.of(2L), ranking.stream().map(BalanceRankEntry::userId).toList());
        assertTrue(service.getUserRank(GUILD_A, 1L).isEmpty());
        assertTrue(service.getUserRank(GUILD_A, 3L).isEmpty());
    }

    @Test
    void TOP_10까지만_보여주고_내_순위는_10위_밖이어도_찾는다() throws SQLException {
        for (long id = 1; id <= 12; id++) {
            money(GUILD_A, id, "유저" + id, id * 1_000);
        }

        List<BalanceRankEntry> ranking = service.getRanking(GUILD_A);

        assertEquals(10, ranking.size());
        assertEquals(12L, ranking.get(0).userId());
        assertEquals(3L, ranking.get(9).userId());
        assertEquals(12, service.getUserRank(GUILD_A, 1L).orElseThrow().rank());
    }
}
