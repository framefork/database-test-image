package org.framefork.database.test.image.internal.archive;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How old a migration must be to move, such as {@code 90 days}, {@code 2 weeks}, {@code 3 months} or {@code 1 year}.
 *
 * <p>Days and weeks are exact durations. Months and years follow the calendar, and a day that the target month lacks becomes its last day: one month before
 * 31 March is the last day of February.
 */
public record OlderThan(int amount, Unit unit)
{

    private static final Pattern FORMAT = Pattern.compile("\\s*(\\d{1,6})\\s+(day|week|month|year)s?\\s*", Pattern.CASE_INSENSITIVE);

    public OlderThan
    {
        if (amount < 1) {
            throw new IllegalArgumentException("The age must be at least 1 " + unit.name().toLowerCase(Locale.ROOT));
        }
    }

    /** Reads {@code <number> <unit>}, with the unit day, week, month or year, in the singular or the plural. */
    public static OlderThan parse(String text)
    {
        Matcher matcher = FORMAT.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("The age '" + text + "' is not '<number> <unit>' with the unit day, week, month or year, such as '3 months'");
        }
        return new OlderThan(Integer.parseInt(matcher.group(1)), Unit.valueOf(matcher.group(2).toUpperCase(Locale.ROOT)));
    }

    /** Returns the time this age before {@code now}. */
    public LocalDateTime before(LocalDateTime now)
    {
        return switch (unit) {
            case DAY -> now.minusDays(amount);
            case WEEK -> now.minusWeeks(amount);
            case MONTH -> now.minusMonths(amount);
            case YEAR -> now.minusYears(amount);
        };
    }

    @Override
    public String toString()
    {
        return amount + " " + unit.name().toLowerCase(Locale.ROOT) + (amount == 1 ? "" : "s");
    }

    public enum Unit
    {

        DAY,

        WEEK,

        MONTH,

        YEAR,
    }
}
