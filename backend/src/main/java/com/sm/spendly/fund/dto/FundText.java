package com.sm.spendly.fund.dto;

/** Text clean-up shared by the fund request records. */
final class FundText {

	private FundText() {
	}

	/** Create bodies: a missing, empty or blank optional text means "none". */
	static String blankToNull(String value) {
		if (value == null) {
			return null;
		}
		String stripped = value.strip();
		return stripped.isEmpty() ? null : stripped;
	}

	/** Patch bodies: null = leave it, "" = clear it. Keep the two apart. */
	static String stripKeepEmpty(String value) {
		return value == null ? null : value.strip();
	}

}
