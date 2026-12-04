package com.playzone.command;

import com.playzone.Card21TestSupport;
import com.playzone.RaceTestSupport;
import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.BalanceRankEntry;
import com.playzone.model.BetPreview;
import com.playzone.model.BetSettlement;
import com.playzone.model.BetStatus;
import com.playzone.model.Card;
import com.playzone.model.Card21BetResult;
import com.playzone.model.Card21Record;
import com.playzone.model.CardDuelBetResult;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.CardPvpGame;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;
import com.playzone.model.CheckInResult;
import com.playzone.model.GameRecord;
import com.playzone.model.GameType;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRankEntry;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;
import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.NumberGuessRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.model.UserGameProfile;
import com.playzone.service.Card21Game;
import com.playzone.service.HorseRaceEngine;
import com.playzone.service.LottoConfig;
import com.playzone.service.LottoService;
import com.playzone.service.ShopCatalog;
import com.playzone.service.ShopService;
import com.playzone.service.TransferPolicy;
import com.playzone.service.TransferService;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 모든 화면(Embed, 버튼, 안내 문구)에 이모지가 없는지 검증한다.
 *
 * 예외(유지): 카드 문양(♠ ♥ ♦ ♣ + 변형 선택자)과 경마 트랙 그래픽(⬜ ⬛ 🚩 🐎 🟫 🏁)은 게임 화면 자체라서 허용한다.
 */
class EmojiFreeScreenTest {

    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/0.png";
    private static final List<Integer> SUITS = List.of(0x2660, 0x2665, 0x2666, 0x2663);
    private static final List<Integer> TRACK = List.of(0x2B1C, 0x2B1B, 0x1F6A9, 0x1F40E, 0x1F7EB, 0x1F3C1);

    private static boolean emojiRange(int c) {
        return (0x1F000 <= c && c <= 0x1FFFF) || (0x2600 <= c && c <= 0x27BF) || (0x2B00 <= c && c <= 0x2BFF)
                || (0x2300 <= c && c <= 0x23FF) || c == 0xFE0F || c == 0x200D || c == 0x21A9;
    }

