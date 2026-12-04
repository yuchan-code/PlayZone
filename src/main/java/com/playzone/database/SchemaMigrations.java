package com.playzone.database;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * 이미 만들어진 테이블에 새 컬럼을 안전하게 추가하는 이전(마이그레이션) 도구.
 *
 * - 컬럼이 이미 있으면 아무 것도 하지 않으므로 봇을 몇 번 다시 시작해도 안전하다.
 * - 새 컬럼은 모두 기본값이 있어서 기존 행의 데이터는 그대로 보존된다.
 * - 테이블을 지우거나 다시 만들지 않는다. (ALTER TABLE ... ADD COLUMN만 사용)
 */
final class SchemaMigrations {

    /** 추가할 컬럼 한 개 */
    private record ColumnMigration(String table, String column, String definition) {
    }

    private static final List<ColumnMigration> COLUMN_MIGRATIONS = List.of(
            // 카드 대결 베팅. 베팅 금액 0 = 베팅 없는 무료 게임 (기존 게임은 모두 이 값이 된다)
            new ColumnMigration("card_duel_games", "bet_amount",
                    "INTEGER NOT NULL DEFAULT 0 CHECK (bet_amount >= 0)"),
            // 베팅 상태: NONE(베팅 없음), HELD(차감됨, 정산 전), WON, LOST, REFUNDED(무승부, 취소, 오류)
            new ColumnMigration("card_duel_games", "bet_status",
                    "TEXT NOT NULL DEFAULT 'NONE' CHECK (bet_status IN ('NONE', 'HELD', 'WON', 'LOST', 'REFUNDED'))"),
            // 정산으로 지급된 금액. 이기면 베팅액의 2배, 무승부나 취소면 베팅액, 지면 0
            new ColumnMigration("card_duel_games", "bet_payout",
                    "INTEGER NOT NULL DEFAULT 0 CHECK (bet_payout >= 0)"),
            // 1이면 기술 오류 등으로 취소된 게임이다. 전적에 기록되지 않고, 베팅은 전액 환불된다.
            new ColumnMigration("card_duel_games", "voided",
                    "INTEGER NOT NULL DEFAULT 0 CHECK (voided IN (0, 1))")
    );

    private SchemaMigrations() {
    }

    /** 없는 컬럼만 추가한다. 호출한 쪽의 트랜잭션 안에서 실행된다. */
    static void addMissingColumns(Connection connection) throws SQLException {
        for (ColumnMigration migration : COLUMN_MIGRATIONS) {
            if (!hasColumn(connection, migration.table(), migration.column())) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("ALTER TABLE " + migration.table()
                            + " ADD COLUMN " + migration.column() + " " + migration.definition());
                }
            }
        }
    }

    private static boolean hasColumn(Connection connection, String table, String column)
            throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }
}
