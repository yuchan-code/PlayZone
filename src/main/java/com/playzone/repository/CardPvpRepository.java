package com.playzone.repository;

import com.playzone.model.Card;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardPvpGame;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 카드 유저 대결(card_pvp_games, card_pvp_active_players, card_pvp_stats)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다. 잔액은 다루지 않는다.
 * 공개와 취소는 "DEALT인 게임만" 바꾸는 조건부 UPDATE라서 한 번만 반영된다.
 */
public class CardPvpRepository {

    private static final String COLUMNS = """
            id, guild_id, challenger_id, opponent_id, challenger_card1, challenger_card2,
            opponent_card1, opponent_card2, outcome, bet_amount, status, dealt_at
            """;

    private static final String INSERT_GAME = """
            INSERT INTO card_pvp_games
                (guild_id, challenger_id, opponent_id, challenger_card1, challenger_card2,
                 opponent_card1, opponent_card2, outcome, bet_amount, status, dealt_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DEALT', ?)
            RETURNING id
            """;

    // 이미 진행 중인 유저 대결이 있으면(기본 키 충돌) 무시되어 변경 행이 0개가 된다.
    private static final String INSERT_ACTIVE_PLAYER =
            "INSERT OR IGNORE INTO card_pvp_active_players (guild_id, user_id, game_id) VALUES (?, ?, ?)";

    private static final String DELETE_ACTIVE_PLAYERS = "DELETE FROM card_pvp_active_players WHERE game_id = ?";

    private static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM card_pvp_games WHERE id = ?";

    private static final String MARK = """
            UPDATE card_pvp_games SET status = ?, revealed_at = ? WHERE id = ? AND status = 'DEALT'
            """;

    private static final String SELECT_ALL_DEALT = "SELECT id FROM card_pvp_games WHERE status = 'DEALT' ORDER BY id";

    private static final String SELECT_STALE_DEALT =
            "SELECT id FROM card_pvp_games WHERE status = 'DEALT' AND dealt_at <= ? ORDER BY id";

    private static final String UPSERT_STATS = """
            INSERT INTO card_pvp_stats (guild_id, user_id, total_games, wins, losses, draws)
            VALUES (?, ?, 1, ?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                total_games = card_pvp_stats.total_games + 1,
                wins        = card_pvp_stats.wins + excluded.wins,
                losses      = card_pvp_stats.losses + excluded.losses,
                draws       = card_pvp_stats.draws + excluded.draws,
                updated_at  = CURRENT_TIMESTAMP
            """;

    private static final String SELECT_STATS =
            "SELECT total_games, wins, losses, draws FROM card_pvp_stats WHERE guild_id = ? AND user_id = ?";

    /** 게임을 만든다. (참가자 등록은 따로 한다) */
    public long insertGame(Connection connection, long guildId, long challengerId, long opponentId,
                           CardDuelHand challengerHand, CardDuelHand opponentHand,
                           CardPvpGame.Outcome outcome, long betAmount, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_GAME)) {
            ps.setLong(1, guildId);
            ps.setLong(2, challengerId);
            ps.setLong(3, opponentId);
            ps.setString(4, challengerHand.first().code());
            ps.setString(5, challengerHand.second().code());
            ps.setString(6, opponentHand.first().code());
            ps.setString(7, opponentHand.second().code());
            ps.setString(8, outcome.name());
            ps.setLong(9, betAmount);
            ps.setLong(10, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** 참가자를 등록한다. 이미 다른 유저 대결에 참가 중이면 false */
    public boolean addActivePlayer(Connection connection, long guildId, long userId, long gameId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_ACTIVE_PLAYER)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    public void removeActivePlayers(Connection connection, long gameId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(DELETE_ACTIVE_PLAYERS)) {
            ps.setLong(1, gameId);
            ps.executeUpdate();
        }
    }

    public Optional<CardPvpGame> findById(Connection connection, long gameId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_BY_ID)) {
            ps.setLong(1, gameId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new CardPvpGame(rs.getLong("id"), rs.getLong("guild_id"),
                        rs.getLong("challenger_id"), rs.getLong("opponent_id"),
                        new CardDuelHand(Card.fromCode(rs.getString("challenger_card1")),
                                Card.fromCode(rs.getString("challenger_card2"))),
                        new CardDuelHand(Card.fromCode(rs.getString("opponent_card1")),
                                Card.fromCode(rs.getString("opponent_card2"))),
                        CardPvpGame.Outcome.valueOf(rs.getString("outcome")), rs.getLong("bet_amount"),
                        CardPvpGame.Status.valueOf(rs.getString("status")), rs.getLong("dealt_at")));
            }
        }
    }

    /** DEALT인 게임만 REVEALED 또는 VOIDED로 바꾼다. 이미 바뀐 게임이면 false */
    public boolean markFromDealt(Connection connection, long gameId, CardPvpGame.Status status, long nowMillis)
            throws SQLException {
        if (status == CardPvpGame.Status.DEALT) {
            throw new IllegalArgumentException("DEALT로 바꿀 수 없습니다.");
        }
        try (PreparedStatement ps = connection.prepareStatement(MARK)) {
            ps.setString(1, status.name());
            ps.setLong(2, nowMillis);
            ps.setLong(3, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    public List<Long> findAllDealtIds(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_ALL_DEALT)) {
            return readIds(ps);
        }
    }

    public List<Long> findStaleDealtIds(Connection connection, long cutoffMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STALE_DEALT)) {
            ps.setLong(1, cutoffMillis);
            return readIds(ps);
        }
    }

    // ===== 전적 =====

    /** 결과를 한 사용자의 전적에 반영한다. (win, loss, draw 중 하나만 1) */
    public void recordOutcome(Connection connection, long guildId, long userId, boolean win, boolean loss,
                              boolean draw) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setInt(3, win ? 1 : 0);
            ps.setInt(4, loss ? 1 : 0);
            ps.setInt(5, draw ? 1 : 0);
            ps.executeUpdate();
        }
    }

    /** 카드 유저 대결 전적. 연승은 기록하지 않으므로 0이다. 기록이 없으면 모두 0이다. */
    public CardDuelRecord findRecord(Connection connection, long guildId, long userId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return CardDuelRecord.empty();
                }
                return new CardDuelRecord(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), 0, 0);
            }
        }
    }

    private static List<Long> readIds(PreparedStatement ps) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }
}
