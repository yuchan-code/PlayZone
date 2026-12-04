package com.playzone.database;

import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * SQLite 데이터베이스 연결을 관리하는 클래스.
 *
 * 연결을 만들어 주는 일만 담당한다. 테이블을 만드는 일은 DatabaseInitializer가 맡는다.
 * 호출한 쪽이 try-with-resources로 연결을 닫아야 한다.
 */
public class DatabaseManager {

    /** 기본 DB 파일 위치. 프로그램을 실행한 폴더를 기준으로 하는 상대 경로이다. */
    public static final Path DEFAULT_DATABASE_PATH = Path.of("data", "playzone.db");

    /** 다른 작업이 DB를 잠그고 있을 때 오류를 내지 않고 기다려 주는 시간(밀리초) */
    private static final int BUSY_TIMEOUT_MILLIS = 5000;

    private final Path databasePath;

    /** 기본 위치(data/playzone.db)를 사용한다. */
    public DatabaseManager() {
        this(DEFAULT_DATABASE_PATH);
    }

    /** 원하는 위치를 지정한다. 테스트에서 임시 DB를 쓸 때 사용한다. */
    public DatabaseManager(Path databasePath) {
        this.databasePath = databasePath;
    }

    /** 오류 메시지 등에 보여주기 위한 DB 파일의 절대 경로 */
    public Path getDatabasePath() {
        return databasePath.toAbsolutePath();
    }

    /**
     * 새 연결을 열어 반환한다. DB 파일이나 data 폴더가 없으면 자동으로 만든다.
     *
     * @throws SQLException 폴더를 만들 수 없거나 연결에 실패했을 때
     */
    public Connection getConnection() throws SQLException {
        createParentDirectory();

        SQLiteConfig config = new SQLiteConfig();
        // SQLite는 기본적으로 외래 키 검사를 꺼 둔다. 연결마다 켜 줘야 한다.
        config.enforceForeignKeys(true);
        config.setBusyTimeout(BUSY_TIMEOUT_MILLIS);

        String url = "jdbc:sqlite:" + getDatabasePath().toString().replace('\\', '/');
        return DriverManager.getConnection(url, config.toProperties());
    }

    /**
     * 하나의 트랜잭션 안에서 작업을 실행한다.
     *
     * 작업이 끝까지 성공하면 모두 저장(commit)하고, 중간에 예외가 나면 전부 취소(rollback)한다.
     * 여러 저장 작업이 "모두 성공하거나 모두 실패"해야 할 때 사용한다. (예: 출석 기록 + 보상 지급)
     *
     * @throws SQLException 연결 또는 작업 중 DB 오류가 발생했을 때 (이 경우 변경 내용은 저장되지 않는다)
     */
    public <T> T executeInTransaction(TransactionWork<T> work) throws SQLException {
        try (Connection connection = getConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = work.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    /** 트랜잭션 안에서 실행할 작업. 전달받은 연결로 SQL을 실행한다. */
    @FunctionalInterface
    public interface TransactionWork<T> {
        T execute(Connection connection) throws SQLException;
    }

    private void createParentDirectory() throws SQLException {
        Path parent = getDatabasePath().getParent();
        if (parent == null) {
            return;
        }
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            throw new SQLException("데이터 폴더를 만들 수 없습니다: " + parent, e);
        }
    }
}
