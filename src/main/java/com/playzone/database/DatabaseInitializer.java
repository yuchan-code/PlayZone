package com.playzone.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * 프로그램 시작 시 데이터베이스 테이블을 만드는 클래스.
 *
 * 모든 SQL은 CREATE ... IF NOT EXISTS 이므로 여러 번 실행해도 기존 데이터는 그대로 남는다.
 * 데이터를 지우거나 테이블을 삭제하는 SQL은 사용하지 않는다.
 *
 * 참고: Discord ID(Snowflake)는 64비트 정수이므로 SQLite의 INTEGER(최대 64비트)에 저장한다.
 * 시간은 UTC 기준 문자열('YYYY-MM-DD HH:MM:SS')로 저장된다.
 */
public class DatabaseInitializer {

    private static final Logger log = LoggerFactory.getLogger(DatabaseInitializer.class);

    // 외래 키가 참조하는 테이블이 먼저 만들어지도록 순서를 지켜야 한다.
    // guilds -> users -> attendance_records, game_scores
    private static final List<String> SCHEMA = List.of(
            """
            CREATE TABLE IF NOT EXISTS guilds (
                guild_id   INTEGER PRIMARY KEY,
                guild_name TEXT    NOT NULL,
                created_at TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS users (
                guild_id     INTEGER NOT NULL,
                user_id      INTEGER NOT NULL,
                username     TEXT    NOT NULL,
                display_name TEXT,
                created_at   TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                FOREIGN KEY (guild_id) REFERENCES guilds (guild_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS attendance_records (
                id              INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id        INTEGER NOT NULL,
                user_id         INTEGER NOT NULL,
                attendance_date TEXT    NOT NULL,
                attended_at     TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (guild_id, user_id, attendance_date),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS game_scores (
                id        INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id  INTEGER NOT NULL,
                user_id   INTEGER NOT NULL,
                game_type TEXT    NOT NULL,
                score     INTEGER NOT NULL,
                played_at TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 서버별, 사용자별 잔액(원). CHECK 제약으로 DB 차원에서도 음수 잔액을 막는다.
            """
            CREATE TABLE IF NOT EXISTS wallets (
                guild_id   INTEGER NOT NULL,
                user_id    INTEGER NOT NULL,
                balance    INTEGER NOT NULL DEFAULT 0 CHECK (balance >= 0),
                updated_at TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 잔액이 변한 내역. transaction_type은 EARN(지급) 또는 SPEND(차감), amount는 항상 양수이다.
            // balance_after는 그 거래 직후의 잔액이다.
            """
            CREATE TABLE IF NOT EXISTS wallet_transactions (
                id               INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id         INTEGER NOT NULL,
                user_id          INTEGER NOT NULL,
                transaction_type TEXT    NOT NULL CHECK (transaction_type IN ('EARN', 'SPEND')),
                amount           INTEGER NOT NULL CHECK (amount > 0),
                balance_after    INTEGER NOT NULL CHECK (balance_after >= 0),
                reason           TEXT    NOT NULL,
                created_at       TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 사용자별 거래 내역을 최신순으로 빠르게 조회하기 위한 색인
            """
            CREATE INDEX IF NOT EXISTS idx_wallet_transactions_user
                ON wallet_transactions (guild_id, user_id, id DESC)
            """,
            // 서버별, 사용자별, 동작별 쿨타임. available_at은 "다시 사용할 수 있는 시각"이며
            // UTC 기준 epoch 밀리초(정수)로 저장한다. 봇을 재시작해도 유지된다.
            """
            CREATE TABLE IF NOT EXISTS user_cooldowns (
                guild_id     INTEGER NOT NULL,
                user_id      INTEGER NOT NULL,
                action       TEXT    NOT NULL,
                available_at INTEGER NOT NULL,
                PRIMARY KEY (guild_id, user_id, action),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 서버별, 사용자별 경마 전적. 지갑과는 무관하다. (승률은 저장하지 않고 조회할 때 계산한다)
            """
            CREATE TABLE IF NOT EXISTS horse_race_records (
                guild_id    INTEGER NOT NULL,
                user_id     INTEGER NOT NULL,
                total_races INTEGER NOT NULL DEFAULT 0 CHECK (total_races >= 0),
                wins        INTEGER NOT NULL DEFAULT 0 CHECK (wins >= 0),
                losses      INTEGER NOT NULL DEFAULT 0 CHECK (losses >= 0),
                updated_at  TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                CHECK (total_races = wins + losses),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 경주 유형별(PlayZone 대결, 유저 대결) 전적. 지갑과는 무관하다.
            // 기존 horse_race_records는 유형 구분이 없던 시절의 테이블이라 삭제하지 않고 그대로 둔다.
            """
            CREATE TABLE IF NOT EXISTS horse_race_stats (
                guild_id    INTEGER NOT NULL,
                user_id     INTEGER NOT NULL,
                race_type   TEXT    NOT NULL CHECK (race_type IN ('VS_PLAYZONE', 'VS_USER')),
                total_races INTEGER NOT NULL DEFAULT 0 CHECK (total_races >= 0),
                wins        INTEGER NOT NULL DEFAULT 0 CHECK (wins >= 0),
                losses      INTEGER NOT NULL DEFAULT 0 CHECK (losses >= 0),
                updated_at  TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id, race_type),
                CHECK (total_races = wins + losses),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 이전: 기존 전적은 모두 PlayZone과 대결한 기록이므로 VS_PLAYZONE로 복사한다.
            // INSERT OR IGNORE이므로 봇을 다시 시작해도 이미 있는 행은 덮어쓰지 않고 중복도 생기지 않는다.
            // 기존 테이블의 데이터는 읽기만 하고 변경하지 않는다.
            """
            INSERT OR IGNORE INTO horse_race_stats
                (guild_id, user_id, race_type, total_races, wins, losses, updated_at)
            SELECT guild_id, user_id, 'VS_PLAYZONE', total_races, wins, losses, updated_at
            FROM horse_race_records
            """,
            // 경마 베팅 한 건. 차감과 동시에 HELD로 만들어지고, 정산되면 WON/LOST/REFUNDED로 한 번만 바뀐다.
            // amount는 베팅 금액, payout은 정산으로 지급된 금액이다. (최소 베팅 금액 규칙은 서비스가 정한다)
            """
            CREATE TABLE IF NOT EXISTS horse_race_bets (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id   INTEGER NOT NULL,
                user_id    INTEGER NOT NULL,
                race_type  TEXT    NOT NULL CHECK (race_type IN ('VS_PLAYZONE', 'VS_USER')),
                amount     INTEGER NOT NULL CHECK (amount > 0),
                status     TEXT    NOT NULL CHECK (status IN ('HELD', 'WON', 'LOST', 'REFUNDED')),
                payout     INTEGER NOT NULL DEFAULT 0 CHECK (payout >= 0),
                created_at TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                settled_at TEXT,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 한 사용자는 한 서버에서 진행 중(HELD)인 베팅을 하나만 가질 수 있다.
            // 버튼을 연타하거나 동시에 요청해도 DB가 두 번째 베팅을 막아서 중복 차감이 생기지 않는다.
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_horse_race_bets_active
                ON horse_race_bets (guild_id, user_id) WHERE status = 'HELD'
            """,
            // 카드 대결 한 판. 카드와 결과는 나눠줄 때 정해져 저장되고, 결과 확인 버튼은 공개만 한다.
            // 카드 코드 예: 'QH'(하트 Q), '10S'(스페이드 10). 공개 전의 카드가 들어 있는 테이블이다.
            // status는 DEALT -> REVEALED로 한 번만 바뀌며, 이 한 번의 변경이 전적 기록과 보상 지급의 "단 한 번"을 보장한다.
            """
            CREATE TABLE IF NOT EXISTS card_duel_games (
                id             INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id       INTEGER NOT NULL,
                user_id        INTEGER NOT NULL,
                user_card1     TEXT    NOT NULL,
                user_card2     TEXT    NOT NULL,
                playzone_card1 TEXT    NOT NULL,
                playzone_card2 TEXT    NOT NULL,
                outcome        TEXT    NOT NULL CHECK (outcome IN ('USER_WIN', 'PLAYZONE_WIN', 'DRAW')),
                status         TEXT    NOT NULL CHECK (status IN ('DEALT', 'REVEALED')),
                reward_status  TEXT    NOT NULL DEFAULT 'NONE'
                                       CHECK (reward_status IN ('NONE', 'PAID', 'COOLDOWN')),
                reward_amount  INTEGER NOT NULL DEFAULT 0 CHECK (reward_amount >= 0),
                dealt_at       INTEGER NOT NULL,
                revealed_at    INTEGER,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 한 사용자는 한 서버에서 결과를 확인하지 않은(DEALT) 게임을 하나만 가질 수 있다.
            // 시작 버튼을 연타해도 DB가 두 번째 게임을 막는다.
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_card_duel_games_active
                ON card_duel_games (guild_id, user_id) WHERE status = 'DEALT'
            """,
            // 서버별, 사용자별 카드 대결 전적. 경마 전적과는 별개이다. (승률은 저장하지 않고 조회할 때 계산한다)
            """
            CREATE TABLE IF NOT EXISTS card_duel_stats (
                guild_id           INTEGER NOT NULL,
                user_id            INTEGER NOT NULL,
                total_games        INTEGER NOT NULL DEFAULT 0 CHECK (total_games >= 0),
                wins               INTEGER NOT NULL DEFAULT 0 CHECK (wins >= 0),
                losses             INTEGER NOT NULL DEFAULT 0 CHECK (losses >= 0),
                draws              INTEGER NOT NULL DEFAULT 0 CHECK (draws >= 0),
                current_win_streak INTEGER NOT NULL DEFAULT 0 CHECK (current_win_streak >= 0),
                max_win_streak     INTEGER NOT NULL DEFAULT 0 CHECK (max_win_streak >= 0),
                updated_at         TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                CHECK (total_games = wins + losses + draws),
                CHECK (max_win_streak >= current_win_streak),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 서버별, 사용자별 21점 카드게임 전적. 베팅이 없어 지갑과 무관하다. (승률은 조회할 때 계산한다)
            """
            CREATE TABLE IF NOT EXISTS card21_stats (
                guild_id    INTEGER NOT NULL,
                user_id     INTEGER NOT NULL,
                total_games INTEGER NOT NULL DEFAULT 0 CHECK (total_games >= 0),
                wins        INTEGER NOT NULL DEFAULT 0 CHECK (wins >= 0),
                losses      INTEGER NOT NULL DEFAULT 0 CHECK (losses >= 0),
                draws       INTEGER NOT NULL DEFAULT 0 CHECK (draws >= 0),
                updated_at  TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                CHECK (total_games = wins + losses + draws),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 21점 카드게임 베팅 한 건. 게임을 시작할 때 차감과 함께 HELD로 만들어지고,
            // 게임이 끝나면 WON/LOST/REFUNDED로 한 번만 바뀐다. (진행 중인 게임 자체는 메모리에만 있다)
            """
            CREATE TABLE IF NOT EXISTS card21_bets (
                id         INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id   INTEGER NOT NULL,
                user_id    INTEGER NOT NULL,
                amount     INTEGER NOT NULL CHECK (amount > 0),
                status     TEXT    NOT NULL CHECK (status IN ('HELD', 'WON', 'LOST', 'REFUNDED')),
                payout     INTEGER NOT NULL DEFAULT 0 CHECK (payout >= 0),
                created_at TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                settled_at TEXT,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 한 사용자는 한 서버에서 진행 중(HELD)인 21점 카드게임 베팅을 하나만 가질 수 있다.
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_card21_bets_active
                ON card21_bets (guild_id, user_id) WHERE status = 'HELD'
            """,
            // 숫자 맞추기 한 판. 시작할 때 정답(1~10)과 함께 ACTIVE로 만들어지고 보관 금액(베팅의 3배)이 차감된다.
            // guesses는 지금까지 고른 숫자를 쉼표로 이은 문자열이다. (예: "7,3")
            // 정산되면 SUCCESS 또는 FAILED, 기술적 문제로 취소되면 VOIDED(전액 환불)로 한 번만 바뀐다.
            """
            CREATE TABLE IF NOT EXISTS number_guess_games (
                id             INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id       INTEGER NOT NULL,
                user_id        INTEGER NOT NULL,
                bet_amount     INTEGER NOT NULL CHECK (bet_amount > 0),
                held_amount    INTEGER NOT NULL CHECK (held_amount >= bet_amount),
                answer         INTEGER NOT NULL CHECK (answer BETWEEN 1 AND 10),
                guesses        TEXT    NOT NULL DEFAULT '',
                attempts       INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
                status         TEXT    NOT NULL
                               CHECK (status IN ('ACTIVE', 'SUCCESS', 'FAILED', 'VOIDED')),
                solved_attempt INTEGER CHECK (solved_attempt BETWEEN 1 AND 5),
                payout         INTEGER NOT NULL DEFAULT 0 CHECK (payout >= 0),
                started_at     INTEGER NOT NULL,
                last_action_at INTEGER NOT NULL,
                finished_at    INTEGER,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 한 사용자는 한 서버에서 진행 중(ACTIVE)인 숫자 맞추기를 하나만 가질 수 있다.
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_number_guess_games_active
                ON number_guess_games (guild_id, user_id) WHERE status = 'ACTIVE'
            """,
            // 서버별, 사용자별 숫자 맞추기 전적. 승률은 저장하지 않고 조회할 때 계산한다.
            // last_game_id는 마지막으로 반영한 게임 번호이다. 같은 게임이 두 번 반영되지 않게 막는다.
            """
            CREATE TABLE IF NOT EXISTS number_guess_stats (
                guild_id        INTEGER NOT NULL,
                user_id         INTEGER NOT NULL,
                total_games     INTEGER NOT NULL DEFAULT 0 CHECK (total_games >= 0),
                successes       INTEGER NOT NULL DEFAULT 0 CHECK (successes >= 0),
                failures        INTEGER NOT NULL DEFAULT 0 CHECK (failures >= 0),
                success_at_1    INTEGER NOT NULL DEFAULT 0 CHECK (success_at_1 >= 0),
                success_at_2    INTEGER NOT NULL DEFAULT 0 CHECK (success_at_2 >= 0),
                success_at_3    INTEGER NOT NULL DEFAULT 0 CHECK (success_at_3 >= 0),
                success_at_4    INTEGER NOT NULL DEFAULT 0 CHECK (success_at_4 >= 0),
                success_at_5    INTEGER NOT NULL DEFAULT 0 CHECK (success_at_5 >= 0),
                net_profit      INTEGER NOT NULL DEFAULT 0,
                current_streak  INTEGER NOT NULL DEFAULT 0 CHECK (current_streak >= 0),
                max_streak      INTEGER NOT NULL DEFAULT 0 CHECK (max_streak >= 0),
                last_game_id    INTEGER NOT NULL DEFAULT 0,
                updated_at      TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                CHECK (total_games = successes + failures),
                CHECK (successes = success_at_1 + success_at_2 + success_at_3 + success_at_4 + success_at_5),
                CHECK (max_streak >= current_streak),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 카드 대결 유저 대결 한 판. 수락하는 순간 서로 다른 4장과 결과가 정해져 DEALT로 저장되고,
            // 두 사람의 베팅 금액이 같은 트랜잭션에서 차감된다. 공개되면 REVEALED, 기술적 문제로 취소되면 VOIDED이다.
            // (PlayZone 대결의 card_duel_games와 별개의 테이블이라 기존 데이터에 영향이 없다)
            """
            CREATE TABLE IF NOT EXISTS card_pvp_games (
                id               INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id         INTEGER NOT NULL,
                challenger_id    INTEGER NOT NULL,
                opponent_id      INTEGER NOT NULL,
                challenger_card1 TEXT    NOT NULL,
                challenger_card2 TEXT    NOT NULL,
                opponent_card1   TEXT    NOT NULL,
                opponent_card2   TEXT    NOT NULL,
                outcome          TEXT    NOT NULL
                                 CHECK (outcome IN ('CHALLENGER_WIN', 'OPPONENT_WIN', 'DRAW')),
                bet_amount       INTEGER NOT NULL CHECK (bet_amount > 0),
                status           TEXT    NOT NULL CHECK (status IN ('DEALT', 'REVEALED', 'VOIDED')),
                dealt_at         INTEGER NOT NULL,
                revealed_at      INTEGER,
                CHECK (challenger_id <> opponent_id),
                FOREIGN KEY (guild_id, challenger_id) REFERENCES users (guild_id, user_id),
                FOREIGN KEY (guild_id, opponent_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 카드 유저 대결에 참가 중인 사용자. 한 사용자는 한 서버에서 진행 중인 유저 대결을 하나만 가진다.
            // (도전자와 상대 어느 쪽이든 같은 표로 막는다. 대결이 끝나면 행이 지워진다)
            """
            CREATE TABLE IF NOT EXISTS card_pvp_active_players (
                guild_id INTEGER NOT NULL,
                user_id  INTEGER NOT NULL,
                game_id  INTEGER NOT NULL REFERENCES card_pvp_games (id),
                PRIMARY KEY (guild_id, user_id)
            )
            """,
            // 서버별, 사용자별 카드 유저 대결 전적. PlayZone 대결 전적(card_duel_stats)과 따로 저장한다.
            """
            CREATE TABLE IF NOT EXISTS card_pvp_stats (
                guild_id    INTEGER NOT NULL,
                user_id     INTEGER NOT NULL,
                total_games INTEGER NOT NULL DEFAULT 0 CHECK (total_games >= 0),
                wins        INTEGER NOT NULL DEFAULT 0 CHECK (wins >= 0),
                losses      INTEGER NOT NULL DEFAULT 0 CHECK (losses >= 0),
                draws       INTEGER NOT NULL DEFAULT 0 CHECK (draws >= 0),
                updated_at  TEXT    NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY (guild_id, user_id),
                CHECK (total_games = wins + losses + draws),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 유저 간 송금 한 건. 송금이 성공한 경우에만 남는다(실패, 취소는 기록하지 않음).
            // transfer_date는 한국 시간 날짜(yyyy-MM-dd), created_at은 epoch 밀리초이다.
            // 하루 횟수, 같은 상대 횟수, 송금 간격은 이 테이블로 계산한다.
            """
            CREATE TABLE IF NOT EXISTS wallet_transfers (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id      INTEGER NOT NULL,
                sender_id     INTEGER NOT NULL,
                recipient_id  INTEGER NOT NULL,
                amount        INTEGER NOT NULL CHECK (amount > 0),
                fee           INTEGER NOT NULL CHECK (fee >= 0),
                transfer_date TEXT    NOT NULL,
                created_at    INTEGER NOT NULL,
                CHECK (sender_id <> recipient_id),
                FOREIGN KEY (guild_id, sender_id) REFERENCES users (guild_id, user_id),
                FOREIGN KEY (guild_id, recipient_id) REFERENCES users (guild_id, user_id)
            )
            """,
            """
            CREATE INDEX IF NOT EXISTS idx_wallet_transfers_sender
                ON wallet_transfers (guild_id, sender_id, transfer_date)
            """,
            // 주간 로또 회차. 회차를 만들 때의 규칙(가격, 번호 범위, 개수, 1인 한도, 상금표)을 함께 저장하므로
            // 나중에 규칙을 바꿔도 이미 만들어진 회차는 바뀌지 않는다. 시각은 epoch 밀리초이다.
            // 상태: OPEN(판매 중) → DRAWN(추첨, 지급 완료) / NO_SALES(판매 0장) / CANCELED(취소, 환불)
            """
            CREATE TABLE IF NOT EXISTS lotto_rounds (
                id              INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id        INTEGER NOT NULL REFERENCES guilds (guild_id),
                round_no        INTEGER NOT NULL CHECK (round_no > 0),
                status          TEXT    NOT NULL CHECK (status IN ('OPEN', 'DRAWN', 'NO_SALES', 'CANCELED')),
                close_at        INTEGER NOT NULL,
                draw_at         INTEGER NOT NULL,
                winning_numbers TEXT,
                ticket_price    INTEGER NOT NULL CHECK (ticket_price > 0),
                min_number      INTEGER NOT NULL,
                max_number      INTEGER NOT NULL,
                pick_count      INTEGER NOT NULL,
                max_tickets     INTEGER NOT NULL CHECK (max_tickets > 0),
                prize_1         INTEGER NOT NULL CHECK (prize_1 >= 0),
                prize_2         INTEGER NOT NULL CHECK (prize_2 >= 0),
                prize_3         INTEGER NOT NULL CHECK (prize_3 >= 0),
                prize_4         INTEGER NOT NULL CHECK (prize_4 >= 0),
                prize_5         INTEGER NOT NULL CHECK (prize_5 >= 0),
                drawn_at        INTEGER,
                created_at      INTEGER NOT NULL,
                UNIQUE (guild_id, round_no),
                CHECK (close_at <= draw_at)
            )
            """,
            // 서버당 판매 중(OPEN)인 회차는 하나만 있을 수 있다.
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_lotto_rounds_open
                ON lotto_rounds (guild_id) WHERE status = 'OPEN'
            """,
            // 로또 티켓 한 장. numbers는 오름차순으로 정렬한 번호 문자열("3,7,12,15,18,20")이다.
            // 같은 사용자는 같은 회차에 같은 조합을 두 번 살 수 없다. bonus_number는 나중 기능(상점)을 위한 칸이다.
            """
            CREATE TABLE IF NOT EXISTS lotto_tickets (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                round_id     INTEGER NOT NULL REFERENCES lotto_rounds (id),
                guild_id     INTEGER NOT NULL,
                user_id      INTEGER NOT NULL,
                numbers      TEXT    NOT NULL,
                match_count  INTEGER CHECK (match_count >= 0),
                prize_rank   INTEGER NOT NULL DEFAULT 0 CHECK (prize_rank BETWEEN 0 AND 5),
                payout       INTEGER NOT NULL DEFAULT 0 CHECK (payout >= 0),
                paid         INTEGER NOT NULL DEFAULT 0 CHECK (paid IN (0, 1)),
                bonus_number INTEGER,
                purchased_at INTEGER NOT NULL,
                UNIQUE (round_id, user_id, numbers),
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            """
            CREATE INDEX IF NOT EXISTS idx_lotto_tickets_user
                ON lotto_tickets (guild_id, user_id)
            """,
            // 상점 구매 기록. target_ticket_id는 로또 보너스처럼 티켓에 붙는 상품의 대상 티켓이다. (없으면 NULL)
            """
            CREATE TABLE IF NOT EXISTS shop_purchases (
                id               INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id         INTEGER NOT NULL,
                user_id          INTEGER NOT NULL,
                item_code        TEXT    NOT NULL,
                price            INTEGER NOT NULL CHECK (price >= 0),
                target_ticket_id INTEGER REFERENCES lotto_tickets (id),
                detail           TEXT,
                purchased_at     INTEGER NOT NULL,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """,
            // 같은 티켓에 로또 보너스 번호를 두 번 살 수 없다. (lotto_tickets.bonus_number의 조건부 UPDATE와 이중 보호)
            """
            CREATE UNIQUE INDEX IF NOT EXISTS idx_shop_purchases_lotto_bonus
                ON shop_purchases (target_ticket_id) WHERE item_code = 'LOTTO_BONUS'
            """,
            // 서버별 로또 설정 (추첨 공지 채널)
            """
            CREATE TABLE IF NOT EXISTS lotto_settings (
                guild_id            INTEGER PRIMARY KEY REFERENCES guilds (guild_id),
                announce_channel_id INTEGER,
                updated_at          TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """,
            // 서버별, 게임별 랭킹 조회를 빠르게 하기 위한 색인
            """
            CREATE INDEX IF NOT EXISTS idx_game_scores_ranking
                ON game_scores (guild_id, game_type, score DESC)
            """
    );

    private final DatabaseManager databaseManager;

    public DatabaseInitializer(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * 테이블을 만든다. 전체가 하나의 트랜잭션이므로, 중간에 실패하면 모두 취소된다.
     *
     * @throws SQLException 연결 또는 테이블 생성에 실패했을 때
     */
    public void initialize() throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String sql : SCHEMA) {
                    statement.execute(sql);
                }
                SchemaMigrations.addMissingColumns(connection);
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
        log.info("데이터베이스 준비 완료: {}", databaseManager.getDatabasePath());
    }
}
