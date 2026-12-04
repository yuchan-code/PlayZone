package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.service.AttendanceService;
import com.playzone.service.Card21Service;
import com.playzone.service.CardDuelService;
import com.playzone.service.DuelInviteRegistry;
import com.playzone.service.HorseBettingService;
import com.playzone.service.LottoConfig;
import com.playzone.service.MoneyClaimService;
import com.playzone.service.NumberGuessRules;
import com.playzone.service.NumberGuessService;
import com.playzone.service.PendingLottoPurchases;
import com.playzone.service.PendingTransfers;
import com.playzone.service.ShopCatalog;
import com.playzone.service.TransferPolicy;
import com.playzone.util.MoneyFormatter;
import com.playzone.util.TimeFormatter;

import java.util.ArrayList;
import java.util.List;

/**
 * /도움말에 보여줄 내용의 원본. 카테고리, 명령어 이름, 사용법, 한 줄 설명, 주요 규칙을 이 한 곳에 모은다.
 *
 * - 명령어 이름은 CommandNames 상수를 쓰므로 이름이 바뀌면 도움말도 따라 바뀐다.
 * - usage는 일반 텍스트 사용법("/경마 베팅:금액")이다. 화면에서는 명령어 부분만 멘션으로 바꾸고
 *   옵션 부분(options())은 코드 글자로 보여준다. (멘션은 코드 글자 안에서 동작하지 않는다)
 * - 금액, 한도, 시간은 각 기능의 상수(Service, Policy, Config)에서 가져오므로 코드와 화면이 어긋나지 않는다.
 * - 등록된 모든 명령어(SlashCommandRegistrar.commandDefinitions)가 여기에 있어야 한다. (테스트로 확인)
 */
public final class HelpCatalog {

    /** 도움말 카테고리 */
    public enum Category {
        BASIC("basic", "기본"),
        ECONOMY("economy", "출석과 재화"),
        PROFILE("profile", "프로필과 기록"),
        GAME("game", "게임"),
        LOTTO_SHOP("lotto", "로또와 상점");

        private final String key;
        private final String title;

        Category(String key, String title) {
            this.key = key;
            this.title = title;
        }

        /** Select Menu 값 */
        public String key() {
            return key;
        }

        public String title() {
            return title;
        }

        public static Category fromKey(String key) {
            for (Category category : values()) {
                if (category.key.equals(key)) {
                    return category;
                }
            }
            return null;
        }
    }

    /**
     * 명령어 하나의 도움말.
     *
     * @param command   명령어 이름 (앞의 / 없이)
     * @param usage     사용법 (예: "/경마 베팅:금액 [상대:@유저]")
     * @param summary   한 줄 설명
     * @param rules     주요 규칙 (자세히 보기 화면)
     * @param adminOnly 관리자 전용이면 true
     */
    public record Entry(Category category, String command, String usage, String summary, List<String> rules,
                        boolean adminOnly) {

        public Entry {
            rules = List.copyOf(rules);
        }

        /** 사용법에서 명령어 이름 뒤의 옵션 부분 (예: "베팅:금액 [상대:@유저]"). 옵션이 없으면 빈 문자열 */
        public String options() {
            String prefix = "/" + command;
            return usage.startsWith(prefix) ? usage.substring(prefix.length()).trim() : "";
        }
    }

    private HelpCatalog() {
    }