    /** 허용하지 않는 이모지 문자 목록. allowGame이면 카드 문양과 경마 트랙은 허용한다. */
    static List<String> forbidden(String text, boolean allowGame) {
        List<String> found = new ArrayList<>();
        int[] cps = text.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) {
            int c = cps[i];
            if (!emojiRange(c)) {
                continue;
            }
            if (allowGame && (SUITS.contains(c) || TRACK.contains(c))) {
                continue;
            }
            if (allowGame && c == 0xFE0F && i > 0 && SUITS.contains(cps[i - 1])) {
                continue;   // 카드 문양 뒤의 변형 선택자
            }
            found.add(new String(Character.toChars(c)) + " (U+" + Integer.toHexString(c).toUpperCase() + ")");
        }
        return found;
    }

    private final List<String> problems = new ArrayList<>();

    private void check(String where, MessageEmbed embed) {
        check(where, embed.toData().toString());
    }

    private void check(String where, String text) {
        List<String> bad = forbidden(text, true);
        if (!bad.isEmpty()) {
            problems.add(where + ": " + bad);
        }
    }

    private void check(String where, List<ActionRow> rows) {
        for (ActionRow row : rows) {
            for (Button button : row.getButtons()) {
                check(where + " 버튼 라벨", button.getLabel());
                assertNull(button.getEmoji(), where + " 버튼에 이모지가 있습니다: " + button.getLabel());
            }
        }
    }

    // ===== 대표 화면 =====

    @Test
    void 모든_화면과_버튼에_이모지가_없다_카드_문양과_경마_트랙만_예외() {
        RacePlayer player = new RacePlayer(1L, "u", "민수");
        BetPreview preview = new BetPreview(BetPreview.Status.OK, 10_000, 50_000);

        // 출석, 경제, 도움말, 프로필
        CheckInResult checkIn = new CheckInResult(true, LocalDate.of(2026, 11, 30), 3, 10_000, 30_000);
        check("출석 완료", AttendanceEmbedFactory.success("민수", checkIn));
        check("이미 출석", AttendanceEmbedFactory.alreadyCheckedIn("민수", checkIn));
        check("출석 기록", AttendanceEmbedFactory.summary("민수",
                new AttendanceSummary(3, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30))));
        check("출석 기록 없음", AttendanceEmbedFactory.noRecord("민수"));
        check("출석 랭킹", AttendanceEmbedFactory.ranking("서버", List.of(new AttendanceRankEntry(1, 1, "가", 5),
                new AttendanceRankEntry(2, 2, "나", 4), new AttendanceRankEntry(3, 3, "다", 3),
                new AttendanceRankEntry(4, 4, "라", 2))));
        check("잔액", EconomyEmbedFactory.balance("민수", AVATAR, 1_000));
        check("돈줘", EconomyEmbedFactory.moneyClaimed("민수", AVATAR, 1_000, 11_000, "10분"));
        check("돈줘 대기", EconomyEmbedFactory.moneyCooldown("민수", AVATAR, "9분 59초"));
        check("도움말", HelpEmbedFactory.overview());
        for (HelpCatalog.Category category : HelpCatalog.Category.values()) {
            check("도움말 " + category.title(), HelpEmbedFactory.detail(category));
        }
        check("도움말 메뉴", HelpScreenTest.menuText(HelpEmbedFactory.menu(1)));
        check("프로필", ProfileEmbedFactory.create("민수", "minsu", AVATAR, 3, 2));

        // 경마 (PlayZone 대결)
        RaceMatch match = RaceTestSupport.match(Horse.WHITE, Horse.WHITE);
        BetSettlement won = new BetSettlement(1, BetStatus.WON, 10_000, 20_000, 60_000);
        check("경마 선택", HorseRaceEmbedFactory.selection("민수", preview));
        check("경마 선택", List.of(HorseRaceEmbedFactory.selectionRow(1, 999, 10_000)));
        check("경마 만료", HorseRaceEmbedFactory.expired());
        for (RaceFrame frame : match.frames()) {
            check("경마 진행", HorseRaceEmbedFactory.raceFrame("민수", match, frame, 10_000));
        }
        check("경마 승리", HorseRaceEmbedFactory.raceResult("민수", match, new HorseRaceRecord(3, 2, 1), 10_000, won));
        check("경마 패배", HorseRaceEmbedFactory.raceResult("민수", RaceTestSupport.match(Horse.WHITE, Horse.BLACK),
                null, 10_000, new BetSettlement(1, BetStatus.LOST, 10_000, 0, 40_000)));
        check("경마 환불", HorseRaceEmbedFactory.raceResult("민수", match, null, 10_000,
                new BetSettlement(1, BetStatus.REFUNDED, 10_000, 10_000, 50_000)));
        check("경마 정산 오류", HorseRaceEmbedFactory.raceResult("민수", match, null, 10_000, null));
        check("경마 전적", HorseRaceEmbedFactory.record("민수", AVATAR, Map.of(RaceType.VS_PLAYZONE, new HorseRaceRecord(3, 2, 1))));
        check("경마 랭킹", HorseRaceEmbedFactory.ranking("서버", null, List.of(new HorseRaceRankEntry(1, 1, "가", 4, 3, 1),
                new HorseRaceRankEntry(2, 2, "나", 4, 2, 2), new HorseRaceRankEntry(3, 3, "다", 2, 1, 1),
                new HorseRaceRankEntry(4, 4, "라", 2, 0, 2))));

        // 경마 유저 대결
        check("경마 초대", HorseDuelEmbedFactory.invite("민수", "지민", 10_000));
        check("경마 초대", List.of(HorseDuelEmbedFactory.inviteRow(7)));
        check("경마 초대 종료", HorseDuelEmbedFactory.inviteClosed("초대가 만료되었습니다."));
        check("경마 대결 선택", HorseDuelEmbedFactory.selection("민수", "지민", 10_000, Horse.WHITE, null));
        check("경마 대결 선택", List.of(HorseDuelEmbedFactory.selectionRow(7, Horse.WHITE, null)));
        check("경마 대결 취소", HorseDuelEmbedFactory.selectionCanceled("시간이 지났습니다.", 10_000));
        check("경마 대결 진행", HorseDuelEmbedFactory.raceFrame("민수", "지민", match, match.frames().get(1), 10_000));
        check("경마 대결 결과", HorseDuelEmbedFactory.raceResult("민수", "지민", match, 10_000,
                List.of(won, new BetSettlement(2, BetStatus.LOST, 10_000, 0, 40_000)),
                List.of(new HorseRaceRecord(1, 1, 0), new HorseRaceRecord(1, 0, 1))));
        check("경마 대결 정산 오류", HorseDuelEmbedFactory.raceResult("민수", "지민", match, 10_000, null, null));

        // 카드 대결 (PlayZone, 유저 대결)
        Card q = new Card(CardRank.QUEEN, CardSuit.HEART);
        Card four = new Card(CardRank.FOUR, CardSuit.SPADE);
        Card eight = new Card(CardRank.EIGHT, CardSuit.CLUB);
        Card king = new Card(CardRank.KING, CardSuit.DIAMOND);
        for (CardDuelOutcome outcome : CardDuelOutcome.values()) {
            CardDuelGame game = new CardDuelGame(1, 1, 1, new CardDuelHand(q, four), new CardDuelHand(eight, king), outcome,
                    CardDuelGame.Status.DEALT, CardDuelGame.RewardStatus.NONE, 0, 0, 0, 10_000,
                    CardDuelGame.BetStatus.HELD, 0, false);
            check("카드 대결 진행", CardDuelEmbedFactory.inProgress("민수", game));
            for (CardDuelGame.BetStatus status : List.of(CardDuelGame.BetStatus.WON, CardDuelGame.BetStatus.LOST,
                    CardDuelGame.BetStatus.REFUNDED)) {
                check("카드 대결 결과", CardDuelEmbedFactory.result("민수", game,
                        new CardDuelBetResult(10_000, status, 20_000, 60_000), new CardDuelRecord(1, 1, 0, 0, 1, 1)));
            }
        }
        check("카드 대결 안내", CardDuelEmbedFactory.intro(preview));
        check("카드 대결 시작", List.of(CardDuelEmbedFactory.startRow(1, 999, 10_000)));
        check("카드 대결 공개", List.of(CardDuelEmbedFactory.revealRow(1, 1)));
        check("카드 대결 만료", CardDuelEmbedFactory.expired());
        check("카드 전적", CardDuelEmbedFactory.record("민수", AVATAR, new CardDuelRecord(3, 2, 1, 0, 2, 2),
                new CardDuelRecord(2, 1, 1, 0, 0, 0)));
        for (CardPvpGame.Outcome outcome : CardPvpGame.Outcome.values()) {
            CardPvpGame pvp = new CardPvpGame(1, 1, 1, 2, new CardDuelHand(q, four), new CardDuelHand(eight, king), outcome,
                    10_000, CardPvpGame.Status.REVEALED, 0);
            check("카드 유저 대결 결과", CardPvpEmbedFactory.result("민수", "지민", pvp, 30_000, 10_000,
                    new CardDuelRecord(1, 1, 0, 0, 0, 0), new CardDuelRecord(1, 0, 1, 0, 0, 0)));
            check("카드 유저 대결 진행", CardPvpEmbedFactory.inProgress("민수", "지민", pvp));
        }
        check("카드 유저 대결 초대", CardPvpEmbedFactory.invite("민수", "지민", 10_000));
        check("카드 유저 대결 공개", List.of(CardPvpEmbedFactory.revealRow(1)));
        check("카드 유저 대결 취소", CardPvpEmbedFactory.voided(10_000));

        // 21점 카드게임
        Card21Game running = new Card21Game(7, 1, "서버", player, Card21TestSupport.deck("10S", "9H", "5D", "KC"), 0, 1, 10_000);
        check("카드21 안내", Card21EmbedFactory.intro(preview));
        check("카드21 시작", List.of(Card21EmbedFactory.startRow(1, 999, 10_000)));
        check("카드21 만료", Card21EmbedFactory.expired());
        check("카드21 진행", Card21EmbedFactory.game("민수", running.view()));
        check("카드21 진행", List.of(Card21EmbedFactory.buttons(running.view())));
        running.stand();
        for (BetStatus status : List.of(BetStatus.WON, BetStatus.LOST, BetStatus.REFUNDED)) {
            check("카드21 결과", Card21EmbedFactory.game("민수", running.view(), new Card21Record(1, 1, 0, 0),
                    new Card21BetResult(10_000, status, 20_000, 60_000)));
        }
        Card21Game natural = new Card21Game(8, 1, "서버", player, Card21TestSupport.deck("AS", "9H", "KD", "5C"), 0, 1, 10_000);
        check("카드21 21점 완성", Card21EmbedFactory.game("민수", natural.view(), new Card21Record(1, 1, 0, 0),
                new Card21BetResult(10_000, BetStatus.REFUNDED, 10_000, -1)));

        // 숫자 맞추기
        NumberGuessGame active = new NumberGuessGame(7, 1, 1, 1_000, 3_000, 9, List.of(7, 2),
                NumberGuessGame.Status.ACTIVE, 0, 0, 0, 0);
        NumberGuessGame success = new NumberGuessGame(7, 1, 1, 1_000, 3_000, 9, List.of(7, 9),
                NumberGuessGame.Status.SUCCESS, 2, 6_000, 0, 0);
        NumberGuessGame failed = new NumberGuessGame(7, 1, 1, 1_000, 3_000, 9, List.of(1, 2, 3, 4, 5),
                NumberGuessGame.Status.FAILED, 0, 0, 0, 0);
        NumberGuessRecord numberRecord = new NumberGuessRecord(2, 1, 1, List.of(0L, 1L, 0L, 0L, 0L), 0, 0, 1);
        check("숫자 안내", NumberGuessEmbedFactory.intro(new NumberGuessPreview(NumberGuessPreview.Status.OK, 1_000, 3_000, 10_000, 3_333)));
        check("숫자 시작", List.of(NumberGuessEmbedFactory.startRow(1, 999, 1_000)));
        check("숫자 만료", NumberGuessEmbedFactory.expired());
        check("숫자 진행", NumberGuessEmbedFactory.inProgress("민수", active));
        check("숫자 버튼", NumberGuessEmbedFactory.numberRows(active));
        check("숫자 성공", NumberGuessEmbedFactory.result("민수", success, 13_000, numberRecord));
        check("숫자 실패", NumberGuessEmbedFactory.result("민수", failed, -1, null));
        check("숫자 취소", NumberGuessEmbedFactory.voided(active));
        check("숫자 전적", NumberGuessEmbedFactory.record("민수", AVATAR, numberRecord));
        check("숫자 전적 없음", NumberGuessEmbedFactory.record("민수", AVATAR, NumberGuessRecord.empty()));

        // 송금
        TransferPolicy policy = TransferPolicy.DEFAULT;
        TransferService.Check ok = new TransferService.Check(TransferService.Status.OK, 10_000, 1_000, 50_000, 3, 5, 0, 7);
        check("송금 확인", TransferEmbedFactory.confirm("지민", ok, policy));
        check("송금 확인", List.of(TransferEmbedFactory.confirmRow(7)));
        check("송금 완료", TransferEmbedFactory.result("지민", ok));
        check("송금 실패", TransferEmbedFactory.failed("이유"));
        check("송금 취소", TransferEmbedFactory.canceled());
        check("송금 만료", TransferEmbedFactory.expired());
        for (TransferService.Status status : TransferService.Status.values()) {
            check("송금 안내 " + status, TransferEmbedFactory.reason(
                    new TransferService.Check(status, 1_000, 100, 500, 0, 2, 1_000, 0), policy));
        }

        // 로또
        LottoRound open = new LottoRound(1, 1, 3, LottoRound.Status.OPEN, 0, 60_000, null, LottoConfig.DEFAULT);
        LottoRound drawn = new LottoRound(1, 1, 3, LottoRound.Status.DRAWN, 0, 0,
                LottoNumbers.parse("1 2 3 4 5 6", LottoConfig.DEFAULT), LottoConfig.DEFAULT);
        LottoTicket bonusTicket = new LottoTicket(1, 1, 3, 1, LottoNumbers.parse("1 2 3 4 5 7", LottoConfig.DEFAULT),
                6, 1, 77_770_000, true, 6, true);
        LottoService.Purchase purchase = new LottoService.Purchase(LottoService.PurchaseStatus.OK, "", open,
                List.of(LottoNumbers.parse("3 7 12 15 18 20", LottoConfig.DEFAULT)), 50_000, 1);
        LottoService.DrawResult result = new LottoService.DrawResult(drawn, new long[]{0, 1, 0, 0, 0, 0},
                List.of("가"), List.of(), 1, 10_000, 77_770_000, open, 1);
        check("로또 구매 확인", LottoEmbedFactory.confirm(purchase));
        check("로또 구매 확인", List.of(LottoEmbedFactory.confirmRow(7)));
        check("로또 구매 완료", LottoEmbedFactory.purchased(purchase));
        check("로또 실패", LottoEmbedFactory.failed("이유"));
        check("로또 취소", LottoEmbedFactory.canceled());
        check("로또 만료", LottoEmbedFactory.expired());
        check("로또", LottoEmbedFactory.status(new LottoService.RoundStatus(open, 1, List.of(bonusTicket)), 0));
        check("내로또", LottoEmbedFactory.myLotto("민수", new LottoService.MyLotto(open, List.of(bonusTicket),
                List.of(bonusTicket), 10_000, 77_770_000)));
        check("로또결과", LottoEmbedFactory.result(Optional.of(result)));
        check("로또결과 없음", LottoEmbedFactory.result(Optional.empty()));
        check("로또 공지", LottoEmbedFactory.announcement(result));
        check("로또 공지 판매 0장", LottoEmbedFactory.announcement(new LottoService.DrawResult(
                new LottoRound(1, 1, 3, LottoRound.Status.NO_SALES, 0, 0, null, LottoConfig.DEFAULT),
                new long[6], List.of(), List.of(), 0, 0, 0, open, 0)));
        check("로또 설정 채널 안내", LottoEmbedFactory.channelConfigured());
        check("로또 설정 성공", LottoEmbedFactory.settingsSaved(1, true));
        check("로또 설정 실패", LottoEmbedFactory.settingsSaved(1, false));
        for (LottoService.PurchaseStatus status : LottoService.PurchaseStatus.values()) {
            check("로또 안내 " + status, LottoEmbedFactory.reason(new LottoService.Purchase(status, "", open,
                    purchase.picks(), 0, 0)));
        }

        // 상점
        List<ShopCatalog.ShopItem> items = ShopCatalog.items(LottoConfig.DEFAULT);
        ShopService.BonusPurchase bonus = new ShopService.BonusPurchase(ShopService.Status.OK, "", bonusTicket, 9,
                50_000, 80_000);
        check("상점", ShopEmbedFactory.shop(items, 100_000));
        check("상점", ShopEmbedFactory.buyButtons(items, 1));
        check("상점 티켓 선택", ShopEmbedFactory.chooseTicket());
        check("상점 번호 방법", ShopEmbedFactory.chooseNumberMethod(bonusTicket));
        check("상점 번호 방법", List.of(ShopEmbedFactory.numberMethodRow(1, 1)));
        check("상점 확인", ShopEmbedFactory.confirm(bonus, items.get(0)));
        check("상점 확인", List.of(ShopEmbedFactory.confirmRow(7)));
        check("상점 완료", ShopEmbedFactory.purchased(bonus));
        check("상점 티켓 없음", ShopEmbedFactory.noEligibleTicket());
        for (ShopService.Status status : ShopService.Status.values()) {
            check("상점 안내 " + status, ShopEmbedFactory.reason(new ShopService.BonusPurchase(status, "", bonusTicket,
                    9, 50_000, 0)));
        }

        // 내정보, 부자 랭킹, 베팅 공통 문구
        check("내정보", UserStatsEmbedFactory.profile("민수", AVATAR, new UserGameProfile(Map.of(
                GameType.HORSE_RACE, new GameRecord(5, 3, 2, 0), GameType.NUMBER_GUESS, new GameRecord(1, 1, 0, 0)), 2)));
        check("내정보 없음", UserStatsEmbedFactory.profile("민수", AVATAR, new UserGameProfile(Map.of(), 0)));
        List<BalanceRankEntry> rich = List.of(new BalanceRankEntry(1, 1, "가", 50_000), new BalanceRankEntry(2, 2, "나", 30_000),
                new BalanceRankEntry(3, 3, "다", 12_500), new BalanceRankEntry(4, 4, "라", 1_000));
        check("랭킹", UserStatsEmbedFactory.ranking("서버", rich, Optional.of(rich.get(3))));
        check("베팅 안내", BetMessages.betRequired("경마", "베팅", 1_000) + BetMessages.insufficientFunds(500, 1_000, 1_000)
                + BetMessages.amountTooLow(1_000, 999) + BetMessages.requiredRule(1_000));

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void 경주_이벤트_문구에는_이모지가_전혀_없다() {
        HorseRaceEngine engine = new HorseRaceEngine();
        for (int seed = 0; seed < 300; seed++) {
            for (RaceFrame frame : engine.simulate(new Random(seed))) {
                for (String event : frame.events()) {
                    assertEquals(List.of(), forbidden(event, false), event);
                }
            }
        }
    }

    @Test
    void 카드_문양과_경마_트랙은_유지된다() {
        assertEquals("**Q** ♥️", CardDuelEmbedFactory.face(new Card(CardRank.QUEEN, CardSuit.HEART)));
        String track = HorseRaceEmbedFactory.trackLine(Horse.WHITE, 50);
        assertTrue(track.startsWith("🚩") && track.contains("🐎") && track.endsWith("🏁"), track);
        assertTrue(forbidden(track + CardSuit.SPADE.emoji(), true).isEmpty());
        assertEquals(2, forbidden("🎉✅", true).size());   // 다른 이모지는 잡아낸다
    }

    /**
     * 소스 코드의 화면 문자열(Listener의 응답, 봇 상태 메시지 포함)에도 이모지가 없다.
     * 주석은 화면에 나오지 않으므로 제외하고, 카드 문양과 경마 트랙만 허용한다.
     */
    @Test
    void 소스_코드의_문자열에_이모지가_없다() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i).strip();
                    if (line.startsWith("*") || line.startsWith("//") || line.startsWith("/*")) {
                        continue;
                    }
                    List<String> bad = forbidden(line, true);
                    if (!bad.isEmpty()) {
                        found.add(file.getFileName() + ":" + (i + 1) + " " + bad);
                    }
                }
            }
        }
        assertTrue(found.isEmpty(), String.join("\n", found));
    }
}
