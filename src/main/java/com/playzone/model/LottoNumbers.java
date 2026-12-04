package com.playzone.model;

import com.playzone.service.LottoConfig;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 로또 번호 한 조합. 항상 오름차순으로 정렬되어 있어서 입력 순서가 달라도 같은 조합은 같은 값이다.
 */
public record LottoNumbers(List<Integer> numbers) {

    public LottoNumbers {
        numbers = numbers.stream().sorted().toList();
    }

    /** 규칙(범위, 개수, 중복 없음)을 검사해서 만든다. 어기면 IllegalArgumentException(이유 포함) */
    public static LottoNumbers of(Collection<Integer> numbers, LottoConfig config) {
        if (numbers.size() != config.pickCount()) {
            throw new IllegalArgumentException("번호는 " + config.pickCount() + "개를 입력해야 합니다. (입력: "
                    + numbers.size() + "개)");
        }
        Set<Integer> unique = new HashSet<>(numbers);
        if (unique.size() != numbers.size()) {
            throw new IllegalArgumentException("같은 번호를 두 번 고를 수 없습니다.");
        }
        for (int n : numbers) {
            if (n < config.minNumber() || n > config.maxNumber()) {
                throw new IllegalArgumentException("번호는 " + config.minNumber() + "~" + config.maxNumber()
                        + " 사이여야 합니다. (입력: " + n + ")");
            }
        }
        return new LottoNumbers(new ArrayList<>(numbers));
    }

    /** "3 7 12 15 18 20" 형식(공백이나 쉼표로 구분)을 해석한다. 숫자가 아니면 IllegalArgumentException */
    public static LottoNumbers parse(String text, LottoConfig config) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("번호를 입력해 주세요.");
        }
        List<Integer> numbers = new ArrayList<>();
        for (String part : text.trim().split("[\\s,]+")) {
            try {
                numbers.add(Integer.parseInt(part));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("숫자만 입력할 수 있습니다. (입력: " + part + ")");
            }
        }
        return of(numbers, config);
    }

    /** DB 저장 형식 ("3,7,12,15,18,20") */
    public String key() {
        return numbers.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    public static LottoNumbers fromKey(String key) {
        List<Integer> numbers = new ArrayList<>();
        for (String part : key.split(",")) {
            numbers.add(Integer.parseInt(part.trim()));
        }
        return new LottoNumbers(numbers);
    }

    /** 다른 조합과 일치하는 번호 개수 */
    public int matchCount(LottoNumbers other) {
        Set<Integer> mine = new HashSet<>(numbers);
        int count = 0;
        for (int n : other.numbers) {
            if (mine.contains(n)) {
                count++;
            }
        }
        return count;
    }

    /** 화면 표시 형식 ("03 07 12 15 18 20") */
    public String display() {
        return numbers.stream().map(n -> String.format("%02d", n)).collect(Collectors.joining(" "));
    }
}