    /** 모든 명령어의 도움말 (카테고리 순서, 카테고리 안에서는 자주 쓰는 순서) */
    public static List<Entry> entries() {
        List<Entry> list = new ArrayList<>();
        String min = MoneyFormatter.format(HorseBettingService.MIN_BET);
        String invite = DuelInviteRegistry.INVITE_TIMEOUT.toSeconds() + "초";

        // 기본
        list.add(entry(Category.BASIC, CommandNames.PING, "/" + CommandNames.PING,
                "봇이 정상적으로 응답하는지 확인합니다."));
        list.add(entry(Category.BASIC, CommandNames.HELP, "/" + CommandNames.HELP,
                "모든 명령어와 규칙을 확인합니다. (본인에게만 보입니다)"));

        // 출석과 재화
        list.add(entry(Category.ECONOMY, CommandNames.ATTENDANCE, "/" + CommandNames.ATTENDANCE,
                "하루 한 번 출석하고 " + MoneyFormatter.format(AttendanceService.ATTENDANCE_REWARD_AMOUNT) + "을 받습니다.",
                "하루는 한국 시간 자정에 바뀝니다.",
                "출석 보상: " + MoneyFormatter.format(AttendanceService.ATTENDANCE_REWARD_AMOUNT)));
        list.add(entry(Category.ECONOMY, CommandNames.ATTENDANCE_INFO, "/" + CommandNames.ATTENDANCE_INFO,
                "내 출석 횟수와 기록을 확인합니다."));
        list.add(entry(Category.ECONOMY, CommandNames.ATTENDANCE_RANKING, "/" + CommandNames.ATTENDANCE_RANKING,
                "이 서버의 출석 랭킹을 확인합니다."));
        list.add(entry(Category.ECONOMY, CommandNames.BALANCE, "/" + CommandNames.BALANCE,
                "내 보유 금액을 확인합니다."));
        list.add(entry(Category.ECONOMY, CommandNames.MONEY_CLAIM, "/" + CommandNames.MONEY_CLAIM,
                TimeFormatter.formatDuration(MoneyClaimService.COOLDOWN.toMillis()) + "마다 "
                        + MoneyFormatter.format(MoneyClaimService.REWARD_AMOUNT) + "을 받습니다."));
        TransferPolicy transfer = TransferPolicy.DEFAULT;
        list.add(entry(Category.ECONOMY, CommandNames.TRANSFER,
                "/" + CommandNames.TRANSFER + " " + CommandNames.TRANSFER_OPTION_TARGET + ":@유저 "
                        + CommandNames.TRANSFER_OPTION_AMOUNT + ":금액",
                "같은 서버의 사용자에게 돈을 보냅니다.",
                "최소 송금액 " + MoneyFormatter.format(transfer.minAmount()) + ", 상한 없음",
                "수수료: 금액의 " + transfer.feePercent() + "%(올림, 최소 " + MoneyFormatter.format(transfer.minFee())
                        + "). 보내는 사람이 추가로 내고 사라집니다.",
                "하루 " + transfer.dailyLimit() + "회(한국 시간 자정에 초기화), 같은 사람에게 하루 "
                        + transfer.perRecipientDailyLimit() + "회, 송금 간격 "
                        + TimeFormatter.formatDuration(transfer.minInterval().toMillis()),
                "보내려면 이 서버에서 " + transfer.requiredAttendanceDays() + "일 이상 출석해야 합니다. (받는 사람은 조건 없음)",
                "자기 자신과 봇에게는 보낼 수 없습니다. 확인 버튼은 "
                        + PendingTransfers.CONFIRM_TIMEOUT.toSeconds() + "초 동안 유효합니다."));

        // 프로필과 기록
        list.add(entry(Category.PROFILE, CommandNames.PROFILE,
                "/" + CommandNames.PROFILE + " [" + CommandNames.PROFILE_OPTION_USER + ":@유저]",
                "프로필(출석 횟수, 연속 출석)을 확인합니다. 사용자를 생략하면 내 프로필입니다."));
        list.add(entry(Category.PROFILE, CommandNames.MY_INFO, "/" + CommandNames.MY_INFO,
                "이 서버에서의 내 게임 기록 전체(경마, 카드 대결, 카드21, 숫자 맞추기)를 확인합니다."));
        list.add(entry(Category.PROFILE, CommandNames.RANKING, "/" + CommandNames.RANKING,
                "이 서버의 보유 금액 랭킹 TOP 10을 확인합니다."));

        // 게임
        list.add(entry(Category.GAME, CommandNames.HORSE_RACE,
                "/" + CommandNames.HORSE_RACE + " " + CommandNames.HORSE_OPTION_BET + ":금액 ["
                        + CommandNames.OPTION_OPPONENT + ":@유저]",
                "말 한 마리를 골라 경주에 베팅합니다.",
                "베팅은 필수입니다. 최소 " + min + ", 최대 보유 잔액",
                "이기면 원금을 포함해 베팅액의 2배를 받고, 지면 베팅액을 잃습니다.",
                "상대를 지정하면 유저 대결: 상대가 " + invite + " 안에 수락하면 두 사람의 베팅이 함께 차감되고, "
                        + "서로 다른 말을 골라 이긴 사람이 두 베팅을 모두 받습니다."));
        list.add(entry(Category.GAME, CommandNames.HORSE_RECORD, "/" + CommandNames.HORSE_RECORD,
                "내 경마 전적(PlayZone 대결, 유저 대결)을 확인합니다."));
        list.add(entry(Category.GAME, CommandNames.HORSE_RANKING,
                "/" + CommandNames.HORSE_RANKING + " [" + CommandNames.HORSE_OPTION_TYPE + ":전체/PlayZone 대결/유저 대결]",
                "이 서버의 경마 랭킹을 확인합니다."));
        list.add(entry(Category.GAME, CommandNames.CARD_DUEL,
                "/" + CommandNames.CARD_DUEL + " " + CommandNames.CARD_OPTION_BET + ":금액 ["
                        + CommandNames.OPTION_OPPONENT + ":@유저]",
                "카드 두 장의 점수 합으로 승부합니다.",
                "점수: 2~10은 숫자 그대로, J 11, Q 12, K 13, A 14. 합이 높은 쪽이 이깁니다.",
                "베팅은 필수입니다. 최소 " + MoneyFormatter.format(CardDuelService.MIN_BET)
                        + ". 이기면 2배, 지면 베팅액을 잃고, 무승부는 전액 환불합니다.",
                "결과는 카드를 받을 때 정해지고, " + CardDuelService.REVEAL_TIMEOUT.toMinutes()
                        + "분 동안 확인하지 않으면 자동으로 공개됩니다.",
                "상대를 지정하면 유저 대결: 상대가 " + invite + " 안에 수락하면 이긴 사람이 두 베팅을 모두 받습니다."));
        list.add(entry(Category.GAME, CommandNames.CARD_RECORD, "/" + CommandNames.CARD_RECORD,
                "내 카드 대결 전적(PlayZone 대결, 유저 대결)을 확인합니다."));
        list.add(entry(Category.GAME, CommandNames.CARD21,
                "/" + CommandNames.CARD21 + " " + CommandNames.CARD21_OPTION_BET + ":금액",
                "딜러와 21점에 가까운 쪽을 겨룹니다.",
                "A는 1점 또는 11점, J, Q, K는 10점. 21점을 넘으면 바로 집니다.",
                "딜러는 16점 이하면 카드를 더 받고 17점 이상이면 멈춥니다. 처음 두 장으로 만든 21점이 가장 강합니다.",
                "베팅은 필수입니다. 최소 " + MoneyFormatter.format(Card21Service.MIN_BET)
                        + ". 이기면 2배, 지면 베팅액을 잃고, 무승부는 전액 환불합니다.",
                TimeFormatter.formatDuration(Card21Service.TURN_TIMEOUT.toMillis())
                        + " 동안 응답이 없으면 자동으로 멈추기 처리합니다."));
        list.add(entry(Category.GAME, CommandNames.NUMBER_GUESS,
                "/" + CommandNames.NUMBER_GUESS + " " + CommandNames.NUMBER_GUESS_OPTION_BET + ":금액",
                NumberGuessRules.MIN_NUMBER + "~" + NumberGuessRules.MAX_NUMBER + " 중 정답을 "
                        + NumberGuessRules.MAX_ATTEMPTS + "번 안에 맞힙니다.",
                "맞음/틀림만 알려 주고 힌트는 없습니다. 이미 고른 숫자는 다시 고를 수 없습니다.",
                "시작할 때 베팅액의 " + NumberGuessRules.HOLD_MULTIPLIER + "배를 보관하고 결과에 따라 돌려받습니다. "
                        + "최소 " + MoneyFormatter.format(NumberGuessRules.MIN_BET) + ", 최대 보유 잔액의 1/"
                        + NumberGuessRules.HOLD_MULTIPLIER,
                numberGuessPayouts(),
                TimeFormatter.formatDuration(NumberGuessService.IDLE_TIMEOUT.toMillis())
                        + " 동안 고르지 않으면 남은 기회를 자동으로 진행합니다."));
        list.add(entry(Category.GAME, CommandNames.NUMBER_GUESS_RECORD, "/" + CommandNames.NUMBER_GUESS_RECORD,
                "내 숫자 맞추기 전적을 확인합니다."));

        // 로또와 상점
        LottoConfig lotto = LottoConfig.DEFAULT;
        list.add(entry(Category.LOTTO_SHOP, CommandNames.LOTTO_BUY,
                "/" + CommandNames.LOTTO_BUY + " " + CommandNames.LOTTO_OPTION_COUNT + ":장수 또는 "
                        + CommandNames.LOTTO_OPTION_NUMBERS + ":번호 " + lotto.pickCount() + "개",
                "이번 회차 로또를 삽니다. (자동 또는 직접 선택)",
                lotto.minNumber() + "~" + lotto.maxNumber() + " 중 " + lotto.pickCount() + "개, 장당 "
                        + MoneyFormatter.format(lotto.ticketPrice()) + ", 한 회차에 1인 최대 "
                        + lotto.maxTicketsPerUser() + "장",
                "수량과 번호 중 하나만 입력합니다. 같은 번호 조합은 두 번 살 수 없습니다.",
                "확인 버튼은 " + PendingLottoPurchases.CONFIRM_TIMEOUT.toSeconds() + "초 동안 유효합니다."));
        list.add(entry(Category.LOTTO_SHOP, CommandNames.LOTTO, "/" + CommandNames.LOTTO,
                "이번 회차 추첨 시각, 마감까지 남은 시간, 판매 장수, 내 티켓을 확인합니다.",
                "추첨: 매주 일요일 " + LottoConfig.DRAW_TIME + "(한국 시간), 구매 마감은 추첨 "
                        + LottoConfig.SALES_CLOSE_BEFORE.toMinutes() + "분 전",
                lottoPrizes(lotto)));
        list.add(entry(Category.LOTTO_SHOP, CommandNames.MY_LOTTO, "/" + CommandNames.MY_LOTTO,
                "내 티켓, 지난 당첨 내역, 누적 구매액과 당첨금을 확인합니다."));
        list.add(entry(Category.LOTTO_SHOP, CommandNames.LOTTO_RESULT, "/" + CommandNames.LOTTO_RESULT,
                "최근 추첨 번호와 등수별 당첨 수를 확인합니다."));
        list.add(new Entry(Category.LOTTO_SHOP, CommandNames.LOTTO_SETTINGS,
                "/" + CommandNames.LOTTO_SETTINGS + " " + CommandNames.LOTTO_OPTION_CHANNEL + ":#채널",
                "로또 추첨 결과를 공지할 채널을 정합니다.",
                List.of("서버 관리 권한이 있는 사용자만 쓸 수 있습니다."), true));
        list.add(entry(Category.LOTTO_SHOP, CommandNames.SHOP, "/" + CommandNames.SHOP,
                "상점에서 상품을 확인하고 삽니다.",
                "로또 보너스 번호(" + MoneyFormatter.format(ShopCatalog.LOTTO_BONUS_PRICE)
                        + "): 이번 회차 내 티켓 한 장에 번호 1개를 붙여 " + (lotto.pickCount() + 1)
                        + "개 번호로 당첨을 셉니다. 티켓당 1개, 마감 전까지, 구매 후 변경과 환불 불가"));
        return list;
    }

