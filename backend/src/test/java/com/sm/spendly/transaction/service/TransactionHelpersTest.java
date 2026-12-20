package com.sm.spendly.transaction.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.web.InstantIdCursor;
import com.sm.spendly.transaction.dto.CreateTransactionRequest;
import com.sm.spendly.transaction.entity.TransactionKind;

/** Plain unit tests for BalanceEffects, IdempotencyHash and InstantIdCursor. No Spring. */
class TransactionHelpersTest {

	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final UUID CATEGORY = UUID.randomUUID();

	// ------------------------------------------------------------ BalanceEffects

	@Test
	void effects_followTheMoneyMovementRule() {
		assertThat(BalanceEffects.of(TransactionKind.INCOME, new BigDecimal("10"), A, null))
			.containsExactly(Map.entry(A, new BigDecimal("10")));
		assertThat(BalanceEffects.of(TransactionKind.EXPENSE, new BigDecimal("10"), A, null))
			.containsExactly(Map.entry(A, new BigDecimal("-10")));
		assertThat(BalanceEffects.of(TransactionKind.TRANSFER, new BigDecimal("10"), B, A))
			.containsExactly(Map.entry(A, new BigDecimal("10")), Map.entry(B, new BigDecimal("-10")));
	}

	@Test
	void difference_isAfterMinusBefore_withoutZeros() {
		var before = BalanceEffects.of(TransactionKind.EXPENSE, new BigDecimal("250"), A, null);
		var sameAmount = BalanceEffects.of(TransactionKind.EXPENSE, new BigDecimal("250.0000"), A, null);
		var bigger = BalanceEffects.of(TransactionKind.EXPENSE, new BigDecimal("300"), A, null);
		var otherAccount = BalanceEffects.of(TransactionKind.EXPENSE, new BigDecimal("250"), B, null);

		assertThat(BalanceEffects.difference(before, sameAmount)).isEmpty();
		assertThat(BalanceEffects.difference(before, bigger)).containsExactly(Map.entry(A, new BigDecimal("-50")));
		assertThat(BalanceEffects.difference(before, otherAccount))
			.containsExactly(Map.entry(A, new BigDecimal("250")), Map.entry(B, new BigDecimal("-250")));
	}

	@Test
	void negate_flipsEveryDelta() {
		var effects = BalanceEffects.of(TransactionKind.TRANSFER, new BigDecimal("5"), A, B);
		assertThat(BalanceEffects.negate(effects))
			.containsExactly(Map.entry(A, new BigDecimal("5")), Map.entry(B, new BigDecimal("-5")));
	}

	// ----------------------------------------------------------- IdempotencyHash

	@Test
	void hash_ignoresTrailingZeros_butNotRealDifferences() {
		String base = IdempotencyHash.of(request("250", "Lunch"));
		assertThat(base).matches("[0-9a-f]{64}");
		assertThat(IdempotencyHash.of(request("250.00", "Lunch"))).isEqualTo(base);
		assertThat(IdempotencyHash.of(request("251", "Lunch"))).isNotEqualTo(base);
		assertThat(IdempotencyHash.of(request("250", "Dinner"))).isNotEqualTo(base);
		assertThat(IdempotencyHash.of(request("250", null))).isNotEqualTo(base);
	}

	// --------------------------------------------------------- InstantIdCursor

	@Test
	void cursor_roundTrips() {
		var cursor = new InstantIdCursor(Instant.parse("2026-12-15T07:30:00.123456Z"), A);
		assertThat(InstantIdCursor.decode(cursor.encode())).isEqualTo(cursor);
		assertThat(cursor.encode()).doesNotContain("=", "+", "/");
	}

	@Test
	void cursor_garbage_isA400() {
		for (String bad : new String[] { "abc", "!!!", "bm8tYmFy", "MjAyNnxub3QtYS11dWlk" }) {
			assertThatThrownBy(() -> InstantIdCursor.decode(bad)).isInstanceOf(BadRequestException.class);
		}
	}

	private static CreateTransactionRequest request(String amount, String note) {
		return new CreateTransactionRequest(TransactionKind.EXPENSE, new BigDecimal(amount), A, null, CATEGORY, null,
				note);
	}

}
