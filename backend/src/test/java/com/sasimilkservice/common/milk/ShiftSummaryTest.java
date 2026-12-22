package com.sasimilkservice.common.milk;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ShiftSummaryTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static ShiftSummary.Pour pour(LocalDate date, String shift, String no, String litres, String fat,
                                          String rate, String milk) {
        return new ShiftSummary.Pour(date, shift, no, "06:0" + no.charAt(no.length() - 1), bd(litres), bd(fat),
                bd("8.50"), bd(rate), bd(milk), bd("1.00"));
    }

    @Test
    void addsPoursOfAShiftAndAveragesQualityByLitres() {
        List<ShiftSummary.Line> lines = ShiftSummary.byShift(List.of(
                pour(DAY, "MORNING", "A1", "10.00", "4.00", "30.0000", "300.00"),
                pour(DAY, "MORNING", "A2", "5.00", "5.00", "33.0000", "165.00"),
                pour(DAY, "MORNING", "A3", "5.00", "4.00", "30.0000", "150.00")));

        assertThat(lines).hasSize(1);
        ShiftSummary.Line line = lines.get(0);
        assertThat(line.pours()).isEqualTo(3);
        assertThat(line.collectionNumbers()).containsExactly("A1", "A2", "A3");
        assertThat(line.litres()).isEqualByComparingTo("20.00");
        assertThat(line.milkAmount()).isEqualByComparingTo("615.00");
        assertThat(line.incentive()).isEqualByComparingTo("3.00");
        assertThat(line.total()).isEqualByComparingTo("618.00");
        assertThat(line.fat()).isEqualByComparingTo("4.25");
        assertThat(line.snf()).isEqualByComparingTo("8.50");
        assertThat(line.rate()).isEqualByComparingTo("30.75");
    }

    @Test
    void keepsTheExactRateWhenEveryPourHasIt() {
        ShiftSummary.Line line = ShiftSummary.byShift(List.of(
                pour(DAY, "EVENING", "B1", "3.33", "4.00", "31.2567", "104.08"),
                pour(DAY, "EVENING", "B2", "3.33", "4.00", "31.2567", "104.08"))).get(0);

        assertThat(line.rate()).isEqualByComparingTo("31.2567");
        assertThat(line.milkAmount()).isEqualByComparingTo("208.16");
    }

    @Test
    void ordersByDateThenMorningBeforeEvening() {
        List<ShiftSummary.Line> lines = ShiftSummary.byShift(List.of(
                pour(DAY.plusDays(1), "MORNING", "C1", "1.00", "4.00", "30.0000", "30.00"),
                pour(DAY, "EVENING", "C2", "1.00", "4.00", "30.0000", "30.00"),
                pour(DAY, "MORNING", "C3", "1.00", "4.00", "30.0000", "30.00")));

        assertThat(lines).extracting(l -> l.date() + " " + l.shift())
                .containsExactly(DAY + " MORNING", DAY + " EVENING", DAY.plusDays(1) + " MORNING");
    }
}
