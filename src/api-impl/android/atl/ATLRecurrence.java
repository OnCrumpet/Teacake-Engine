package android.atl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

/* The dates of a repeating event (RFC 5545: RRULE, RDATE, EXRULE and EXDATE as the calendar keeps them, several rules
 * on lines of their own) between two times. Hours, minutes and seconds of a rule are those of the event. */
final class ATLRecurrence {
	private ATLRecurrence() {}

	private static final List<String> DAYS = Arrays.asList("SU", "MO", "TU", "WE", "TH", "FR", "SA"); // from Calendar.SUNDAY on
	private static final int MAX_PERIODS = 200000;

	/* AOSP's Duration ("P3600S", "P1D", "PT1H30M"), in milliseconds; an event without one lasts a day if it is a
	 * whole-day event */
	static long duration(String text, boolean allDay) {
		if (text == null || text.isEmpty())
			return allDay ? 86400000L : 0;
		long total = 0, number = 0;
		for (char ch : text.toCharArray()) {
			if (ch >= '0' && ch <= '9')
				number = number * 10 + ch - '0';
			else {
				total += number * (ch == 'W' ? 604800 : ch == 'D' ? 86400 : ch == 'H' ? 3600 : ch == 'M' ? 60 : ch == 'S' ? 1 : 0);
				number = 0;
			}
		}
		return Math.max(0, total * 1000);
	}

	static Set<Long> expand(long start, TimeZone zone, String rrule, String rdate, String exrule, String exdate, long from, long to) {
		TreeSet<Long> dates = new TreeSet<>();
		if (rrule == null || rrule.trim().isEmpty()) {
			dates.add(start);
		} else {
			for (String rule : rrule.trim().split("\n"))
				rule(start, zone, rule.trim(), from, to, dates);
		}
		dates(rdate, zone, dates);
		if (exrule != null && !exrule.trim().isEmpty()) {
			TreeSet<Long> without = new TreeSet<>();
			for (String rule : exrule.trim().split("\n"))
				rule(start, zone, rule.trim(), from, to, without);
			dates.removeAll(without);
		}
		TreeSet<Long> without = new TreeSet<>();
		dates(exdate, zone, without);
		dates.removeAll(without);
		return new TreeSet<>(dates.subSet(from, true, Math.max(from, to), true));
	}

	/* "20260101T100000Z,...", with a time zone before a semicolon if not in UTC */
	private static void dates(String text, TimeZone zone, Set<Long> into) {
		if (text == null)
			return;
		for (String line : text.trim().split("\n")) {
			int at = line.indexOf(';');
			TimeZone own = at > 0 ? TimeZone.getTimeZone(line.substring(0, at)) : zone;
			for (String date : line.substring(at + 1).split(","))
				if (!date.trim().isEmpty())
					into.add(time(date.trim(), own));
		}
	}

	private static long time(String text, TimeZone zone) {
		Calendar c = new GregorianCalendar(text.endsWith("Z") ? TimeZone.getTimeZone("UTC") : zone);
		c.clear();
		c.set(Integer.parseInt(text.substring(0, 4)), Integer.parseInt(text.substring(4, 6)) - 1, Integer.parseInt(text.substring(6, 8)));
		if (text.length() >= 15)
			c.set(Calendar.HOUR_OF_DAY, Integer.parseInt(text.substring(9, 11)));
		if (text.length() >= 15)
			c.set(Calendar.MINUTE, Integer.parseInt(text.substring(11, 13)));
		if (text.length() >= 15)
			c.set(Calendar.SECOND, Integer.parseInt(text.substring(13, 15)));
		return c.getTimeInMillis();
	}

	private static int[] numbers(String text) {
		if (text == null)
			return new int[0];
		String[] parts = text.split(",");
		int[] numbers = new int[parts.length];
		for (int i = 0; i < parts.length; i++)
			numbers[i] = Integer.parseInt(parts[i].trim().replace("+", ""));
		return numbers;
	}

	private static boolean has(int[] numbers, int value) {
		for (int n : numbers)
			if (n == value)
				return true;
		return false;
	}

