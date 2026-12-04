package com.playzone.service;

import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRankEntry;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.repository.HorseRaceRepository;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * AI 대결 경마의 규칙을 담당하는 클래스.
 *
 * - AI는 사용자가 고른 말의 반대 말을 고른다.
 * - 경주 결과는 HorseRaceEngine이 두 말에 같은 규칙으로 계산한다. (어느 말도 유리하지 않다)
 * - 사용자가 고른 말이 우승하면 사용자 승리, 아니면 AI 승리로 전적에 기록한다.
 *
 * 이번 단계에서는 경제 시스템(지갑)과 연결하지 않는다. 잔액을 바꾸거나 걸고 잃는 기능이 없다.
 */
public class HorseRaceService {

    private final HorseRaceRepository repository;
    private final HorseRaceEngine engine = new HorseRaceEngine();
    private final Supplier<RandomGenerator> randomSupplier;

    public HorseRaceService(HorseRaceRepository repository) {
        this(repository, () -> ThreadLocalRandom.current());
    }

    /** 테스트에서 난수를 고정할 수 있도록 난수 공급자를 받는다. */
    public HorseRaceService(HorseRaceRepository repository,
                            Supplier<RandomGenerator> randomSupplier) {
        this.repository = repository;
        this.randomSupplier = randomSupplier;
    }

    /** AI가 고르는 말. 항상 사용자가 고른 말의 반대 말이다. */
    public Horse chooseAiHorse(Horse userHorse) {
        return userHorse.opposite();
    }

    /** 사용자가 말을 고르면 AI의 말을 정하고 경주 전체를 계산해서 대결을 만든다. */
    public RaceMatch createMatch(Horse userHorse) {
        List<RaceFrame> frames = engine.simulate(randomSupplier.get());
        return new RaceMatch(userHorse, chooseAiHorse(userHorse), frames);
    }

    /**
     * 사용자와 PlayZone의 경주 결과를 전적(PlayZone 대결)에 기록한다.
     *
     * @return 반영 직후의 PlayZone 대결 전적
     */
    public HorseRaceRecord recordResult(long guildId, String guildName,
                                        long userId, String username, String displayName,
                                        RaceMatch match) throws SQLException {
        return repository.recordResult(guildId, guildName,
                new RacePlayer(userId, username, displayName),
                RaceType.VS_PLAYZONE, match.userWon());
    }

    /** 이 서버에서 해당 사용자의 총 전적(모든 유형 합산). 기록이 없으면 모두 0이다. */
    public HorseRaceRecord getRecord(long guildId, long userId) throws SQLException {
        return getRecordsByType(guildId, userId).values().stream()
                .reduce(HorseRaceRecord.empty(), HorseRaceRecord::plus);
    }

    /** 이 서버에서 해당 사용자의 유형별 전적. 기록이 없는 유형은 모두 0이다. */
    public Map<RaceType, HorseRaceRecord> getRecordsByType(long guildId, long userId)
            throws SQLException {
        return repository.findRecords(guildId, userId);
    }

    /**
     * 이 서버의 경마 랭킹을 최대 limit줄 반환한다.
     * 승수가 많을수록 앞이고, 같으면 승률이 높을수록 앞이며, 둘 다 같으면 같은 순위이다.
     *
     * @param type 특정 유형만 집계하려면 그 유형, 모든 유형을 합산하려면 null
     */
    public List<HorseRaceRankEntry> getRanking(long guildId, RaceType type, int limit)
            throws SQLException {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit은 1 이상이어야 합니다: " + limit);
        }
        return repository.findRanking(guildId, type, limit);
    }
}
