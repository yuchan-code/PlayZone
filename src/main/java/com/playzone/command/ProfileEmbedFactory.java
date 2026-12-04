package com.playzone.command;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;

/** /프로필 명령어의 응답 Embed를 만드는 클래스. */
public final class ProfileEmbedFactory {

    private static final Color PROFILE_COLOR = new Color(0x5865F2);

    private ProfileEmbedFactory() {
    }

    /**
     * 프로필 Embed를 만든다.
     *
     * @param nickname        서버 표시 이름(닉네임)
     * @param username        Discord 사용자명
     * @param avatarUrl       프로필 사진 주소
     * @param totalAttendance 이 서버에서의 누적 출석 횟수
     * @param attendanceStreak 현재 연속 출석 일수
     */
    public static MessageEmbed create(String nickname, String username, String avatarUrl,
                                      long totalAttendance, int attendanceStreak) {
        return new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("프로필")
                .setThumbnail(avatarUrl)
                .addField("닉네임", MarkdownSanitizer.escape(nickname), true)
                .addField("사용자명", "@" + MarkdownSanitizer.escape(username), true)
                .addBlankField(true)
                .addField("누적 출석", totalAttendance + "회", true)
                .addField("연속 출석", attendanceStreak + "일", true)
                .addBlankField(true)
                .setColor(PROFILE_COLOR)
                .setFooter("PlayZone")
                .build();
    }
}
