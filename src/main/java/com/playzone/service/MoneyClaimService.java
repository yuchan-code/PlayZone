package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.MoneyClaimResult;
import com.playzone.repository.CooldownRepository;
import com.playzone.repository.UserRepository;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;

/**
 * /돈줘 규칙을 담당하는 클래스.
 *
 * - 보상: 1,000원
 * - 쿨타임: 10분 (서버별, 사용자별로 따로 적용되고 SQLite에 저장되어 재시작해도 유지된다)
 *
 * 참고: 출석(/출석)은 하루 1회, 10,000원이다. 이 클래스의 쿨타임과 완전히 별개이다.
 *
 * 쿨타임 확인과 보상 지급은 하나의 트랜잭션이다. 지급이 실패하면 쿨타임도 시작되지 않는다.
 */
public class MoneyClaimService {

    /** 한 번에 받는 금액(원) */
    public static final long REWARD_AMOUNT = 1_000;

    /** 다시 받을 수 있을 때까지의 쿨타임 */
    public static final Duration COOLDOWN = Duration.ofMinutes(10);

    /** user_cooldowns.action 에 저장되는 값 */
    public static final String COOLDOWN_ACTION = "MONEY_CLAIM";

    /** wallet_transactions.reason 에 저장되는 거래 사유 코드 */
    public static final String REWARD_REASON = "MONEY_CLAIM";

    private final CooldownRepository cooldownRepository;
    private final UserRepository userRepository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;

    /** 실제 현재 시각을 사용한다. */
    public MoneyClaimService(CooldownRepository cooldownRepository, UserRepository userRepository,
                             EconomyService economyService, DatabaseManager databaseManager) {
        this(cooldownRepository, userRepository, economyService, databaseManager,
                Clock.systemUTC());
    }

    /** 테스트에서 시각을 조절할 수 있도록 Clock을 받는다. */
    public MoneyClaimService(CooldownRepository cooldownRepository, UserRepository userRepository,
                             EconomyService economyService, DatabaseManager databaseManager,
                             Clock clock) {
        this.cooldownRepository = cooldownRepository;
        this.userRepository = userRepository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock;
    }

    /**
     * 보상을 받는다. 쿨타임이 끝났을 때만 1,000원을 지급하고 쿨타임을 새로 시작한다.
     *
     * @return 받았으면 지급 금액과 잔액, 쿨타임 중이면 남은 시간
     */
    public MoneyClaimResult claim(long guildId, String guildName,
                                  long userId, String username, String displayName)
            throws SQLException {
        long nowMillis = clock.millis();

        return databaseManager.executeInTransaction(connection -> {
            // 지갑과 쿨타임은 users를 참조하므로, 처음 쓰는 사용자도 먼저 등록한다.
            userRepository.ensureGuildAndUser(
                    connection, guildId, guildName, userId, username, displayName);

            boolean started = cooldownRepository.tryStart(connection, guildId, userId,
                    COOLDOWN_ACTION, nowMillis, COOLDOWN.toMillis());
            if (!started) {
                long availableAt = cooldownRepository.findAvailableAt(
                        connection, guildId, userId, COOLDOWN_ACTION);
                return MoneyClaimResult.onCooldown(Math.max(0, availableAt - nowMillis));
            }

            long balance = economyService.credit(
                    connection, guildId, userId, REWARD_AMOUNT, REWARD_REASON);
            return MoneyClaimResult.claimed(REWARD_AMOUNT, balance);
        });
    }
}
