package com.playzone.repository;

import com.playzone.database.DatabaseManager;
import com.playzone.model.HorseRaceRankEntry;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 경마 전적을 SQLite에 저장하고 조회하는 클래스.
 *
 * 전적은 경주 유형(PlayZone 대결, 유저 대결)별로 따로 저장된다.
 * 경제 시스템(지갑, 거래 내역)과 완전히 분리되어 있다. 이 클래스는 잔액을 읽거나 바꾸지 않는다.
 * 모든 쿼리에 guild_id 조건이 있어서 서버 간 전적이 섞이지 않는다.
 */
public class HorseRaceRepository {

    // 처음이면 새 행을 만들고, 이미 있으면 횟수를 1씩 늘린다. (DB가 한 문장으로 원자적으로 처리)
    // total_races = wins + losses 는 테이블의 CHECK 제약으로도 보장된다.
    private static final String UPSERT_RESULT = """
            INSERT INTO horse_race_stats (guild_id, user_id, race_type, total_races, wins, losses)
            VALUES (?, ?, ?, 1, ?, ?)
            ON CONFLICT (guild_id, user_id, race_type) DO UPDATE SET
                total_races = horse_race_stats.total_races + 1,
                wins        = horse_race_stats.wins + excluded.wins,
                losses      = horse_race_stats.losses + excluded.losses,
                updated_at  = CURRENT_TIMESTAMP
            """;

    private static final String SELECT_RECORDS = """
            SELECT race_type, total_races, wins, losses
            FROM horse_race_stats
            WHERE guild_id = ? AND user_id = ?
            """;

    // 순위 규칙: 승수가 많을수록 앞이고, 승수가 같으면 승률이 높을수록 앞이다.
    // 승수와 승률이 모두 같으면 같은 순위(예: 1, 1, 3)이고, 같은 순위 안의 표시 순서는 사용자 ID 순이다.
    // raceType이 NULL이면 모든 유형을 합산한다.
    private static final String SELECT_RANKING = """
            SELECT RANK() OVER (ORDER BY SUM(s.wins) DESC,
                                         SUM(s.wins) * 1.0 / SUM(s.total_races) DESC) AS rnk,
                   s.user_id                             AS user_id,
                   COALESCE(u.display_name, u.username)  AS name,
                   SUM(s.total_races)                    AS total,
                   SUM(s.wins)                           AS wins,
                   SUM(s.losses)                         AS losses
            FROM horse_race_stats s
            JOIN users u ON u.guild_id = s.guild_id AND u.user_id = s.user_id
            WHERE s.guild_id = ? AND (? IS NULL OR s.race_type = ?)
            GROUP BY s.user_id, u.display_name, u.username
            HAVING SUM(s.total_races) > 0
            ORDER BY rnk, s.user_id
            LIMIT ?
            """;

    private final DatabaseManager databaseManager;
    private final UserRepository userRepository = new UserRepository();

    public HorseRaceRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * 한 사용자의 경주 결과를 전적에 반영한다. 서버와 사용자 정보도 함께 저장하며 전체가 하나의 트랜잭션이다.
     *
     * @param won 이겼으면 true(승리 +1), 졌으면 false(패배 +1)
     * @return 반영 직후의, 해당 유형의 전적
     */
    public HorseRaceRecord recordResult(long guildId, String guildName, RacePlayer player,
                                        RaceType type, boolean won) throws SQLException {
        return databaseManager.executeInTransaction(connection -> {
            ensureUser(connection, guildId, guildName, player);
            upsertResult(connection, guildId, player.userId(), type, won);
            return findRecords(connection, guildId, player.userId()).get(type);
        });
    }

    /**
     * 유저 대결의 결과를 두 사용자 모두에게 반영한다. 승자와 패자의 기록이 하나의 트랜잭션이라서
     * 한쪽만 기록되는 일이 없다.
     *
     * @return {승자의 유저 대결 전적, 패자의 유저 대결 전적}
     */
    public List<HorseRaceRecord> recordDuelResult(long guildId, String guildName,
                                                  RacePlayer winner, RacePlayer loser)
            throws SQLException {
        return databaseManager.executeInTransaction(
                connection -> recordDuelResult(connection, guildId, guildName, winner, loser));
    }

    /**
     * 호출한 쪽의 트랜잭션 안에서 유저 대결 결과를 두 사용자 모두에게 반영한다.
     * (베팅 정산과 전적 기록을 하나의 트랜잭션으로 묶을 때 사용한다)
     *
     * @return {승자의 유저 대결 전적, 패자의 유저 대결 전적}
     */
    public List<HorseRaceRecord> recordDuelResult(Connection connection, long guildId, String guildName,
                                                  RacePlayer winner, RacePlayer loser) throws SQLException {
        ensureUser(connection, guildId, guildName, winner);
        ensureUser(connection, guildId, guildName, loser);
        upsertResult(connection, guildId, winner.userId(), RaceType.VS_USER, true);
        upsertResult(connection, guildId, loser.userId(), RaceType.VS_USER, false);
        return List.of(
                findRecords(connection, guildId, winner.userId()).get(RaceType.VS_USER),
                findRecords(connection, guildId, loser.userId()).get(RaceType.VS_USER));
    }

    /** 이 서버에서 해당 사용자의 유형별 전적. 기록이 없는 유형은 모두 0이다. (조회만 하고 아무 것도 만들지 않는다) */
    public Map<RaceType, HorseRaceRecord> findRecords(long guildId, long userId)
            throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return findRecords(connection, guildId, userId);
        }
    }

    /**
     * 이 서버의 경마 랭킹.
     *
     * @param type  특정 유형만 집계하려면 그 유형, 모든 유형을 합산하려면 null
     * @param limit 최대 줄 수
     */
    public List<HorseRaceRankEntry> findRanking(long guildId, RaceType type, int limit)
            throws SQLException {
        String typeName = type == null ? null : type.name();
        List<HorseRaceRankEntry> entries = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_RANKING)) {
            ps.setLong(1, guildId);
            ps.setString(2, typeName);
            ps.setString(3, typeName);
            ps.setInt(4, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    entries.add(new HorseRaceRankEntry(
                            rs.getInt("rnk"), rs.getLong("user_id"), rs.getString("name"),
                            rs.getLong("total"), rs.getLong("wins"), rs.getLong("losses")));
                }
            }
        }
        return entries;
    }

    // ----- 같은 연결(트랜잭션) 안에서 실행되는 내부 메서드 -----

    private void ensureUser(Connection connection, long guildId, String guildName,
                            RacePlayer player) throws SQLException {
        userRepository.ensureGuildAndUser(connection, guildId, guildName,
                player.userId(), player.username(), player.displayName());
    }

    private void upsertResult(Connection connection, long guildId, long userId,
                              RaceType type, boolean won) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_RESULT)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, type.name());
            ps.setInt(4, won ? 1 : 0);
            ps.setInt(5, won ? 0 : 1);
            ps.executeUpdate();
        }
    }

    private Map<RaceType, HorseRaceRecord> findRecords(Connection connection, long guildId,
                                                       long userId) throws SQLException {
        Map<RaceType, HorseRaceRecord> records = new EnumMap<>(RaceType.class);
        for (RaceType type : RaceType.values()) {
            records.put(type, HorseRaceRecord.empty());
        }
        try (PreparedStatement ps = connection.prepareStatement(SELECT_RECORDS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    records.put(RaceType.valueOf(rs.getString("race_type")),
                            new HorseRaceRecord(rs.getLong("total_races"),
                                    rs.getLong("wins"), rs.getLong("losses")));
                }
            }
        }
        return records;
    }
}
