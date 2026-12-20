package com.sm.spendly.fund;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** HTTP helpers shared by the fund tests. Each test makes its own user, so tests never collide. */
abstract class FundTestSupport {

	private static final String PASSWORD = "correct-horse-42";

	@Autowired
	MockMvc mockMvc;

	String newUser() throws Exception {
		String email = "fund-" + UUID.randomUUID() + "@mail.com";
		mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{ "name": "Fund Test", "email": "%s", "password": "%s" }
				""".formatted(email, PASSWORD))).andExpect(status().isCreated());
		String json = mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"email\": \"%s\", \"password\": \"%s\" }".formatted(email, PASSWORD)))
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(json, "$.accessToken");
	}

	static String newId() {
		return UUID.randomUUID().toString();
	}

	static String now() {
		return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
	}

	/** Creates a fund and returns its id. */
	String fund(String token, String name) throws Exception {
		String id = newId();
		write(token, post("/api/v1/funds"), "{ \"id\": \"%s\", \"name\": \"%s\" }".formatted(id, name))
			.andExpect(status().isCreated());
		return id;
	}

	String contributor(String token, String fundId, String phone, String name) throws Exception {
		String id = newId();
		write(token, post("/api/v1/funds/" + fundId + "/contributors"),
				"{ \"id\": \"%s\", \"phone\": \"%s\", \"name\": \"%s\" }".formatted(id, phone, name))
			.andExpect(status().isCreated());
		return id;
	}

	String contribution(String token, String fundId, String contributorId, String amount) throws Exception {
		return contributionAt(token, fundId, contributorId, amount, now());
	}

	String contributionAt(String token, String fundId, String contributorId, String amount, String at)
			throws Exception {
		String id = newId();
		write(token, post("/api/v1/funds/" + fundId + "/contributions"), """
				{ "id": "%s", "contributorId": "%s", "amount": "%s", "occurredAt": "%s" }"""
			.formatted(id, contributorId, amount, at)).andExpect(status().isCreated());
		return id;
	}

	String spend(String token, String fundId, String amount, String reason) throws Exception {
		String id = newId();
		write(token, post("/api/v1/funds/" + fundId + "/spends"), """
				{ "id": "%s", "amount": "%s", "reason": "%s", "occurredAt": "%s" }"""
			.formatted(id, amount, reason, now())).andExpect(status().isCreated());
		return id;
	}

	/** A write: JSON body (may be null) and a fresh Idempotency-Key, as the app sends. */
	ResultActions write(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
		request.header("Idempotency-Key", newId());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return call(token, request);
	}

	ResultActions post_(String token, String path, String body) throws Exception {
		return write(token, post(path), body);
	}

	ResultActions patch_(String token, String path, String body) throws Exception {
		return write(token, patch(path), body);
	}

	ResultActions delete_(String token, String path) throws Exception {
		return write(token, delete(path), null);
	}

	ResultActions get_(String token, String path) throws Exception {
		return call(token, get(path));
	}

	ResultActions call(String token, MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
	}

	static String json(ResultActions result) throws Exception {
		return result.andReturn().getResponse().getContentAsString();
	}

}
