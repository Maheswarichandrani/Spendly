package com.sm.spendly.transaction.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import com.sm.spendly.transaction.dto.CreateTransactionRequest;

/**
 * A fingerprint of a create request, stored next to its Idempotency-Key. When the same key
 * comes again, equal hashes mean "the same request retried" (return the stored row);
 * different hashes mean "a different request reusing the key" (422).
 *
 * <p>Built from a canonical text, so harmless differences don't count: "250", "250.0" and
 * 250 are the same amount (stripTrailingZeros), and JSON field order doesn't matter.
 */
final class IdempotencyHash {

	private IdempotencyHash() {
	}

	static String of(CreateTransactionRequest request) {
		String canonical = String.join("|",
				request.kind().name(),
				request.amount().stripTrailingZeros().toPlainString(),
				request.accountId().toString(),
				Objects.toString(request.destinationAccountId(), ""),
				Objects.toString(request.categoryId(), ""),
				// No occurredAt = "now", which differs on every retry; leave it out then.
				Objects.toString(request.occurredAt(), ""),
				Objects.toString(request.note(), ""));
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is required by every JVM", ex);
		}
	}

}
