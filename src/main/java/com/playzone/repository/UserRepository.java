package com.playzone.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * 서버(guilds)와 서버별 사용자(users) 정보를 저장하는 클래스.
 *
 * 출석, 지갑, 쿨타임 등 사용자 데이터를 쓰는 기능들이 공통으로 사용한다.
 * 호출한 쪽의 트랜잭션 안에서 실행되도록 Connection을 받는다.
 */
public class UserRepository {

    private static final String UPSERT_GUILD = """
            INSERT INTO guilds (guild_id, guild_name) VALUES (?, ?)
            ON CONFLICT (guild_id) DO UPDATE SET guild_name = excluded.guild_name
            """;

    private static final String UPSERT_USER = """
            INSERT INTO users (guild_id, user_id, username, display_name) VALUES (?, ?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                username     = excluded.username,
                display_name = excluded.display_name
            """;

    /**
     * 서버와 사용자를 저장한다. 이미 있으면 이름만 최신으로 갱신하고 다른 데이터는 건드리지 않는다.
     * 지갑, 출석, 쿨타임 등 users를 참조하는 데이터를 저장하기 전에 호출해야 한다.
     */
    public void ensureGuildAndUser(Connection connection, long guildId, String guildName,
                                   long userId, String username, String displayName)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_GUILD)) {
            ps.setLong(1, guildId);
            ps.setString(2, guildName);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_USER)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, username);
            ps.setString(4, displayName);
            ps.executeUpdate();
        }
    }
}
