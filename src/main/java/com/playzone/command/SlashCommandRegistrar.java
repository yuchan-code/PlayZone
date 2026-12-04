package com.playzone.command;

import com.playzone.model.RaceType;
import com.playzone.service.Card21Service;
import com.playzone.service.CardDuelService;
import com.playzone.service.HorseBettingService;
import com.playzone.service.MoneyClaimService;
import com.playzone.service.LottoConfig;
import com.playzone.service.NumberGuessRules;
import com.playzone.service.TransferPolicy;
import com.playzone.util.CommandMentions;
import com.playzone.util.MoneyFormatter;
import com.playzone.util.TimeFormatter;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 슬래시 명령어를 Discord에 등록하는 클래스.
 *
 * 봇이 초대된 모든 서버에서 사용할 수 있는 전역(Global) 명령어로 등록한다.
 * upsertCommand는 같은 이름이면 갱신하고 없으면 추가하므로, 다른 명령어를 지우거나
 * 전체 목록을 덮어쓰지 않는다. 그래서 이름이 바뀐 예전 명령어(예: help)는 OBSOLETE_COMMANDS로 따로 지운다.
 */
public class SlashCommandRegistrar {

    private static final Logger log = LoggerFactory.getLogger(SlashCommandRegistrar.class);

    /**
     * 전역 명령어를 등록한다. 반드시 JDA가 Ready 상태가 된 뒤에 호출해야 한다.
     *
     * @param jda Ready 상태의 JDA
     */
    public void registerGlobalCommands(JDA jda) {
        List<SlashCommandData> commands = commandDefinitions();
        List<CompletableFuture<?>> registrations = new ArrayList<>();
        for (SlashCommandData command : commands) {
            registrations.add(register(jda, command));
        }
        // 모든 등록 요청이 끝나면(성공이든 실패든) 멘션 목록을 한 줄씩 출력한다. 공지글에 복사해서 쓸 수 있다.
        CompletableFuture.allOf(registrations.toArray(CompletableFuture[]::new))
                .whenComplete((ignored, error) -> printMentions());
        deleteObsoleteCommands(jda, commands);
    }

