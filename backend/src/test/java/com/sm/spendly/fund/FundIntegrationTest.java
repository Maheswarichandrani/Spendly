package com.sm.spendly.fund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import jakarta.persistence.EntityManagerFactory;

import com.jayway.jsonpath.JsonPath;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.sm.spendly.TestcontainersConfiguration;

/**
 * Funds over HTTP against real Postgres. Hibernate statistics are on for this class only,
 * to count SQL statements in the "no N+1" test.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FundIntegrationTest extends FundTestSupport {

	@Autowired
	EntityManagerFactory entityManagerFactory;

	// ------------------------------------------------------------------ create

	@Test
	void createFund_returns201_withZeroTotals() throws Exception {
		String token = newUser();
		String id = newId();

		post_(token, "/api/v1/funds", """
				{ "id": "%s", "name": "  Diwali collection  ", "target": "10000", "note": "Street fund" }"""
			.formatted(id))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.id").value(id))
			.andExpect(jsonPath("$.name").value("Diwali collection"))
			.andExpect(jsonPath("$.target").value("10000.00"))
			.andExpect(jsonPath("$.status").value("OPEN"))
			.andExpect(jsonPath("$.collected").value("0.00"))
			.andExpect(jsonPath("$.spent").value("0.00"))
			.andExpect(jsonPath("$.balance").value("0.00"))
			.andExpect(jsonPath("$.contributorCount").value(0))
			.andExpect(jsonPath("$.lastActivityAt").doesNotExist());

		get_(token, "/api/v1/funds/" + id).andExpect(status().isOk());
	}

	@Test
	void createFund_sameIdSameBody_returns200_noDuplicate() throws Exception {
		String token = newUser();
		String body = "{ \"id\": \"%s\", \"name\": \"Trip\", \"target\": \"500\" }".formatted(newId());

		post_(token, "/api/v1/funds", body).andExpect(status().isCreated());
		// "500.00" is the same target as "500".
		post_(token, "/api/v1/funds", body.replace("\"500\"", "\"500.00\"")).andExpect(status().isOk());

		get_(token, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(1));
	}

	@Test
	void createFund_sameIdDifferentBody_returns422() throws Exception {
		String token = newUser();
		String id = newId();
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"Trip\" }".formatted(id))
			.andExpect(status().isCreated());

		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"Other\" }".formatted(id))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
	}

	@Test
	void createFund_invalidInput_returns400() throws Exception {
		String token = newUser();
		post_(token, "/api/v1/funds", "{ \"name\": \"No id\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"   \" }".formatted(newId()))
			.andExpect(status().isBadRequest());
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"%s\" }".formatted(newId(), "x".repeat(61)))
			.andExpect(status().isBadRequest());
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"T\", \"target\": \"0\" }".formatted(newId()))
			.andExpect(status().isBadRequest());
	}

	@Test
	void missingIdempotencyKey_returns400() throws Exception {
		String token = newUser();
		call(token, post("/api/v1/funds").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"id\": \"%s\", \"name\": \"T\" }".formatted(newId())))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
		call(token, post("/api/v1/funds").header("Idempotency-Key", "short").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"id\": \"%s\", \"name\": \"T\" }".formatted(newId())))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		get_(token, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(0));
	}

	@Test
	void createFund_overLimit_returns422() throws Exception {
		String token = newUser();
		for (int i = 0; i < 100; i++) {
			fund(token, "Fund " + i);
		}
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"One too many\" }".formatted(newId()))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("FUND_LIMIT_REACHED"));
	}

	// -------------------------------------------------------------------- edit

	@Test
	void patchFund_changesFields_clearTargetAndNote() throws Exception {
		String token = newUser();
		String id = newId();
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"Trip\", \"target\": \"500\", \"note\": \"Goa\" }"
			.formatted(id)).andExpect(status().isCreated());

		patch_(token, "/api/v1/funds/" + id, "{ \"name\": \"Goa trip\", \"target\": \"750.5\" }")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Goa trip"))
			.andExpect(jsonPath("$.target").value("750.50"))
			.andExpect(jsonPath("$.note").value("Goa"));

		patch_(token, "/api/v1/funds/" + id, "{ \"clearTarget\": true, \"note\": \"\" }")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.target").doesNotExist())
			.andExpect(jsonPath("$.note").doesNotExist())
			.andExpect(jsonPath("$.name").value("Goa trip"));

		patch_(token, "/api/v1/funds/" + id, "{ \"clearTarget\": true, \"target\": \"1\" }")
			.andExpect(status().isUnprocessableContent());
	}

	@Test
	void closedFund_rejectsPatchAndChildWrites_422() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		String given = contribution(token, fundId, person, "100");
		String paid = spend(token, fundId, "10", "Flowers");

		post_(token, "/api/v1/funds/" + fundId + "/close", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CLOSED"));

		String base = "/api/v1/funds/" + fundId;
		expectClosed(patch_(token, base, "{ \"name\": \"X\" }"));
		expectClosed(post_(token, base + "/contributors",
				"{ \"id\": \"%s\", \"phone\": \"9999999999\" }".formatted(newId())));
		expectClosed(patch_(token, base + "/contributors/" + person, "{ \"name\": \"R\" }"));
		expectClosed(delete_(token, base + "/contributors/" + person));
		expectClosed(post_(token, base + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "amount": "1", "occurredAt": "%s" }"""
			.formatted(newId(), person, now())));
		expectClosed(patch_(token, base + "/contributions/" + given, "{ \"amount\": \"5\" }"));
		expectClosed(delete_(token, base + "/contributions/" + given));
		expectClosed(post_(token, base + "/contributions/" + given + "/restore", null));
		expectClosed(post_(token, base + "/spends", """
				{ "id": "%s", "amount": "1", "reason": "X", "occurredAt": "%s" }""".formatted(newId(), now())));
		expectClosed(patch_(token, base + "/spends/" + paid, "{ \"amount\": \"5\" }"));
		expectClosed(delete_(token, base + "/spends/" + paid));

		// Reads still work.
		get_(token, base).andExpect(jsonPath("$.collected").value("100.00"));
		get_(token, base + "/summary").andExpect(status().isOk());
	}

	@Test
	void closeTwice_isNoOp_reopen_allowsWritesAgain() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		post_(token, "/api/v1/funds/" + fundId + "/close", null).andExpect(status().isOk());
		post_(token, "/api/v1/funds/" + fundId + "/close", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CLOSED"));

		post_(token, "/api/v1/funds/" + fundId + "/reopen", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("OPEN"));
		spend(token, fundId, "5", "Tea");
	}

	// ----------------------------------------------------------- delete / undo

	@Test
	void deleteFund_hidesFromListAndGet_childEndpoints404() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");

		delete_(token, "/api/v1/funds/" + fundId).andExpect(status().isNoContent());
		delete_(token, "/api/v1/funds/" + fundId).andExpect(status().isNoContent());

		get_(token, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(0));
		expectFundNotFound(get_(token, "/api/v1/funds/" + fundId));
		expectFundNotFound(get_(token, "/api/v1/funds/" + fundId + "/summary"));
		expectFundNotFound(get_(token, "/api/v1/funds/" + fundId + "/contributors"));
		expectFundNotFound(get_(token, "/api/v1/funds/" + fundId + "/contributions"));
		expectFundNotFound(get_(token, "/api/v1/funds/" + fundId + "/spends"));
		expectFundNotFound(post_(token, "/api/v1/funds/" + fundId + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "amount": "1", "occurredAt": "%s" }"""
			.formatted(newId(), person, now())));
		expectFundNotFound(patch_(token, "/api/v1/funds/" + fundId, "{ \"name\": \"X\" }"));
	}

	@Test
	void restoreFund_bringsBackTotals() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Temple");
		String person = contributor(token, fundId, "9876543210", "Ravi");
		contribution(token, fundId, person, "250");

		delete_(token, "/api/v1/funds/" + fundId).andExpect(status().isNoContent());
		post_(token, "/api/v1/funds/" + fundId + "/restore", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.collected").value("250.00"))
			.andExpect(jsonPath("$.contributorCount").value(1));
		get_(token, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(1));
	}

	// -------------------------------------------------------------------- list

	@Test
	void listFunds_filtersByStatus_paginatesWithoutGaps() throws Exception {
		String token = newUser();
		Set<String> created = new LinkedHashSet<>();
		for (int i = 0; i < 5; i++) {
			created.add(fund(token, "Fund " + i));
		}
		String closed = created.iterator().next();
		post_(token, "/api/v1/funds/" + closed + "/close", null).andExpect(status().isOk());

		List<String> seen = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get("/api/v1/funds").param("limit", "2");
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			String page = json(call(token, request).andExpect(status().isOk()));
			seen.addAll(JsonPath.read(page, "$.items[*].id"));
			cursor = JsonPath.read(page, "$.nextCursor");
		}
		while (cursor != null);

		assertThat(seen).hasSize(5).containsExactlyInAnyOrderElementsOf(created);
		// Newest created first: the last one made comes first.
		assertThat(seen.get(0)).isEqualTo(new ArrayList<>(created).get(4));

		get_(token, "/api/v1/funds?status=CLOSED").andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].id").value(closed));
		get_(token, "/api/v1/funds?status=OPEN").andExpect(jsonPath("$.items.length()").value(4));
		get_(token, "/api/v1/funds?cursor=garbage").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
	}

	/**
	 * The page's totals come from a fixed number of grouped queries, whatever the number of
	 * funds on it. With an N+1 bug, 12 funds would need many more statements than 2.
	 */
	@Test
	void listFunds_totalsUseAFixedNumberOfQueries() throws Exception {
		String few = newUser();
		String many = newUser();
		for (int i = 0; i < 2; i++) {
			withActivity(few, fund(few, "F" + i));
		}
		for (int i = 0; i < 12; i++) {
			withActivity(many, fund(many, "M" + i));
		}

		long fewStatements = statementsFor(few);
		long manyStatements = statementsFor(many);

		assertThat(manyStatements).isEqualTo(fewStatements);
	}

	// ----------------------------------------------------------------- summary

	@Test
	void summary_totalsTopContributorsSpendByReason_targetProgress() throws Exception {
		String token = newUser();
		String fundId = newId();
		post_(token, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"Diwali\", \"target\": \"10000\" }"
			.formatted(fundId)).andExpect(status().isCreated());

		String ravi = contributor(token, fundId, "+91 98765-43210", "Ravi");
		String sita = contributor(token, fundId, "9000000001", "Sita");
		contributor(token, fundId, "9000000002", "Nobody yet");
		contribution(token, fundId, ravi, "1500");
		contribution(token, fundId, ravi, "1000");
		contribution(token, fundId, sita, "500");
		// Different times on purpose: the label shown is the spelling of the latest spend.
		spendAt(token, fundId, "300", "lamps", "2026-12-01T10:00:00Z");
		spendAt(token, fundId, "500", "Lamps", "2026-12-02T10:00:00Z");
		spend(token, fundId, "1200", "Sound system");

		get_(token, "/api/v1/funds/" + fundId)
			.andExpect(jsonPath("$.collected").value("3000.00"))
			.andExpect(jsonPath("$.spent").value("2000.00"))
			.andExpect(jsonPath("$.balance").value("1000.00"))
			.andExpect(jsonPath("$.contributorCount").value(3))
			.andExpect(jsonPath("$.lastActivityAt").exists());

		get_(token, "/api/v1/funds/" + fundId + "/summary")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.fundId").value(fundId))
			.andExpect(jsonPath("$.collected").value("3000.00"))
			.andExpect(jsonPath("$.targetProgress").value("0.30"))
			.andExpect(jsonPath("$.contributorCount").value(3))
			.andExpect(jsonPath("$.contributionCount").value(3))
			.andExpect(jsonPath("$.largestContribution").value("1500.00"))
			.andExpect(jsonPath("$.topContributors.length()").value(2))
			.andExpect(jsonPath("$.topContributors[0].contributorId").value(ravi))
			.andExpect(jsonPath("$.topContributors[0].name").value("Ravi"))
			.andExpect(jsonPath("$.topContributors[0].phone").value("+919876543210"))
			.andExpect(jsonPath("$.topContributors[0].total").value("2500.00"))
			.andExpect(jsonPath("$.topContributors[1].contributorId").value(sita))
			.andExpect(jsonPath("$.spendByReason.length()").value(2))
			.andExpect(jsonPath("$.spendByReason[0].reason").value("Sound system"))
			.andExpect(jsonPath("$.spendByReason[0].share").value("0.60"))
			// "lamps" and "Lamps" are one reason, shown with the latest spelling.
			.andExpect(jsonPath("$.spendByReason[1].reason").value("Lamps"))
			.andExpect(jsonPath("$.spendByReason[1].total").value("800.00"))
			.andExpect(jsonPath("$.spendByReason[1].share").value("0.40"));
	}

	@Test
	void summary_noTarget_progressNull_negativeBalanceAllowed() throws Exception {
		String token = newUser();
		String fundId = fund(token, "Kitty");
		spend(token, fundId, "75", "Snacks");

		get_(token, "/api/v1/funds/" + fundId + "/summary")
			.andExpect(jsonPath("$.targetProgress").doesNotExist())
			.andExpect(jsonPath("$.largestContribution").doesNotExist())
			.andExpect(jsonPath("$.balance").value("-75.00"))
			.andExpect(jsonPath("$.topContributors.length()").value(0))
			.andExpect(jsonPath("$.spendByReason[0].share").value("1.00"));
	}

	// ----------------------------------------------------------------- helpers

	private void spendAt(String token, String fundId, String amount, String reason, String at) throws Exception {
		post_(token, "/api/v1/funds/" + fundId + "/spends", """
				{ "id": "%s", "amount": "%s", "reason": "%s", "occurredAt": "%s" }"""
			.formatted(newId(), amount, reason, at)).andExpect(status().isCreated());
	}

	private void withActivity(String token, String fundId) throws Exception {
		String person = contributor(token, fundId, "9876543210", "P");
		contribution(token, fundId, person, "10");
		spend(token, fundId, "1", "Tea");
	}

	private long statementsFor(String token) throws Exception {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		get_(token, "/api/v1/funds?limit=100").andExpect(status().isOk());
		return statistics.getPrepareStatementCount();
	}

	private static void expectClosed(org.springframework.test.web.servlet.ResultActions result) throws Exception {
		result.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("FUND_CLOSED"));
	}

	private static void expectFundNotFound(org.springframework.test.web.servlet.ResultActions result)
			throws Exception {
		result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FUND_NOT_FOUND"));
	}

}
