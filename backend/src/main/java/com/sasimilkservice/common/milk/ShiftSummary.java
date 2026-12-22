package com.sasimilkservice.common.milk;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * A producer may pour several times in one shift. Each pour is stored on its own; bills and statements
 * print one line per date and shift, built here.
 *
 * <p>Litres and money are plain sums of the stored pour figures — nothing is re-priced, so totals are
 * exactly what they would be if every pour were listed. FAT, SNF and rate are for reading only:
 * litre-weighted when the pours differ.
 */
public final class ShiftSummary {

    private ShiftSummary() {
    }

    /** One stored collection. {@code recordedAt} is a display time and may be null. */
    public record Pour(LocalDate date, String shift, String collectionNumber, String recordedAt,
                       BigDecimal litres, BigDecimal fat, BigDecimal snf, BigDecimal rate,
                       BigDecimal milkAmount, BigDecimal incentive) {
    }

    public record Line(LocalDate date, String shift, int pours, List<String> collectionNumbers, List<String> times,
                       BigDecimal litres, BigDecimal fat, BigDecimal snf, BigDecimal rate,
                       BigDecimal milkAmount, BigDecimal incentive) {
        public BigDecimal total() {
            return milkAmount.add(incentive);
        }
    }

    private record Key(LocalDate date, String shift) {
    }

    private static final Comparator<Key> ORDER = Comparator.<Key, LocalDate>comparing(Key::date)
            .thenComparingInt(k -> shiftRank(k.shift()));

    /** Morning before evening — alphabetical order would put them the wrong way round. */
    public static int shiftRank(String shift) {
        return "MORNING".equals(shift) ? 0 : 1;
    }

    /** @param pours in the order they were recorded; that order is kept inside each line. */
    public static List<Line> byShift(List<Pour> pours) {
        Map<Key, List<Pour>> groups = new TreeMap<>(ORDER);
        for (Pour p : pours) {
            groups.computeIfAbsent(new Key(p.date(), p.shift()), k -> new ArrayList<>()).add(p);
        }
        return groups.entrySet().stream().map(e -> line(e.getKey(), e.getValue())).toList();
    }

    private static Line line(Key key, List<Pour> group) {
        BigDecimal litres = sum(group, Pour::litres);
        BigDecimal milk = sum(group, Pour::milkAmount);
        return new Line(key.date(), key.shift(), group.size(),
                group.stream().map(Pour::collectionNumber).filter(Objects::nonNull).toList(),
                group.stream().map(Pour::recordedAt).filter(Objects::nonNull).toList(),
                litres, weighted(group, Pour::fat), weighted(group, Pour::snf), rate(group, milk, litres),
                milk, sum(group, Pour::incentive));
    }

    private static BigDecimal sum(List<Pour> group, Function<Pour, BigDecimal> field) {
        return group.stream().map(field).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** The common value if all pours agree, otherwise the litre-weighted average. */
    private static BigDecimal weighted(List<Pour> group, Function<Pour, BigDecimal> field) {
        List<Pour> known = group.stream().filter(p -> field.apply(p) != null).toList();
        if (known.isEmpty()) {
            return null;
        }
        BigDecimal first = field.apply(known.get(0));
        if (known.stream().allMatch(p -> field.apply(p).compareTo(first) == 0)) {
            return first;
        }
        BigDecimal litres = sum(known, Pour::litres);
        BigDecimal weightedSum = known.stream().map(p -> field.apply(p).multiply(p.litres()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return weightedSum.divide(litres, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal rate(List<Pour> group, BigDecimal milk, BigDecimal litres) {
        BigDecimal first = group.get(0).rate();
        boolean same = group.stream().allMatch(p -> p.rate() != null && first != null && p.rate().compareTo(first) == 0);
        if (same || litres.signum() == 0) {
            return first;
        }
        return milk.divide(litres, 4, RoundingMode.HALF_UP);
    }
}
