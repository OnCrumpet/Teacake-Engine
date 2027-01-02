package android.app.admin;

import java.time.MonthDay;

/** The days of a year in which a managed device gets no updates of its system. */
public class FreezePeriod {
	private final MonthDay start;
	private final MonthDay end;

	public FreezePeriod(MonthDay start, MonthDay end) {
		this.start = start;
		this.end = end;
	}

	public MonthDay getStart() {
		return start;
	}

	public MonthDay getEnd() {
		return end;
	}
}
