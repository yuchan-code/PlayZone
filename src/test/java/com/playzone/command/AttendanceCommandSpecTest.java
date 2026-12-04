package com.playzone.command;

import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 출석 명령어 정의와 Embed가 Discord(JDA) 규칙에 맞게 만들어지는지 확인한다. */
class AttendanceCommandSpecTest {

    @Test
    void 한글_명령어_이름이_JDA_검증을_통과한다() {
        for (String name : List.of(CommandNames.ATTENDANCE, CommandNames.ATTENDANCE_INFO,
                CommandNames.ATTENDANCE_RANKING)) {
            SlashCommandData data = assertDoesNotThrow(() ->
                    Commands.slash(name, "설명").setContexts(InteractionContextType.GUILD));
            assertEquals(name, data.getName());
        }
    }

    @Test
    void 모든_출석_Embed가_오류_없이_만들어진다() {
        LocalDate date = LocalDate.of(2026, 11, 9);
        CheckInResult result = new CheckInResult(true, date, 3, 10_000, 30_000);

        MessageEmbed success = AttendanceEmbedFactory.success("민수", result);
        MessageEmbed duplicate = AttendanceEmbedFactory.alreadyCheckedIn("민수", result);
        MessageEmbed summary = AttendanceEmbedFactory.summary("민수",
                new AttendanceSummary(3, date.minusDays(5), date));
        MessageEmbed noRecord = AttendanceEmbedFactory.noRecord("민수");
        MessageEmbed ranking = AttendanceEmbedFactory.ranking("테스트 서버", List.of(
                new AttendanceRankEntry(1, 1L, "민수", 3),
                new AttendanceRankEntry(1, 2L, "지민", 3),
                new AttendanceRankEntry(3, 3L, "도윤", 2)));
        MessageEmbed emptyRanking = AttendanceEmbedFactory.ranking("테스트 서버", List.of());

        assertEquals("출석 완료!", success.getTitle());
        assertTrue(success.getDescription().contains("출석이 정상적으로 처리되었습니다."));
        assertTrue(success.getDescription().contains("출석 보상: 10,000원"));
        assertTrue(success.getDescription().contains("현재 잔액: 30,000원"));
        assertTrue(duplicate.getDescription().contains("이미 출석"));
        assertEquals(3, summary.getFields().size());
        assertTrue(noRecord.getDescription().contains("/출석"));
        assertTrue(ranking.getDescription().contains("1위 민수"));
        assertTrue(ranking.getDescription().contains("3위 도윤"));
        assertTrue(emptyRanking.getDescription().contains("기록이 없습니다"));
    }

    @Test
    void 이름의_마크다운_문자는_이스케이프된다() {
        MessageEmbed ranking = AttendanceEmbedFactory.ranking("서버", List.of(
                new AttendanceRankEntry(1, 1L, "*굵게*", 1)));

        assertTrue(ranking.getDescription().contains("\\*"));
    }
}
