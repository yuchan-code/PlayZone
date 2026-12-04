package com.playzone.repository;

import com.playzone.database.DatabaseManager;
import com.playzone.model.BalanceRankEntry;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 서버별 잔액(wallets) 랭킹을 읽는 클래스. 읽기만 하고 아무 것도 바꾸지 않는다.
 *
 * 잔액이 0인 사용자는 랭킹에서 제외한다. 진행 중인 게임에 걸려 있는(HELD) 베팅 금액은
 * 이미 잔액에서 빠져 있으므로 포함되지 않는다.
 */
public class BalanceRankingRepository {

    // 순위 규칙: 잔액이 많을수록 앞이다. 잔액이 같으면 같은 순위(예: 1, 1, 3)이고, 표시 순서는 사용자 ID 순이다.
    private static final String RANKED = """
            WITH ranked AS (
                SELECT RANK() OVER (ORDER BY w.balance DESC)  AS rnk,
                       w.user_id                              AS user_id,
                       COALESCE(u.display_name, u.username)   AS name,
                       w.balance                              AS balance
                FROM wallets w
                JOIN users u ON u.guild_id = w.guild_id AND u.user_id = w.user_id
                WHERE w.guild_id = ? AND w.balance > 0
            )
            SELECT rnk, user_id, name, balance FROM ranked
            """;

    private final DatabaseManager databaseManager;

    public BalanceRankingRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /** 이 서버의 잔액 랭킹 상위 limit명 */
    public List<BalanceRankEntry> findRanking(long guildId, int limit) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     RANKED + " ORDER BY rnk, user_id LIMIT ?")) {
            ps.setLong(1, guildId);
            ps.setInt(2, limit);
            return read(ps);
        }
    }

    /** 이 서버의 잔액 랭킹에서 해당 사용자의 순위. 잔액이 없으면 비어 있다. */
    public Optional<BalanceRankEntry> findUserRank(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(RANKED + " WHERE user_id = ?")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            return read(ps).stream().findFirst();
        }
    }

    private static List<BalanceRankEntry> read(PreparedStatement ps) throws SQLException {
        List<BalanceRankEntry> entries = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                entries.add(new BalanceRankEntry(rs.getInt("rnk"), rs.getLong("user_id"),
                        rs.getString("name"), rs.getLong("balance")));
            }
        }
        return entries;
    }
}
