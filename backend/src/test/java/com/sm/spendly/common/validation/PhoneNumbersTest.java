package com.sm.spendly.common.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.sm.spendly.common.exception.ApiException;
import com.sm.spendly.common.exception.ErrorCode;

class PhoneNumbersTest {

	@Test
	void keepsDigitsAndLeadingPlus() {
		assertThat(PhoneNumbers.normalize("+91 98765-43210")).isEqualTo("+919876543210");
		assertThat(PhoneNumbers.normalize("(022) 2345.6789")).isEqualTo("02223456789");
		assertThat(PhoneNumbers.normalize("  9876543  ")).isEqualTo("9876543");
		assertThat(PhoneNumbers.normalize("123456789012345")).isEqualTo("123456789012345");
	}

	@Test
	void refusesEverythingElse() {
		for (String bad : new String[] { null, "", "   ", "123456", "1234567890123456", "98765abc10", "++9876543210",
				"98+76543210", "#9876543210" }) {
			assertThatThrownBy(() -> PhoneNumbers.normalize(bad)).isInstanceOf(ApiException.class)
				.satisfies(ex -> assertThat(((ApiException) ex).getErrorCode()).isEqualTo(ErrorCode.INVALID_PHONE));
		}
	}

}
