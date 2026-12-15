package com.sm.spendly.report.dto;

/** Which stretch of time a report covers. All are whole days in the user's timezone. */
public enum PeriodType {
	TODAY,
	THIS_WEEK,
	THIS_MONTH,
	LAST_MONTH,
	THIS_YEAR,
	/** Needs from and to (inclusive), at most 366 days. */
	CUSTOM
}
