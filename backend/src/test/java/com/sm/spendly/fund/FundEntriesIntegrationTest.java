package com.sm.spendly.fund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.sm.spendly.TestcontainersConfiguration;

/** Contributors, contributions and spends over HTTP against real Postgres. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FundEntriesIntegrationTest extends FundTestSupport {

	// ------------------------------------------------------------ contributors

	@Test
	void addContributor_normalizesPhone_201() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String id = newId();

		post_(token, "/api/v1/funds/" + fundId + "/contributors",
				"{ \"id\": \"%s\", \"phone\": \"+91 (98765) 432-10\", \"name\": \" Ravi \" }".formatted(id))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.fundId").value(fundId))
			.andExpect(jsonPath("$.phone").value("+919876543210"))
			.andExpect(jsonPath("$.name").value("Ravi"))
			.andExpect(jsonPath("$.total").value("0.00"))
			.andExpect(jsonPath("$.contributionCount").value(0))
			.andExpect(jsonPath("$.lastContributionAt").doesNotExist());
	}

	@Test
	void addContributor_invalidPhone_400() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		for (String bad : new String[] { "12ab5678", "123456", "+1234567890123456", "++919876543210", "" }) {
			post_(token, "/api/v1/funds/" + fundId + "/contributors",
					"{ \"id\": \"%s\", \"phone\": \"%s\" }".formatted(newId(), bad))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_PHONE"));
		}
	}

	@Test
	void duplicatePhone_409_evenWrittenDifferently() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		contributor(token, fundId, "9876543210", "Ravi");

		post_(token, "/api/v1/funds/" + fundId + "/contributors",
				"{ \"id\": \"%s\", \"phone\": \"98765 43210\" }".formatted(newId()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CONTRIBUTOR_PHONE_TAKEN"));

		// The same phone in another fund is fine.
		contributor(token, fund(token, "Other"), "9876543210", "Ravi");
	}

	@Test
	void addContributor_replay_200_differentBody_422() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String body = "{ \"id\": \"%s\", \"phone\": \"9876543210\", \"name\": \"Ravi\" }".formatted(newId());

		post_(token, "/api/v1/funds/" + fundId + "/contributors", body).andExpect(status().isCreated());
		post_(token, "/api/v1/funds/" + fundId + "/contributors", body).andExpect(status().isOk());
		post_(token, "/api/v1/funds/" + fundId + "/contributors", body.replace("Ravi", "Sita"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

		get_(token, "/api/v1/funds/" + fundId + "/contributors").andExpect(jsonPath("$.items.length()").value(1));
	}

	@Test
	void contributorOverLimit_422() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Big");
		for (int i = 0; i < 500; i++) {
			contributor(token, fundId, String.valueOf(9000000000L + i), "P" + i);
		}
		post_(token, "/api/v1/funds/" + fundId + "/contributors",
				"{ \"id\": \"%s\", \"phone\": \"8000000000\" }".formatted(newId()))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("CONTRIBUTOR_LIMIT_REACHED"));
	}

	@Test
	void renameContributor_andClearName() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String path = "/api/v1/funds/" + fundId + "/contributors/" + person;

		patch_(token, path, "{ \"name\": \"Ravi K\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Ravi K"));
		patch_(token, path, "{ \"name\": \"\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.name").doesNotExist())
			.andExpect(jsonPath("$.phone").value("9876543210"));
	}

	@Test
	void removeContributor_withLiveContributions_409() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		contribution(token, fundId, person, "100");

		delete_(token, "/api/v1/funds/" + fundId + "/contributors/" + person)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CONTRIBUTOR_HAS_CONTRIBUTIONS"));
	}

	@Test
	void removeContributor_withOnlyDeleted_204_andPurgesThem() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String given = contribution(token, fundId, person, "100");
		delete_(token, "/api/v1/funds/" + fundId + "/contributions/" + given).andExpect(status().isNoContent());

		delete_(token, "/api/v1/funds/" + fundId + "/contributors/" + person).andExpect(status().isNoContent());

		get_(token, "/api/v1/funds/" + fundId + "/contributors").andExpect(jsonPath("$.items.length()").value(0));
		// The deleted contribution is gone for good: restore can't find it.
		post_(token, "/api/v1/funds/" + fundId + "/contributions/" + given + "/restore", null)
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CONTRIBUTION_NOT_FOUND"));
		// The phone is free again.
		contributor(token, fundId, "9876543210", "Ravi again");
	}

	@Test
	void listContributors_paginates_withTotals() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		List<String> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(contributor(token, fundId, String.valueOf(9100000000L + i), "P" + i));
		}
		contribution(token, fundId, created.get(0), "40");
		contribution(token, fundId, created.get(0), "60");

		List<String> seen = pageThrough(token, "/api/v1/funds/" + fundId + "/contributors");
		assertThat(seen).containsExactlyElementsOf(created);

		get_(token, "/api/v1/funds/" + fundId + "/contributors?limit=1")
			.andExpect(jsonPath("$.items[0].total").value("100.00"))
			.andExpect(jsonPath("$.items[0].contributionCount").value(2))
			.andExpect(jsonPath("$.items[0].lastContributionAt").exists());
	}

	// ----------------------------------------------------------- contributions

	@Test
	void addContribution_updatesFundAndContributorTotals() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String id = newId();

		post_(token, "/api/v1/funds/" + fundId + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "amount": "2500.5", "occurredAt": "2026-12-01T10:00:00Z",
				  "note": " Cash " }""".formatted(id, person))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.contributorId").value(person))
			.andExpect(jsonPath("$.amount").value("2500.50"))
			.andExpect(jsonPath("$.occurredAt").value("2026-12-01T10:00:00Z"))
			.andExpect(jsonPath("$.note").value("Cash"));

		get_(token, "/api/v1/funds/" + fundId)
			.andExpect(jsonPath("$.collected").value("2500.50"))
			.andExpect(jsonPath("$.lastActivityAt").value("2026-12-01T10:00:00Z"));
		get_(token, "/api/v1/funds/" + fundId + "/contributors")
			.andExpect(jsonPath("$.items[0].total").value("2500.50"));
	}

	@Test
	void addContribution_replay_200() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String body = """
				{ "id": "%s", "contributorId": "%s", "amount": "10", "occurredAt": "2026-12-01T10:00:00.123456789Z" }"""
			.formatted(newId(), person);

		post_(token, "/api/v1/funds/" + fundId + "/contributions", body).andExpect(status().isCreated());
		post_(token, "/api/v1/funds/" + fundId + "/contributions", body).andExpect(status().isOk());
		post_(token, "/api/v1/funds/" + fundId + "/contributions", body.replace("\"10\"", "\"11\""))
			.andExpect(status().isUnprocessableContent());

		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.collected").value("10.00"));
	}

	@Test
	void badAmount_400_AMOUNT_INVALID() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		for (String bad : new String[] { "0", "-5", "1.23456", "1234567890123456" }) {
			post_(token, "/api/v1/funds/" + fundId + "/contributions", """
					{ "id": "%s", "contributorId": "%s", "amount": "%s", "occurredAt": "%s" }"""
				.formatted(newId(), person, bad, now()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("AMOUNT_INVALID"));
		}
		post_(token, "/api/v1/funds/" + fundId + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "occurredAt": "%s" }""".formatted(newId(), person, now()))
			.andExpect(jsonPath("$.code").value("AMOUNT_INVALID"));
		post_(token, "/api/v1/funds/" + fundId + "/spends", """
				{ "id": "%s", "amount": "0.00001", "reason": "Tea", "occurredAt": "%s" }""".formatted(newId(), now()))
			.andExpect(jsonPath("$.code").value("AMOUNT_INVALID"));
	}

	@Test
	void addContribution_unknownOrOtherFundsContributor_404() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String otherFund = fund(token, "Other");
		String outsider = contributor(token, otherFund, "9876543210", "Ravi");

		for (String contributorId : new String[] { newId(), outsider }) {
			post_(token, "/api/v1/funds/" + fundId + "/contributions", """
					{ "id": "%s", "contributorId": "%s", "amount": "1", "occurredAt": "%s" }"""
				.formatted(newId(), contributorId, now()))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("CONTRIBUTOR_NOT_FOUND"));
		}
	}

	@Test
	void sameIdUnderAnotherFund_409_ID_CONFLICT() throws Exception {
		String token = newUser();
		String fundA = fund(token, "A");
		String fundB = fund(token, "B");
		String id = newId();
		String body = "{ \"id\": \"%s\", \"amount\": \"1\", \"reason\": \"Tea\", \"occurredAt\": \"%s\" }"
			.formatted(id, now());

		post_(token, "/api/v1/funds/" + fundA + "/spends", body).andExpect(status().isCreated());
		post_(token, "/api/v1/funds/" + fundB + "/spends", body)
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ID_CONFLICT"));
	}

	@Test
	void editContribution_changesTotals() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String given = contribution(token, fundId, person, "100");
		String path = "/api/v1/funds/" + fundId + "/contributions/" + given;

		patch_(token, path, "{ \"amount\": \"150\", \"note\": \"UPI\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.amount").value("150.00"))
			.andExpect(jsonPath("$.note").value("UPI"));
		patch_(token, path, "{ \"note\": \"\" }").andExpect(jsonPath("$.note").doesNotExist());
		patch_(token, path, "{ \"amount\": \"0\" }").andExpect(jsonPath("$.code").value("AMOUNT_INVALID"));

		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.collected").value("150.00"));
	}

	@Test
	void deleteContribution_excludedFromSums_restoreBringsItBack() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		contribution(token, fundId, person, "100");
		String given = contribution(token, fundId, person, "40");
		String path = "/api/v1/funds/" + fundId + "/contributions/" + given;

		delete_(token, path).andExpect(status().isNoContent());
		delete_(token, path).andExpect(status().isNoContent());
		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.collected").value("100.00"));
		get_(token, "/api/v1/funds/" + fundId + "/contributions").andExpect(jsonPath("$.items.length()").value(1));
		get_(token, "/api/v1/funds/" + fundId + "/contributors").andExpect(jsonPath("$.items[0].total").value("100.00"))
			.andExpect(jsonPath("$.items[0].contributionCount").value(1));
		get_(token, "/api/v1/funds/" + fundId + "/summary").andExpect(jsonPath("$.contributionCount").value(1));
		patch_(token, path, "{ \"amount\": \"1\" }").andExpect(status().isNotFound());

		post_(token, path + "/restore", null).andExpect(status().isOk());
		post_(token, path + "/restore", null).andExpect(status().isOk());
		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.collected").value("140.00"));
	}

	@Test
	void listContributions_byContributor_newestFirst_cursor() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String ravi = contributor(token, fundId, "9876543210", "Ravi");
		String sita = contributor(token, fundId, "9000000001", "Sita");
		String oldest = contributionAt(token, fundId, ravi, "1", "2026-01-01T00:00:00Z");
		String tieA = contributionAt(token, fundId, ravi, "1", "2026-02-01T00:00:00Z");
		String tieB = contributionAt(token, fundId, ravi, "1", "2026-02-01T00:00:00Z");
		String newest = contributionAt(token, fundId, ravi, "1", "2026-03-01T00:00:00Z");
		contributionAt(token, fundId, sita, "1", "2026-04-01T00:00:00Z");

		List<String> seen = pageThrough(token, "/api/v1/funds/" + fundId + "/contributions?contributorId=" + ravi);
		assertThat(seen).hasSize(4).containsExactlyInAnyOrder(oldest, tieA, tieB, newest);
		assertThat(seen.get(0)).isEqualTo(newest);
		assertThat(seen.get(3)).isEqualTo(oldest);

		get_(token, "/api/v1/funds/" + fundId + "/contributions").andExpect(jsonPath("$.items.length()").value(5));
	}

	// ------------------------------------------------------------------ spends

	@Test
	void spends_crud() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String paid = spend(token, fundId, "800", "Lamps");
		String path = "/api/v1/funds/" + fundId + "/spends/" + paid;

		patch_(token, path, "{ \"amount\": \"900\", \"reason\": \"Lamps and oil\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.amount").value("900.00"))
			.andExpect(jsonPath("$.reason").value("Lamps and oil"));
		patch_(token, path, "{ \"reason\": \"   \" }").andExpect(status().isBadRequest());
		get_(token, "/api/v1/funds/" + fundId + "/spends").andExpect(jsonPath("$.items[0].id").value(paid));

		delete_(token, path).andExpect(status().isNoContent());
		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.spent").value("0.00"));
		get_(token, "/api/v1/funds/" + fundId + "/summary").andExpect(jsonPath("$.spendByReason.length()").value(0));
		post_(token, path + "/restore", null).andExpect(status().isOk());
		get_(token, "/api/v1/funds/" + fundId).andExpect(jsonPath("$.spent").value("900.00"));
	}

	@Test
	void spend_missingReason_400() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		post_(token, "/api/v1/funds/" + fundId + "/spends", """
				{ "id": "%s", "amount": "1", "occurredAt": "%s" }""".formatted(newId(), now()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void occurredAtOutOfBounds_400() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		for (String at : new String[] { "1999-12-31T23:59:59Z", "2999-01-01T00:00:00Z" }) {
			post_(token, "/api/v1/funds/" + fundId + "/spends", """
					{ "id": "%s", "amount": "1", "reason": "Tea", "occurredAt": "%s" }""".formatted(newId(), at))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}
	}

	// ----------------------------------------------------------------- helpers

	private List<String> pageThrough(String token, String path) throws Exception {
		List<String> seen = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get(path).param("limit", "2");
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			String page = json(call(token, request).andExpect(status().isOk()));
			seen.addAll(JsonPath.read(page, "$.items[*].id"));
			cursor = JsonPath.read(page, "$.nextCursor");
		}
		while (cursor != null);
		return seen;
	}

}
