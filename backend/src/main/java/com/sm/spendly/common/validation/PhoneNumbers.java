package com.sm.spendly.common.validation;

import java.util.regex.Pattern;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.ErrorCode;

/**
 * Phone numbers as people type them: "+91 98765-43210", "(022) 2345 6789". We keep the
 * digits and an optional leading +, and refuse anything else. No country guessing: the app
 * sends what the user typed or picked from contacts.
 */
public final class PhoneNumbers {

	/** Same rule as the fund_contributors.phone CHECK in V8. */
	private static final Pattern NORMALIZED = Pattern.compile("^\\+?[0-9]{7,15}$");

	private static final Pattern SEPARATORS = Pattern.compile("[\\s().-]");

	private PhoneNumbers() {
	}

	/** Returns the normalized number, or throws 400 INVALID_PHONE. Never echoes the input. */
	public static String normalize(String raw) {
		if (raw == null) {
			throw invalid();
		}
		String compact = SEPARATORS.matcher(raw.strip()).replaceAll("");
		if (!NORMALIZED.matcher(compact).matches()) {
			throw invalid();
		}
		return compact;
	}

	private static BadRequestException invalid() {
		return new BadRequestException(ErrorCode.INVALID_PHONE,
				"Phone must be 7 to 15 digits, optionally starting with +.");
	}

}