    /**
     * 등록할 전역 명령어 전체 목록. 도움말(HelpCatalog)과 테스트가 이 목록을 기준으로 삼는다.
     */
    public static List<SlashCommandData> commandDefinitions() {
        List<SlashCommandData> commands = new ArrayList<>();
        commands.add(Commands.slash(CommandNames.PING, "봇의 응답 상태를 확인합니다."));
        commands.add(Commands.slash(CommandNames.HELP, "PlayZone의 모든 명령어와 규칙을 확인합니다."));

        // 출석 명령어는 서버별 데이터를 쓰므로 서버 안에서만 쓸 수 있게 한다. (DM 제외)
        commands.add(Commands.slash(CommandNames.ATTENDANCE, "오늘 출석을 기록합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.ATTENDANCE_INFO, "내 출석 기록을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.ATTENDANCE_RANKING, "이 서버의 출석 랭킹을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));

        // 경제(가상 재화 "원") 명령어. 서버별 잔액이므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.BALANCE, "내 보유 금액을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        // 설명의 금액과 시간은 MoneyClaimService의 규칙에서 가져온다.
        commands.add(Commands.slash(CommandNames.MONEY_CLAIM,
                        TimeFormatter.formatDuration(MoneyClaimService.COOLDOWN.toMillis())
                                + "마다 " + MoneyFormatter.format(MoneyClaimService.REWARD_AMOUNT)
                                + "을 받습니다.")
                .setContexts(InteractionContextType.GUILD));
        // 상점: 서버별 잔액과 로또 티켓을 쓰므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.SHOP, "상점에서 상품을 확인하고 구매합니다.")
                .setContexts(InteractionContextType.GUILD));

        // 주간 로또: 서버별 회차와 잔액을 쓰므로 서버 안에서만 쓸 수 있다. 수량과 번호 중 하나만 입력한다.
        commands.add(Commands.slash(CommandNames.LOTTO_BUY, "이번 회차 로또를 삽니다. (장당 "
                        + MoneyFormatter.format(LottoConfig.DEFAULT.ticketPrice()) + ")")
                .addOptions(
                        new OptionData(OptionType.INTEGER, CommandNames.LOTTO_OPTION_COUNT,
                                "자동으로 살 장수 (1~" + LottoConfig.DEFAULT.maxTicketsPerUser() + ")", false)
                                .setRequiredRange(1, LottoConfig.DEFAULT.maxTicketsPerUser()),
                        new OptionData(OptionType.STRING, CommandNames.LOTTO_OPTION_NUMBERS,
                                "직접 고를 번호 " + LottoConfig.DEFAULT.pickCount() + "개 (예: 3 7 12 15 18 20)", false))
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.LOTTO, "이번 회차 로또 정보와 내 티켓을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.MY_LOTTO, "내 로또 티켓과 당첨 내역을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.LOTTO_RESULT, "최근 로또 추첨 결과를 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.LOTTO_SETTINGS, "로또 추첨 결과를 공지할 채널을 정합니다. (서버 관리자)")
                .addOptions(new OptionData(OptionType.CHANNEL, CommandNames.LOTTO_OPTION_CHANNEL, "공지 채널", true)
                        .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS))
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER))
                .setContexts(InteractionContextType.GUILD));

        // 송금: 지갑이 서버별이므로 같은 서버 안에서만 쓸 수 있다. 최소 금액은 TransferPolicy에서 가져온다.
        commands.add(Commands.slash(CommandNames.TRANSFER, "같은 서버의 사용자에게 돈을 보냅니다. (수수료 10%)")
                .addOptions(
                        new OptionData(OptionType.USER, CommandNames.TRANSFER_OPTION_TARGET, "받는 사람", true),
                        new OptionData(OptionType.INTEGER, CommandNames.TRANSFER_OPTION_AMOUNT,
                                "보낼 금액 (" + MoneyFormatter.format(TransferPolicy.DEFAULT.minAmount()) + " 이상)", true)
                                .setMinValue(TransferPolicy.DEFAULT.minAmount()))
                .setContexts(InteractionContextType.GUILD));

        // 카드 대결: 베팅 필수 카드 게임. 서버별 잔액과 전적을 쓰므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.CARD_DUEL, "트럼프 카드 두 장으로 PlayZone과 승부를 겨룹니다.")
                .addOptions(new OptionData(OptionType.INTEGER, CommandNames.CARD_OPTION_BET,
                        "베팅할 금액 (" + MoneyFormatter.format(CardDuelService.MIN_BET) + " 이상)", true)
                        .setMinValue(CardDuelService.MIN_BET))
                .addOptions(new OptionData(OptionType.USER, CommandNames.OPTION_OPPONENT,
                        "대결할 같은 서버 사용자 (생략하면 PlayZone과 대결)", false))
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.CARD_RECORD, "내 카드 대결 전적을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));

        // 21점 카드게임: 베팅 필수 게임. 서버별 잔액과 전적을 쓰므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.CARD21, "딜러와 카드 점수 21점에 가까운 쪽을 겨룹니다.")
                .addOptions(new OptionData(OptionType.INTEGER, CommandNames.CARD21_OPTION_BET,
                        "베팅할 금액 (" + MoneyFormatter.format(Card21Service.MIN_BET) + " 이상)", true)
                        .setMinValue(Card21Service.MIN_BET))
                .setContexts(InteractionContextType.GUILD));

        // 숫자 맞추기: 베팅 필수 게임. 서버별 잔액과 전적을 쓰므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.NUMBER_GUESS, "1~10 중 PlayZone이 정한 숫자를 5번 안에 맞힙니다.")
                .addOptions(new OptionData(OptionType.INTEGER, CommandNames.NUMBER_GUESS_OPTION_BET,
                        "베팅할 금액 (" + MoneyFormatter.format(NumberGuessRules.MIN_BET)
                                + " 이상, 베팅액의 3배를 보관)", true)
                        .setMinValue(NumberGuessRules.MIN_BET))
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.NUMBER_GUESS_RECORD, "내 숫자 맞추기 전적을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));

        // 경마: 베팅 필수. AI와 말 한 마리씩 골라 경주한다. 전적은 서버별이므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.HORSE_RACE, "PlayZone과 말 한 마리씩 골라 경주합니다.")
                .addOptions(new OptionData(OptionType.INTEGER, CommandNames.HORSE_OPTION_BET,
                        "베팅할 금액 (" + MoneyFormatter.format(HorseBettingService.MIN_BET) + " 이상)", true)
                        .setMinValue(HorseBettingService.MIN_BET))
                .addOptions(new OptionData(OptionType.USER, CommandNames.OPTION_OPPONENT,
                        "대결할 같은 서버 사용자 (생략하면 PlayZone과 대결)", false))
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.HORSE_RECORD, "내 경마 전적을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.HORSE_RANKING, "이 서버의 경마 랭킹을 확인합니다.")
                .addOptions(new OptionData(OptionType.STRING, CommandNames.HORSE_OPTION_TYPE,
                                "랭킹을 볼 경주 유형 (생략하면 전체)", false)
                        .addChoice("전체", CommandNames.HORSE_TYPE_ALL)
                        .addChoice(RaceType.VS_PLAYZONE.displayName(), CommandNames.HORSE_TYPE_PLAYZONE)
                        .addChoice(RaceType.VS_USER.displayName(), CommandNames.HORSE_TYPE_USER))
                .setContexts(InteractionContextType.GUILD));

        // 통합 전적(순수 승패)과 잔액 랭킹: 서버별 데이터이므로 서버 안에서만 쓸 수 있다.
        commands.add(Commands.slash(CommandNames.MY_INFO, "이 서버에서의 내 전체 게임 기록을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));
        commands.add(Commands.slash(CommandNames.RANKING, "이 서버의 보유 금액 랭킹 TOP 10을 확인합니다.")
                .setContexts(InteractionContextType.GUILD));

        // 프로필도 서버별 데이터를 쓰므로 서버 전용이다. 사용자 옵션을 생략하면 본인의 프로필을 보여준다.
        commands.add(Commands.slash(CommandNames.PROFILE, "프로필을 확인합니다.")
                .addOptions(new OptionData(OptionType.USER, CommandNames.PROFILE_OPTION_USER,
                        "프로필을 볼 사용자 (생략하면 내 프로필)", false))
                .setContexts(InteractionContextType.GUILD));
        return commands;
    }

    /** 이름이 바뀌어 더 이상 쓰지 않는 예전 전역 명령어. (upsert는 예전 명령어를 지우지 않으므로 직접 지운다) */
    static final Set<String> OBSOLETE_COMMANDS = Set.of("help");

    /**
     * Discord에 남아 있는 예전 전역 명령어 중 OBSOLETE_COMMANDS에 있고 지금 목록에 없는 것만 지운다.
     * 지금 코드에 등록된 명령어는 절대 지우지 않는다.
     */
    private void deleteObsoleteCommands(JDA jda, List<SlashCommandData> current) {
        Set<String> currentNames = new HashSet<>();
        current.forEach(command -> currentNames.add(command.getName()));
        jda.retrieveCommands().queue(existing -> {
            for (Command command : existing) {
                if (shouldDelete(command.getName(), currentNames)) {
                    command.delete().queue(
                            ok -> log.info("예전 전역 명령어를 삭제했습니다: /{}", command.getName()),
                            error -> log.warn("예전 전역 명령어 /{}를 삭제하지 못했습니다: {}",
                                    command.getName(), error.getClass().getSimpleName()));
                }
            }
        }, error -> log.warn("등록된 전역 명령어 목록을 읽지 못했습니다: {}", error.getClass().getSimpleName()));
    }

    /** 이 이름의 예전 명령어를 지워야 하는지 */
    static boolean shouldDelete(String name, Set<String> currentNames) {
        return OBSOLETE_COMMANDS.contains(name) && !currentNames.contains(name);
    }

    /**
     * 명령어 하나를 전역으로 등록하고 결과를 로그에 남긴다.
     * 성공하면 Discord가 돌려준 명령어의 멘션(&lt;/이름:ID&gt;)을 CommandMentions에 보관한다.
     *
     * @return 등록이 끝나면(성공이든 실패든) 완료되는 작업. 실패해도 예외로 끝나지 않는다.
     */
    private CompletableFuture<Void> register(JDA jda, CommandData commandData) {
        return jda.upsertCommand(commandData).submit()
                .handle((command, error) -> {
                    if (error != null) {
                        logRegistrationFailure(commandData.getName(), error);
                    } else {
                        log.info("전역 명령어 등록 완료: /{}", command.getName());
                        CommandMentions.put(command.getName(), command.getAsMention());
                    }
                    return null;
                });
    }

    /** 보관된 명령어 멘션을 "이름 -> 멘션" 형식으로 한 줄씩 출력한다. 등록에 실패한 명령어는 빠진다. */
    private void printMentions() {
        Map<String, String> mentions = CommandMentions.snapshot();
        StringBuilder text = new StringBuilder("명령어 멘션 목록 (공지글에 복사해서 쓸 수 있습니다, ")
                .append(mentions.size()).append("개)");
        mentions.forEach((name, mention) -> text.append(System.lineSeparator()).append(name).append(" -> ").append(mention));
        log.info(text.toString());
    }

    private void logRegistrationFailure(String commandName, Throwable error) {
        if (error instanceof ErrorResponseException e
                && e.getErrorResponse() == ErrorResponse.MISSING_ACCESS) {
            log.error("/{} 명령어 등록 권한이 없습니다. 봇 설정과 초대 URL의 권한 범위"
                    + "(applications.commands)를 확인하세요.", commandName);
        } else {
            log.error("/{} 명령어 등록에 실패했습니다. 오류 종류: {}",
                    commandName, error.getClass().getSimpleName());
        }
    }
}