	private static void rule(long start, TimeZone zone, String rule, long from, long to, Set<Long> into) {
		java.util.HashMap<String, String> parts = new java.util.HashMap<>();
		for (String part : (rule.startsWith("RRULE:") ? rule.substring(6) : rule).split(";")) {
			int at = part.indexOf('=');
			if (at > 0)
				parts.put(part.substring(0, at).trim().toUpperCase(java.util.Locale.ROOT), part.substring(at + 1).trim().toUpperCase(java.util.Locale.ROOT));
		}
		String frequency = parts.get("FREQ");
		if (frequency == null)
			throw new IllegalArgumentException("no FREQ in " + rule);
		int interval = parts.containsKey("INTERVAL") ? Math.max(1, Integer.parseInt(parts.get("INTERVAL"))) : 1;
		int left = parts.containsKey("COUNT") ? Integer.parseInt(parts.get("COUNT")) : Integer.MAX_VALUE;
		long until = to;
		if (parts.containsKey("UNTIL")) {
			long last = time(parts.get("UNTIL"), zone);
			until = Math.min(to, parts.get("UNTIL").length() < 15 ? last + 86399999L : last);
		}
		int[] months = numbers(parts.get("BYMONTH")), monthDays = numbers(parts.get("BYMONTHDAY")), positions = numbers(parts.get("BYSETPOS"));
		int[] yearDays = numbers(parts.get("BYYEARDAY")), weeks = numbers(parts.get("BYWEEKNO"));
		String[] weekdays = parts.containsKey("BYDAY") ? parts.get("BYDAY").split(",") : new String[0];
		int firstDay = parts.containsKey("WKST") ? DAYS.indexOf(parts.get("WKST")) + Calendar.SUNDAY : Calendar.MONDAY;

		Calendar first = new GregorianCalendar(zone);
		first.setTimeInMillis(start);
		/* the periods of the rule from the one the event starts in; without COUNT the ones before the range are skipped */
		int unit = frequency.equals("DAILY") ? Calendar.DAY_OF_MONTH : frequency.equals("WEEKLY") ? Calendar.WEEK_OF_YEAR
		         : frequency.equals("MONTHLY") ? Calendar.MONTH : frequency.equals("YEARLY") ? Calendar.YEAR : -1;
		if (unit < 0)
			throw new IllegalArgumentException(frequency + " is not supported");
		long period = 0;
		if (left == Integer.MAX_VALUE && from > start) {
			long length = unit == Calendar.DAY_OF_MONTH ? 1 : unit == Calendar.WEEK_OF_YEAR ? 7 : unit == Calendar.MONTH ? 31 : 366;
			period = Math.max(0, (from - start) / 86400000L / length / interval - 2);
		}
		for (int n = 0; n < MAX_PERIODS; n++, period++) {
			Calendar base = (Calendar)first.clone();
			if (unit == Calendar.MONTH || unit == Calendar.YEAR)
				base.set(Calendar.DAY_OF_MONTH, 1);
			if (unit == Calendar.WEEK_OF_YEAR)
				base.add(Calendar.DAY_OF_MONTH, -Math.floorMod(base.get(Calendar.DAY_OF_WEEK) - firstDay, 7));
			if (unit == Calendar.WEEK_OF_YEAR)
				base.add(Calendar.DAY_OF_MONTH, (int)(7 * period * interval));
			else
				base.add(unit, (int)(period * interval));
			if (unit == Calendar.YEAR)
				base.set(Calendar.MONTH, Calendar.JANUARY);
			if (base.getTimeInMillis() > until + 31 * 86400000L)
				return;

			List<Long> found = new ArrayList<>();
			Calendar day = (Calendar)base.clone();
			int days = unit == Calendar.DAY_OF_MONTH ? 1 : unit == Calendar.WEEK_OF_YEAR ? 7
			         : base.getActualMaximum(unit == Calendar.MONTH ? Calendar.DAY_OF_MONTH : Calendar.DAY_OF_YEAR);
			for (int i = 0; i < days; i++, day.add(Calendar.DAY_OF_MONTH, 1)) {
				int month = day.get(Calendar.MONTH) + 1, monthDay = day.get(Calendar.DAY_OF_MONTH);
				if (months.length > 0 && !has(months, month))
					continue;
				if (monthDays.length > 0 && !has(monthDays, monthDay) && !has(monthDays, monthDay - day.getActualMaximum(Calendar.DAY_OF_MONTH) - 1))
					continue;
				if (yearDays.length > 0 && !has(yearDays, day.get(Calendar.DAY_OF_YEAR)) && !has(yearDays, day.get(Calendar.DAY_OF_YEAR) - days - 1))
					continue;
				if (weeks.length > 0) {
					Calendar week = (Calendar)day.clone();
					week.setFirstDayOfWeek(firstDay);
					week.setMinimalDaysInFirstWeek(4);
					if (!has(weeks, week.get(Calendar.WEEK_OF_YEAR)))
						continue;
				}
				if (weekdays.length > 0) {
					if (!onWeekday(day, weekdays, unit == Calendar.YEAR && months.length == 0 ? Calendar.DAY_OF_YEAR : Calendar.DAY_OF_MONTH))
						continue;
				} else if (monthDays.length == 0 && yearDays.length == 0) { // the day of the event itself
					if (unit == Calendar.WEEK_OF_YEAR && day.get(Calendar.DAY_OF_WEEK) != first.get(Calendar.DAY_OF_WEEK))
						continue;
					if ((unit == Calendar.MONTH || unit == Calendar.YEAR) && monthDay != first.get(Calendar.DAY_OF_MONTH))
						continue;
					if (unit == Calendar.YEAR && months.length == 0 && month != first.get(Calendar.MONTH) + 1)
						continue;
				}
				found.add(day.getTimeInMillis());
			}
			for (int i = 0; i < found.size(); i++) {
				long at = found.get(i);
				if (positions.length > 0 && !has(positions, i + 1) && !has(positions, i - found.size()))
					continue;
				if (at < start)
					continue;
				if (at > until || left-- <= 0)
					return;
				if (at >= from)
					into.add(at);
			}
			if (left <= 0)
				return;
		}
	}

	/* "MO", or "2MO" and "-1FR": the second and the last one of the month (of the year) */
	private static boolean onWeekday(Calendar day, String[] weekdays, int within) {
		for (String weekday : weekdays) {
			String name = weekday.trim();
			if (name.length() < 2 || DAYS.indexOf(name.substring(name.length() - 2)) + Calendar.SUNDAY != day.get(Calendar.DAY_OF_WEEK))
				continue;
			String number = name.substring(0, name.length() - 2).replace("+", "");
			if (number.isEmpty())
				return true;
			int nth = Integer.parseInt(number), at = day.get(within);
			if (nth > 0 ? (at - 1) / 7 + 1 == nth : (day.getActualMaximum(within) - at) / 7 + 1 == -nth)
				return true;
		}
		return false;
	}
}