    /** 공통 규칙 */
    public static List<String> commonRules() {
        return List.of(
                "잔액, 출석, 전적 등 모든 데이터는 서버별로 따로 저장됩니다.",
                "재화(원)는 PlayZone 안에서만 쓰는 가상 재화이며 실제 돈과 무관합니다.",
                "모든 게임은 베팅이 필요합니다. 잔액이 부족하면 " + CommandMentions.mention(CommandNames.ATTENDANCE) + " 이나 "
                        + CommandMentions.mention(CommandNames.MONEY_CLAIM) + " 으로 재화를 얻을 수 있습니다.");
    }

    public static List<Entry> entries(Category category) {
        return entries().stream().filter(entry -> entry.category() == category).toList();
    }

    private static Entry entry(Category category, String command, String usage, String summary, String... rules) {
        return new Entry(category, command, usage, summary, List.of(rules), false);
    }

    private static String numberGuessPayouts() {
        StringBuilder text = new StringBuilder("받는 금액(베팅액의 배수): ");
        for (int attempt = 1; attempt <= NumberGuessRules.MAX_ATTEMPTS; attempt++) {
            text.append(attempt).append("번째 성공 ").append(NumberGuessRules.payoutForSuccess(1, attempt)).append("배, ");
        }
        return text.append("모두 실패 ").append(NumberGuessRules.payoutForFailure(1)).append("배").toString();
    }

    private static String lottoPrizes(LottoConfig lotto) {
        StringBuilder text = new StringBuilder("상금: ");
        for (int rank = 1; rank <= LottoConfig.RANKS; rank++) {
            text.append(rank).append("등(").append(lotto.matchesFor(rank)).append("개) ")
                    .append(MoneyFormatter.format(lotto.prize(rank)));
            text.append(rank < LottoConfig.RANKS ? ", " : "");
        }
        return text.append(". 1등이 여러 명이면 나눠 받습니다.").toString();
    }
}
