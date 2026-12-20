package com.sm.spendly.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.sm.spendly.TestcontainersConfiguration;
import com.sm.spendly.fund.entity.Fund;
import com.sm.spendly.fund.repository.FundRepository;

/**
 * Proves why ClientIdEntity implements Persistable: with an id we chose, save() still
 * INSERTs (persist), so saving a second object with the same id fails instead of silently
 * overwriting the first row (what merge would do).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ClientIdEntityTest {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	FundRepository fundRepository;

	@Test
	void isNew_untilStored_thenFalse_alsoWhenLoaded() throws Exception {
		UUID userId = newUserId();
		Fund fund = new Fund(UUID.randomUUID(), userId, "Fresh", null, null);
		assertThat(fund.isNew()).isTrue();

		Fund saved = fundRepository.saveAndFlush(fund);
		assertThat(saved).isSameAs(fund);
		assertThat(saved.isNew()).isFalse();

		Fund loaded = fundRepository.findById(fund.getId()).orElseThrow();
		assertThat(loaded).isNotSameAs(fund);
		assertThat(loaded.isNew()).isFalse();
	}

	@Test
	void savingASecondObjectWithTheSameId_failsInsteadOfOverwriting() throws Exception {
		UUID userId = newUserId();
		UUID id = UUID.randomUUID();
		fundRepository.saveAndFlush(new Fund(id, userId, "Original", null, null));

		assertThatThrownBy(() -> fundRepository.saveAndFlush(new Fund(id, userId, "Impostor", null, null)))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(fundRepository.findById(id).orElseThrow().getName()).isEqualTo("Original");
	}

	private UUID newUserId() throws Exception {
		String email = "cid-" + UUID.randomUUID() + "@mail.com";
		mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{ "name": "Id Test", "email": "%s", "password": "correct-horse-42" }""".formatted(email)))
			.andExpect(status().isCreated());
		String login = mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"email\": \"%s\", \"password\": \"correct-horse-42\" }".formatted(email)))
			.andReturn().getResponse().getContentAsString();
		String token = JsonPath.read(login, "$.accessToken");
		String me = mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(me, "$.id"));
	}

}
