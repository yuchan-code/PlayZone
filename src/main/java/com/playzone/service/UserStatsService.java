package com.playzone.service;

import com.playzone.model.CardDuelRecord;
import com.playzone.model.BalanceRankEntry;
import com.playzone.model.GameRecord;
import com.playzone.model.GameType;
import com.playzone.model.UserGameProfile;
import com.playzone.repository.BalanceRankingRepository;

import java.sql.SQLException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 통합 유저 프로필(/내정보)과 잔액 랭킹(/랭킹)을 담당하는 클래스.
 *
 * - /내정보의 게임별 전적은 기존 서비스(경마, 카드 대결, 카드21, 숫자 맞추기)의 전적 조회를 그대로 사용한다. (순수 승패만)
 *   카드 대결은 PlayZone 대결과 유저 대결을 합산한다. 최고 연승은 PlayZone 카드 대결에만 기록된다.
 * - /랭킹은 서버별 잔액(wallets)이 많은 순서이다.
 * - 모든 데이터는 서버별로 따로 계산한다.
 */
public class UserStatsService {

    /** 랭킹에 보여줄 최대 인원 */
    public static final int RANKING_SIZE = 10;

    private final HorseRaceService horseRaceService;
    private final CardDuelService cardDuelService;
    private final Card21Service card21Service;
    private final CardPvpService cardPvpService;
    private final NumberGuessService numberGuessService;
    private final BalanceRankingRepository rankingRepository;

    public UserStatsService(HorseRaceService horseRaceService, CardDuelService cardDuelService,
                            Card21Service card21Service, CardPvpService cardPvpService,
                            NumberGuessService numberGuessService, BalanceRankingRepository rankingRepository) {
        this.horseRaceService = horseRaceService;
        this.cardDuelService = cardDuelService;
        this.card21Service = card21Service;
        this.cardPvpService = cardPvpService;
        this.numberGuessService = numberGuessService;
        this.rankingRepository = rankingRepository;
    }

    /** 이 서버에서 해당 사용자의 게임별 전적과 카드 대결 최대 연승 */
    public UserGameProfile getProfile(long guildId, long userId) throws SQLException {
        CardDuelRecord cardDuel = cardDuelService.getRecord(guildId, userId);
        Map<GameType, GameRecord> records = new EnumMap<>(GameType.class);
        records.put(GameType.HORSE_RACE, GameRecord.of(horseRaceService.getRecord(guildId, userId)));
        // 카드 대결은 PlayZone 대결과 유저 대결을 합산한다. (경마도 두 유형을 합산한다)
        records.put(GameType.CARD_DUEL, GameRecord.of(cardDuel)
                .plus(GameRecord.of(cardPvpService.getRecord(guildId, userId))));
        records.put(GameType.CARD21, GameRecord.of(card21Service.getRecord(guildId, userId)));
        records.put(GameType.NUMBER_GUESS, GameRecord.of(numberGuessService.getRecord(guildId, userId)));
        return new UserGameProfile(records, cardDuel.maxWinStreak());
    }

    /** 이 서버의 잔액 랭킹 TOP 10 (잔액이 많은 순서, 잔액 0은 제외) */
    public List<BalanceRankEntry> getRanking(long guildId) throws SQLException {
        return rankingRepository.findRanking(guildId, RANKING_SIZE);
    }

    /** 잔액 랭킹에서 해당 사용자의 순위. 잔액이 없으면 비어 있다. */
    public Optional<BalanceRankEntry> getUserRank(long guildId, long userId) throws SQLException {
        return rankingRepository.findUserRank(guildId, userId);
    }
}
