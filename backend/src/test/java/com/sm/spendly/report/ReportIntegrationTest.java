package com.sm.spendly.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.sm.spendly.TestcontainersConfiguration;

/**
 * GET /reports/summary against real Postgres. Fixed dates go through period=CUSTOM in the
 * past, so the tests don't depend on what day they run.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReportIntegrationTest {

	private static final String PASSWORD = "correct-horse-42";

	private static final String MARCH_2025 = "/api/v1/reports/summary?period=CUSTOM&from=2025-03-01&to=2025-03-31";

	@Autowired
	MockMvc mockMvc;

	@Test
	void summary_countsOnlyIncomeAndExpense_notTransfers() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		String bank = account(token, "HDFC");
		record(token, expense(cash, category(token, "EXPENSE", "Food & Dining"), "250", "2025-03-10T08:00:00Z"));
		record(token, income(bank, category(token, "INCOME", "Salary"), "50000", "2025-03-01T08:00:00Z"));
		record(token, """
				{ "kind": "TRANSFER", "amount": "9999", "accountId": "%s", "destinationAccountId": "%s",
				  "occurredAt": "2025-03-05T08:00:00Z" }""".formatted(bank, cash));

		call(token, get(MARCH_2025)).andExpect(status().isOk())
			.andExpect(jsonPath("$.period.type").value("CUSTOM"))
			.andExpect(jsonPath("$.totals.income").value("50000.00"))
			.andExpect(jsonPath("$.totals.expense").value("250.00"))
			.andExpect(jsonPath("$.totals.net").value("49750.00"));
	}

	@Test
	void summary_ignoresDeletedTransactions() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		String food = category(token, "EXPENSE", "Food & Dining");
		record(token, expense(cash, food, "100", "2025-03-10T08:00:00Z"));
		String deleted = idOf(record(token, expense(cash, food, "900", "2025-03-11T08:00:00Z")));
		call(token, delete("/api/v1/transactions/" + deleted)).andExpect(status().isNoContent());

		call(token, get(MARCH_2025)).andExpect(jsonPath("$.totals.expense").value("100.00"));
	}

	@Test
	void summary_previousPeriod_andChangePercent() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		String food = category(token, "EXPENSE", "Food & Dining");
		String salary = category(token, "INCOME", "Salary");
		// Previous = the 31 days before March 1: Jan 29 .. Feb 28.
		record(token, expense(cash, food, "200", "2025-02-10T08:00:00Z"));
		record(token, expense(cash, food, "230", "2025-03-10T08:00:00Z"));
		record(token, income(cash, salary, "1000", "2025-03-01T08:00:00Z"));

		call(token, get(MARCH_2025))
			.andExpect(jsonPath("$.previous.from").value("2025-01-29"))
			.andExpect(jsonPath("$.previous.to").value("2025-02-28"))
			.andExpect(jsonPath("$.previousTotals.expense").value("200.00"))
			.andExpect(jsonPath("$.change.expensePercent").value(15.0))
			// Previous income was 0: no percentage.
			.andExpect(jsonPath("$.change.incomePercent").doesNotExist());
	}

	@Test
	void summary_usesTheUsersTimezone_forDayBoundaries() throws Exception {
		String token = newUser();
		call(token, patch("/api/v1/users/me").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"timezone\": \"Asia/Kolkata\" }")).andExpect(status().isOk());
		String cash = account(token, "Cash");
		String food = category(token, "EXPENSE", "Food & Dining");
		// 18:45Z on Feb 28 = 00:15 on March 1 in India: inside March.
		record(token, expense(cash, food, "10", "2025-02-28T18:45:00Z"));
		// 18:45Z on March 31 = 00:15 on April 1 in India: outside March.
		record(token, expense(cash, food, "1000", "2025-03-31T18:45:00Z"));

		call(token, get(MARCH_2025))
			.andExpect(jsonPath("$.totals.expense").value("10.00"))
			.andExpect(jsonPath("$.trend.points[0].date").value("2025-03-01"))
			.andExpect(jsonPath("$.trend.points[0].expense").value("10.00"));
	}

	@Test
	void thisMonth_countsATransactionMadeNow() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		call(token, post("/api/v1/transactions").header("Idempotency-Key", UUID.randomUUID().toString())
			.contentType(MediaType.APPLICATION_JSON).content("""
					{ "kind": "EXPENSE", "amount": "42", "accountId": "%s", "categoryId": "%s" }"""
				.formatted(cash, category(token, "EXPENSE", "Food & Dining")))).andExpect(status().isCreated());

		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		call(token, get("/api/v1/reports/summary"))
			.andExpect(jsonPath("$.period.type").value("THIS_MONTH"))
			.andExpect(jsonPath("$.period.from").value(today.withDayOfMonth(1).toString()))
			.andExpect(jsonPath("$.totals.expense").value("42.00"))
			.andExpect(jsonPath("$.trend.unit").value("DAY"))
			// Points run from the 1st up to today, not to the end of the month.
			.andExpect(jsonPath("$.trend.points.length()").value(today.getDayOfMonth()));
	}

	@Test
	void expenseByCategory_sortedWithPercent_andOtherAfterEight() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		List<String> names = List.of("Food & Dining", "Groceries", "Transport", "Fuel", "Shopping", "Bills & Utilities",
				"Rent", "Health", "Entertainment", "Education");
		// Food 100, Groceries 90, ... Education 10: total 550.
		for (int i = 0; i < names.size(); i++) {
			record(token, expense(cash, category(token, "EXPENSE", names.get(i)), String.valueOf(100 - i * 10),
					"2025-03-1" + (i % 9) + "T08:00:00Z"));
		}

		String json = call(token, get(MARCH_2025)).andReturn().getResponse().getContentAsString();
		List<String> sliceNames = JsonPath.read(json, "$.expenseByCategory[*].name");
		assertThat(sliceNames).hasSize(9).startsWith("Food & Dining", "Groceries").endsWith("Other");
		assertThat((String) JsonPath.read(json, "$.expenseByCategory[0].amount")).isEqualTo("100.00");
		assertThat((Double) JsonPath.read(json, "$.expenseByCategory[0].percent")).isEqualTo(18.2);
		// Other = Entertainment 20 + Education 10.
		assertThat((String) JsonPath.read(json, "$.expenseByCategory[8].amount")).isEqualTo("30.00");
		assertThat((Object) JsonPath.read(json, "$.expenseByCategory[8].categoryId")).isNull();
		assertThat((List<?>) JsonPath.read(json, "$.incomeByCategory")).isEmpty();
	}

	@Test
	void expenseByCategory_keepsArchivedCategoryNames() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		String rent = category(token, "EXPENSE", "Rent");
		record(token, expense(cash, rent, "15000", "2025-03-01T08:00:00Z"));
		call(token, post("/api/v1/categories/" + rent + "/archive")).andExpect(status().isOk());

		call(token, get(MARCH_2025))
			.andExpect(jsonPath("$.expenseByCategory[0].name").value("Rent"))
			.andExpect(jsonPath("$.expenseByCategory[0].icon").value("house"))
			.andExpect(jsonPath("$.expenseByCategory[0].percent").value(100.0));
	}

	@Test
	void trend_daily_hasEveryDay_includingEmptyOnes() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		record(token, expense(cash, category(token, "EXPENSE", "Food & Dining"), "5", "2025-03-03T08:00:00Z"));

		String json = call(token, get(MARCH_2025)).andReturn().getResponse().getContentAsString();
		List<String> dates = JsonPath.read(json, "$.trend.points[*].date");
		assertThat(dates).hasSize(31).startsWith("2025-03-01").endsWith("2025-03-31");
		assertThat((String) JsonPath.read(json, "$.trend.points[0].expense")).isEqualTo("0.00");
		assertThat((String) JsonPath.read(json, "$.trend.points[2].expense")).isEqualTo("5.00");
	}

	@Test
	void trend_longRange_isMonthly() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		record(token, expense(cash, category(token, "EXPENSE", "Food & Dining"), "7", "2024-05-20T08:00:00Z"));

		call(token, get("/api/v1/reports/summary?period=CUSTOM&from=2024-01-01&to=2024-12-31"))
			.andExpect(jsonPath("$.trend.unit").value("MONTH"))
			.andExpect(jsonPath("$.trend.points.length()").value(12))
			.andExpect(jsonPath("$.trend.points[4].date").value("2024-05-01"))
			.andExpect(jsonPath("$.trend.points[4].expense").value("7.00"));
	}

	@Test
	void recent_isTheFiveNewest() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash");
		String food = category(token, "EXPENSE", "Food & Dining");
		String newest = null;
		for (int day = 1; day <= 7; day++) {
			newest = idOf(record(token, expense(cash, food, "1", "2025-03-0" + day + "T08:00:00Z")));
		}
		call(token, get(MARCH_2025))
			.andExpect(jsonPath("$.recent.length()").value(5))
			.andExpect(jsonPath("$.recent[0].id").value(newest));
	}

	@Test
	void badPeriods_return400() throws Exception {
		String token = newUser();
		expectInvalidPeriod(token, "/api/v1/reports/summary?period=CUSTOM");
		expectInvalidPeriod(token, "/api/v1/reports/summary?period=CUSTOM&from=2025-03-10&to=2025-03-01");
		expectInvalidPeriod(token, "/api/v1/reports/summary?period=CUSTOM&from=2024-01-01&to=2025-06-01");
		expectInvalidPeriod(token, "/api/v1/reports/summary?period=THIS_MONTH&from=2025-03-01");
		call(token, get("/api/v1/reports/summary?period=FOREVER"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
	}

	@Test
	void newUser_allZeros() throws Exception {
		String token = newUser();
		call(token, get("/api/v1/reports/summary")).andExpect(status().isOk())
			.andExpect(jsonPath("$.totals.income").value("0.00"))
			.andExpect(jsonPath("$.totals.net").value("0.00"))
			.andExpect(jsonPath("$.expenseByCategory.length()").value(0))
			.andExpect(jsonPath("$.recent.length()").value(0))
			.andExpect(jsonPath("$.change.expensePercent").doesNotExist());
	}

	@Test
	void otherUser_seesOnlyTheirOwnNumbers() throws Exception {
		String alice = newUser();
		String cash = account(alice, "Cash");
		record(alice, expense(cash, category(alice, "EXPENSE", "Food & Dining"), "500", "2025-03-10T08:00:00Z"));

		String bob = newUser();
		call(bob, get(MARCH_2025))
			.andExpect(jsonPath("$.totals.expense").value("0.00"))
			.andExpect(jsonPath("$.expenseByCategory.length()").value(0))
			.andExpect(jsonPath("$.recent.length()").value(0));
	}

	@Test
	void withoutToken_returns401() throws Exception {
		mockMvc.perform(get("/api/v1/reports/summary")).andExpect(status().isUnauthorized());
	}

	// ----------------------------------------------------------------- helpers

	private void expectInvalidPeriod(String token, String url) throws Exception {
		call(token, get(url)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PERIOD"));
	}

	private String newUser() throws Exception {
		String email = "rep-" + UUID.randomUUID() + "@mail.com";
		mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{ "name": "Report Test", "email": "%s", "password": "%s" }
				""".formatted(email, PASSWORD))).andExpect(status().isCreated());
		String json = mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"email\": \"%s\", \"password\": \"%s\" }".formatted(email, PASSWORD)))
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(json, "$.accessToken");
	}

	private String account(String token, String name) throws Exception {
		return idOf(call(token, post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"name\": \"%s\", \"type\": \"BANK\", \"openingBalance\": \"100000\" }".formatted(name)))
			.andExpect(status().isCreated()));
	}

	private String category(String token, String kind, String name) throws Exception {
		String json = call(token, get("/api/v1/categories?kind=" + kind + "&includeArchived=true")).andReturn()
			.getResponse().getContentAsString();
		List<String> ids = JsonPath.read(json, "$[?(@.name == '" + name + "')].id");
		return ids.get(0);
	}

	private static String expense(String account, String category, String amount, String at) {
		return """
				{ "kind": "EXPENSE", "amount": "%s", "accountId": "%s", "categoryId": "%s", "occurredAt": "%s" }"""
			.formatted(amount, account, category, at);
	}

	private static String income(String account, String category, String amount, String at) {
		return """
				{ "kind": "INCOME", "amount": "%s", "accountId": "%s", "categoryId": "%s", "occurredAt": "%s" }"""
			.formatted(amount, account, category, at);
	}

	private ResultActions record(String token, String body) throws Exception {
		return call(token, post("/api/v1/transactions")
			.header("Idempotency-Key", UUID.randomUUID().toString())
			.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
	}

	private ResultActions call(String token, MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
	}

	private static String idOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
	}

}
