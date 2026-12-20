package com.sm.spendly.fund;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.ResultActions;

import com.sm.spendly.TestcontainersConfiguration;

/**
 * User A vs user B (AGENTS.md section 11): B can't see or change anything of A's, and
 * every attempt looks exactly like "not found", so B can't even learn the ids exist.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FundOwnershipTest extends FundTestSupport {

	@Test
	void otherUser_cannotSeeOrTouchAnything() throws Exception {
		String a = newUser();
		String b = newUser();
		String fundId = fund(a, "A's fund");
		String person = contributor(a, fundId, "9876543210", "Ravi");
		String given = contribution(a, fundId, person, "100");
		String paid = spend(a, fundId, "10", "Tea");
		String base = "/api/v1/funds/" + fundId;

		get_(b, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(0));
		fundNotFound(get_(b, base));
		fundNotFound(get_(b, base + "/summary"));
		fundNotFound(patch_(b, base, "{ \"name\": \"Mine now\" }"));
		fundNotFound(post_(b, base + "/close", null));
		fundNotFound(post_(b, base + "/reopen", null));
		fundNotFound(delete_(b, base));
		fundNotFound(post_(b, base + "/restore", null));

		fundNotFound(get_(b, base + "/contributors"));
		fundNotFound(post_(b, base + "/contributors", "{ \"id\": \"%s\", \"phone\": \"9000000000\" }".formatted(newId())));
		fundNotFound(patch_(b, base + "/contributors/" + person, "{ \"name\": \"X\" }"));
		fundNotFound(delete_(b, base + "/contributors/" + person));

		fundNotFound(get_(b, base + "/contributions"));
		fundNotFound(post_(b, base + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "amount": "1", "occurredAt": "%s" }"""
			.formatted(newId(), person, now())));
		fundNotFound(patch_(b, base + "/contributions/" + given, "{ \"amount\": \"1\" }"));
		fundNotFound(delete_(b, base + "/contributions/" + given));
		fundNotFound(post_(b, base + "/contributions/" + given + "/restore", null));

		fundNotFound(get_(b, base + "/spends"));
		fundNotFound(patch_(b, base + "/spends/" + paid, "{ \"amount\": \"1\" }"));
		fundNotFound(delete_(b, base + "/spends/" + paid));
		fundNotFound(post_(b, base + "/spends/" + paid + "/restore", null));

		// Nothing changed for A.
		get_(a, base).andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("A's fund"))
			.andExpect(jsonPath("$.collected").value("100.00"))
			.andExpect(jsonPath("$.spent").value("10.00"));
	}

	@Test
	void otherUsersChildIds_areNotFound_evenThroughOwnFund() throws Exception {
		String a = newUser();
		String b = newUser();
		String fundA = fund(a, "A");
		String person = contributor(a, fundA, "9876543210", "Ravi");
		String given = contribution(a, fundA, person, "100");
		String fundB = fund(b, "B");

		post_(b, "/api/v1/funds/" + fundB + "/contributions", """
				{ "id": "%s", "contributorId": "%s", "amount": "1", "occurredAt": "%s" }"""
			.formatted(newId(), person, now()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CONTRIBUTOR_NOT_FOUND"));
		patch_(b, "/api/v1/funds/" + fundB + "/contributions/" + given, "{ \"amount\": \"1\" }")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CONTRIBUTION_NOT_FOUND"));
	}

	@Test
	void creatingWithAnotherUsersId_is409_andChangesNothing() throws Exception {
		String a = newUser();
		String b = newUser();
		String fundId = fund(a, "A's fund");

		post_(b, "/api/v1/funds", "{ \"id\": \"%s\", \"name\": \"A's fund\" }".formatted(fundId))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ID_CONFLICT"));

		get_(b, "/api/v1/funds").andExpect(jsonPath("$.items.length()").value(0));
		get_(a, "/api/v1/funds/" + fundId).andExpect(status().isOk());
	}

	private static void fundNotFound(ResultActions result) throws Exception {
		result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FUND_NOT_FOUND"));
	}

}
