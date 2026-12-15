package com.sm.spendly.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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

/** Transactions over HTTP against real Postgres. Each test makes its own user. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class TransactionIntegrationTest {

	private static final String PASSWORD = "correct-horse-42";

	@Autowired
	MockMvc mockMvc;

	// ------------------------------------------------------------------ create

	@Test
	void createExpense_lowersBalance_returns201() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");

		String id = idOf(create(token, key(), expense(cash, food, "250", "\"  Lunch  \""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.kind").value("EXPENSE"))
			.andExpect(jsonPath("$.amount").value("250.00"))
			.andExpect(jsonPath("$.accountId").value(cash))
			.andExpect(jsonPath("$.categoryId").value(food))
			.andExpect(jsonPath("$.destinationAccountId").doesNotExist())
			.andExpect(jsonPath("$.note").value("Lunch")));

		assertThat(balance(token, cash)).isEqualTo("750.00");
		call(token, get("/api/v1/transactions/" + id)).andExpect(status().isOk());
	}

	@Test
	void createIncome_raisesBalance() throws Exception {
		String token = newUser();
		String bank = account(token, "HDFC", "BANK", "0");
		String salary = category(token, "INCOME", "Salary");

		create(token, key(), """
				{ "kind": "INCOME", "amount": "5000.5", "accountId": "%s", "categoryId": "%s" }
				""".formatted(bank, salary)).andExpect(status().isCreated());

		assertThat(balance(token, bank)).isEqualTo("5000.50");
	}

	@Test
	void createTransfer_movesBetweenAccounts() throws Exception {
		String token = newUser();
		String bank = account(token, "HDFC", "BANK", "50000");
		String cash = account(token, "Cash", "CASH", "0");

		create(token, key(), transfer(bank, cash, "2000"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.destinationAccountId").value(cash))
			.andExpect(jsonPath("$.categoryId").doesNotExist());

		assertThat(balance(token, bank)).isEqualTo("48000.00");
		assertThat(balance(token, cash)).isEqualTo("2000.00");
	}

	@Test
	void creditCardExpense_increasesOwed_andPaymentTransferReducesIt() throws Exception {
		String token = newUser();
		String bank = account(token, "HDFC", "BANK", "50000");
		String card = account(token, "Card", "CREDIT_CARD", "0");
		String shopping = category(token, "EXPENSE", "Shopping");

		create(token, key(), expense(card, shopping, "3000", null)).andExpect(status().isCreated());
		call(token, get("/api/v1/accounts/" + card))
			.andExpect(jsonPath("$.currentBalance").value("-3000.00"))
			.andExpect(jsonPath("$.amountOwed").value("3000.00"));

		// Paying the bill is a transfer bank -> card, not an expense.
		create(token, key(), transfer(bank, card, "1000")).andExpect(status().isCreated());
		assertThat(balance(token, card)).isEqualTo("-2000.00");
		call(token, get("/api/v1/accounts/summary"))
			.andExpect(jsonPath("$.totalAssets").value("49000.00"))
			.andExpect(jsonPath("$.totalLiabilities").value("2000.00"))
			.andExpect(jsonPath("$.netWorth").value("47000.00"));
	}

	// ------------------------------------------------------------ idempotency

	@Test
	void sameIdempotencyKey_sameBody_returnsSameTransaction_postsOnce() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String key = key();

		String first = idOf(create(token, key, expense(cash, food, "250", "\"Lunch\"")).andExpect(status().isCreated()));
		// "250.00" vs "250": the same amount, so the same request.
		String second = idOf(create(token, key, expense(cash, food, "250.00", "\"Lunch\""))
			.andExpect(status().isCreated()));

		assertThat(second).isEqualTo(first);
		assertThat(balance(token, cash)).isEqualTo("750.00");
		call(token, get("/api/v1/transactions")).andExpect(jsonPath("$.items.length()").value(1));
	}

	@Test
	void sameIdempotencyKey_differentBody_returns422() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String key = key();

		create(token, key, expense(cash, food, "250", null)).andExpect(status().isCreated());
		create(token, key, expense(cash, food, "300", null))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
		assertThat(balance(token, cash)).isEqualTo("750.00");
	}

	@Test
	void missingOrBadIdempotencyKey_returns400() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");

		call(token, post("/api/v1/transactions").contentType(MediaType.APPLICATION_JSON)
			.content(expense(cash, food, "250", null)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
		create(token, "short", expense(cash, food, "250", null))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		assertThat(balance(token, cash)).isEqualTo("1000.00");
	}

	// ------------------------------------------------------------------ rules

	@Test
	void ruleViolations_return422_andChangeNothing() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String bank = account(token, "HDFC", "BANK", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String salary = category(token, "INCOME", "Salary");

		expect422(token, """
				{ "kind": "EXPENSE", "amount": "1", "accountId": "%s" }""".formatted(cash), "CATEGORY_REQUIRED");
		expect422(token, """
				{ "kind": "TRANSFER", "amount": "1", "accountId": "%s" }""".formatted(cash), "TRANSFER_FIELDS_INVALID");
		expect422(token, """
				{ "kind": "TRANSFER", "amount": "1", "accountId": "%s", "destinationAccountId": "%s", "categoryId": "%s" }"""
			.formatted(cash, bank, food), "TRANSFER_FIELDS_INVALID");
		expect422(token, """
				{ "kind": "EXPENSE", "amount": "1", "accountId": "%s", "destinationAccountId": "%s", "categoryId": "%s" }"""
			.formatted(cash, bank, food), "TRANSFER_FIELDS_INVALID");
		expect422(token, transfer(cash, cash, "1"), "TRANSFER_SAME_ACCOUNT");
		expect422(token, expense(cash, salary, "1", null), "CATEGORY_KIND_MISMATCH");

		String old = account(token, "Old", "CASH", "0");
		call(token, post("/api/v1/accounts/" + old + "/archive")).andExpect(status().isOk());
		expect422(token, expense(old, food, "1", null), "ACCOUNT_ARCHIVED");

		String rent = category(token, "EXPENSE", "Rent");
		call(token, post("/api/v1/categories/" + rent + "/archive")).andExpect(status().isOk());
		expect422(token, expense(cash, rent, "1", null), "CATEGORY_ARCHIVED");

		assertThat(balance(token, cash)).isEqualTo("1000.00");
		assertThat(balance(token, bank)).isEqualTo("1000.00");
	}

	@Test
	void invalidInput_returns400() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");

		for (String amount : List.of("0", "-5", "1.23456", "1234567890123456")) {
			create(token, key(), expense(cash, food, amount, null))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.errors[0].field").value("amount"));
		}
		create(token, key(), expense(cash, food, "1", "\"" + "x".repeat(501) + "\""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("note"));
		for (String when : List.of("2099-01-01T00:00:00Z", "1999-12-31T00:00:00Z")) {
			create(token, key(), """
					{ "kind": "EXPENSE", "amount": "1", "accountId": "%s", "categoryId": "%s", "occurredAt": "%s" }"""
				.formatted(cash, food, when))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}
		assertThat(balance(token, cash)).isEqualTo("1000.00");
	}

	// ------------------------------------------------------------------- edit

	@Test
	void update_amountAndAccount_movesBalancesByTheDifference() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String bank = account(token, "HDFC", "BANK", "50000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String salary = category(token, "INCOME", "Salary");
		String id = idOf(create(token, key(), expense(cash, food, "250", "\"Lunch\"")));

		patchTx(token, id, "{ \"amount\": \"300\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.amount").value("300.00"));
		assertThat(balance(token, cash)).isEqualTo("700.00");

		patchTx(token, id, "{ \"accountId\": \"%s\" }".formatted(bank)).andExpect(status().isOk());
		assertThat(balance(token, cash)).isEqualTo("1000.00");
		assertThat(balance(token, bank)).isEqualTo("49700.00");

		patchTx(token, id, "{ \"note\": \"\" }").andExpect(jsonPath("$.note").doesNotExist());

		patchTx(token, id, "{ \"categoryId\": \"%s\" }".formatted(salary))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("CATEGORY_KIND_MISMATCH"));
		patchTx(token, id, "{ \"destinationAccountId\": \"%s\" }".formatted(cash))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("TRANSFER_FIELDS_INVALID"));
		assertThat(balance(token, bank)).isEqualTo("49700.00");
	}

	@Test
	void update_transfer_destinationAndSameAccountRule() throws Exception {
		String token = newUser();
		String bank = account(token, "HDFC", "BANK", "10000");
		String cash = account(token, "Cash", "CASH", "0");
		String wallet = account(token, "Wallet", "WALLET", "0");
		String id = idOf(create(token, key(), transfer(bank, cash, "1000")));

		patchTx(token, id, "{ \"destinationAccountId\": \"%s\" }".formatted(wallet)).andExpect(status().isOk());
		assertThat(balance(token, cash)).isEqualTo("0.00");
		assertThat(balance(token, wallet)).isEqualTo("1000.00");

		patchTx(token, id, "{ \"accountId\": \"%s\" }".formatted(wallet))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("TRANSFER_SAME_ACCOUNT"));
		assertThat(balance(token, bank)).isEqualTo("9000.00");
	}

	@Test
	void update_keepsArchivedAccount_butRejectsNewArchivedOne() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String old = account(token, "Old", "CASH", "0");
		String food = category(token, "EXPENSE", "Food & Dining");
		String id = idOf(create(token, key(), expense(cash, food, "100", null)));

		call(token, post("/api/v1/accounts/" + cash + "/archive")).andExpect(status().isOk());
		patchTx(token, id, "{ \"amount\": \"150\" }").andExpect(status().isOk());
		assertThat(balance(token, cash)).isEqualTo("850.00");

		call(token, post("/api/v1/accounts/" + old + "/archive")).andExpect(status().isOk());
		patchTx(token, id, "{ \"accountId\": \"%s\" }".formatted(old))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("ACCOUNT_ARCHIVED"));
	}

	// ---------------------------------------------------------- delete / undo

	@Test
	void delete_reversesBalance_hidesIt_andTwiceIsNoOp() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String id = idOf(create(token, key(), expense(cash, food, "250", null)));

		call(token, delete("/api/v1/transactions/" + id)).andExpect(status().isNoContent());
		assertThat(balance(token, cash)).isEqualTo("1000.00");
		call(token, get("/api/v1/transactions/" + id))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
		call(token, get("/api/v1/transactions")).andExpect(jsonPath("$.items.length()").value(0));

		call(token, delete("/api/v1/transactions/" + id)).andExpect(status().isNoContent());
		assertThat(balance(token, cash)).isEqualTo("1000.00");
		patchTx(token, id, "{ \"amount\": \"1\" }").andExpect(status().isNotFound());
	}

	@Test
	void restore_reappliesBalance_andTwiceIsNoOp() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String id = idOf(create(token, key(), expense(cash, food, "250", null)));
		call(token, delete("/api/v1/transactions/" + id)).andExpect(status().isNoContent());

		call(token, post("/api/v1/transactions/" + id + "/restore")).andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(id));
		assertThat(balance(token, cash)).isEqualTo("750.00");
		call(token, post("/api/v1/transactions/" + id + "/restore")).andExpect(status().isOk());
		assertThat(balance(token, cash)).isEqualTo("750.00");
		call(token, get("/api/v1/transactions/" + id)).andExpect(status().isOk());
	}

	// ------------------------------------------------------------------- list

	@Test
	void list_filtersByDateInTheUsersTimezone() throws Exception {
		String token = newUser();
		call(token, patch("/api/v1/users/me").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"timezone\": \"Asia/Kolkata\" }")).andExpect(status().isOk());
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		// 18:00Z = 23:30 on March 1 in India; 18:45Z = 00:15 on March 2 in India.
		String lateMarch1 = idOf(create(token, key(), expenseAt(cash, food, "2025-03-01T18:00:00Z")));
		String earlyMarch2 = idOf(create(token, key(), expenseAt(cash, food, "2025-03-01T18:45:00Z")));

		call(token, get("/api/v1/transactions?from=2025-03-01&to=2025-03-01"))
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].id").value(lateMarch1));
		call(token, get("/api/v1/transactions?from=2025-03-02"))
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].id").value(earlyMarch2));
		call(token, get("/api/v1/transactions?from=2025-03-02&to=2025-03-01"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
	}

	@Test
	void list_filtersByAccount_includingTransfersIn() throws Exception {
		String token = newUser();
		String bank = account(token, "HDFC", "BANK", "50000");
		String cash = account(token, "Cash", "CASH", "0");
		String card = account(token, "Card", "CREDIT_CARD", "0");
		String food = category(token, "EXPENSE", "Food & Dining");
		create(token, key(), transfer(bank, cash, "1000"));
		create(token, key(), expense(bank, food, "10", null));
		create(token, key(), expense(card, food, "20", null));

		call(token, get("/api/v1/transactions?accountId=" + cash)).andExpect(jsonPath("$.items.length()").value(1));
		call(token, get("/api/v1/transactions?accountId=" + bank)).andExpect(jsonPath("$.items.length()").value(2));
		call(token, get("/api/v1/transactions")).andExpect(jsonPath("$.items.length()").value(3));
	}

	@Test
	void list_filtersByCategoryKindAndText() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		String groceries = category(token, "EXPENSE", "Groceries");
		String salary = category(token, "INCOME", "Salary");
		create(token, key(), expense(cash, food, "5", "\"Coffee beans\""));
		create(token, key(), expense(cash, groceries, "5", "\"50% off milk\""));
		create(token, key(), expense(cash, groceries, "5", "\"5000 grams of rice\""));
		create(token, key(), """
				{ "kind": "INCOME", "amount": "100", "accountId": "%s", "categoryId": "%s" }"""
			.formatted(cash, salary));

		call(token, get("/api/v1/transactions?categoryId=" + food)).andExpect(jsonPath("$.items.length()").value(1));
		call(token, get("/api/v1/transactions?kind=INCOME")).andExpect(jsonPath("$.items.length()").value(1));
		call(token, get("/api/v1/transactions?q=COFFEE")).andExpect(jsonPath("$.items.length()").value(1));
		// "0%" must match the literal text "0%", not act as a wildcard ("50% off" yes, "5000 grams" no).
		call(token, get("/api/v1/transactions").param("q", "0%"))
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].note").value("50% off milk"));
		call(token, get("/api/v1/transactions?kind=EXPENSE&categoryId=" + groceries + "&q=rice"))
			.andExpect(jsonPath("$.items.length()").value(1));
	}

	@Test
	void list_paginatesWithCursor_noDuplicatesNoGaps_evenWithEqualTimes() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String food = category(token, "EXPENSE", "Food & Dining");
		Set<String> created = new LinkedHashSet<>();
		for (int i = 0; i < 5; i++) {
			created.add(idOf(create(token, key(), expenseAt(cash, food, "2025-05-05T10:00:00Z"))));
		}
		created.add(idOf(create(token, key(), expenseAt(cash, food, "2025-05-06T10:00:00Z"))));
		created.add(idOf(create(token, key(), expenseAt(cash, food, "2025-05-04T10:00:00Z"))));

		List<String> seen = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			MockHttpServletRequestBuilder request = get("/api/v1/transactions").param("limit", "2");
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			String json = call(token, request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
			List<String> ids = JsonPath.read(json, "$.items[*].id");
			seen.addAll(ids);
			cursor = JsonPath.read(json, "$.nextCursor");
			pages++;
		}
		while (cursor != null);

		assertThat(pages).isEqualTo(4);
		assertThat(seen).hasSize(7).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(created);
		// Newest first: the May 6 one leads, the May 4 one ends.
		assertThat(seen.get(0)).isEqualTo(new ArrayList<>(created).get(5));
		assertThat(seen.get(6)).isEqualTo(new ArrayList<>(created).get(6));
	}

	@Test
	void list_badParameters_return400() throws Exception {
		String token = newUser();
		call(token, get("/api/v1/transactions?cursor=not-a-cursor"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
		call(token, get("/api/v1/transactions?limit=0")).andExpect(status().isBadRequest());
		call(token, get("/api/v1/transactions?limit=101")).andExpect(status().isBadRequest());
		call(token, get("/api/v1/transactions?kind=LEND")).andExpect(status().isBadRequest());
		call(token, get("/api/v1/transactions?from=01-12-2026")).andExpect(status().isBadRequest());
	}

	// -------------------------------------------- accounts / categories with history

	@Test
	void accountWithTransactions_cannotBeDeleted() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String unused = account(token, "Unused", "CASH", "0");
		String food = category(token, "EXPENSE", "Food & Dining");
		String id = idOf(create(token, key(), expense(cash, food, "1", null)));

		call(token, delete("/api/v1/accounts/" + cash))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ACCOUNT_HAS_TRANSACTIONS"));
		// A deleted (undoable) transaction still counts as history.
		call(token, delete("/api/v1/transactions/" + id)).andExpect(status().isNoContent());
		call(token, delete("/api/v1/accounts/" + cash)).andExpect(status().isConflict());
		call(token, get("/api/v1/accounts/" + cash)).andExpect(status().isOk());

		call(token, delete("/api/v1/accounts/" + unused)).andExpect(status().isNoContent());
	}

	@Test
	void categoryInUse_needsReplacement_whichMovesItsTransactions() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String fuel = category(token, "EXPENSE", "Fuel");
		String transport = category(token, "EXPENSE", "Transport");
		String id = idOf(create(token, key(), expense(cash, fuel, "500", null)));

		call(token, delete("/api/v1/categories/" + fuel))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"));
		call(token, get("/api/v1/categories/" + fuel)).andExpect(status().isOk());

		call(token, delete("/api/v1/categories/" + fuel).param("replaceWith", transport))
			.andExpect(status().isNoContent());
		call(token, get("/api/v1/transactions/" + id)).andExpect(jsonPath("$.categoryId").value(transport));
		call(token, get("/api/v1/categories/" + fuel)).andExpect(status().isNotFound());
		assertThat(balance(token, cash)).isEqualTo("500.00");
	}

	@Test
	void deletingTheUser_withTransactions_works() throws Exception {
		String token = newUser();
		String cash = account(token, "Cash", "CASH", "1000");
		String bank = account(token, "HDFC", "BANK", "0");
		String food = category(token, "EXPENSE", "Food & Dining");
		create(token, key(), expense(cash, food, "1", null)).andExpect(status().isCreated());
		create(token, key(), transfer(cash, bank, "1")).andExpect(status().isCreated());

		call(token, post("/api/v1/auth/delete-account").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"password\": \"%s\" }".formatted(PASSWORD))).andExpect(status().isNoContent());
	}

	// -------------------------------------------------------------- ownership

	@Test
	void otherUser_cannotSeeOrTouchMyTransactions_orUseMyAccountsAndCategories() throws Exception {
		String alice = newUser();
		String aliceCash = account(alice, "Cash", "CASH", "1000");
		String aliceFood = category(alice, "EXPENSE", "Food & Dining");
		String id = idOf(create(alice, key(), expense(aliceCash, aliceFood, "100", null)));

		String bob = newUser();
		String bobCash = account(bob, "Cash", "CASH", "1000");
		String bobFood = category(bob, "EXPENSE", "Food & Dining");

		call(bob, get("/api/v1/transactions/" + id)).andExpect(status().isNotFound());
		patchTx(bob, id, "{ \"amount\": \"1\" }").andExpect(status().isNotFound());
		call(bob, delete("/api/v1/transactions/" + id)).andExpect(status().isNotFound());
		call(bob, post("/api/v1/transactions/" + id + "/restore")).andExpect(status().isNotFound());
		call(bob, get("/api/v1/transactions")).andExpect(jsonPath("$.items.length()").value(0));
		call(bob, get("/api/v1/transactions?accountId=" + aliceCash)).andExpect(jsonPath("$.items.length()").value(0));

		create(bob, key(), expense(aliceCash, bobFood, "1", null))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
		create(bob, key(), expense(bobCash, aliceFood, "1", null))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));
		String bobsOwn = idOf(create(bob, key(), expense(bobCash, bobFood, "1", null)));
		patchTx(bob, bobsOwn, "{ \"accountId\": \"%s\" }".formatted(aliceCash)).andExpect(status().isNotFound());

		assertThat(balance(alice, aliceCash)).isEqualTo("900.00");
		call(alice, get("/api/v1/transactions/" + id)).andExpect(jsonPath("$.amount").value("100.00"));
	}

	@Test
	void withoutToken_returns401() throws Exception {
		mockMvc.perform(get("/api/v1/transactions")).andExpect(status().isUnauthorized());
	}

	// ----------------------------------------------------------------- helpers

	private String newUser() throws Exception {
		String email = "tx-" + UUID.randomUUID() + "@mail.com";
		mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{ "name": "Transaction Test", "email": "%s", "password": "%s" }
				""".formatted(email, PASSWORD))).andExpect(status().isCreated());
		String json = mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"email\": \"%s\", \"password\": \"%s\" }".formatted(email, PASSWORD)))
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(json, "$.accessToken");
	}

	private String account(String token, String name, String type, String opening) throws Exception {
		return idOf(call(token, post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"name\": \"%s\", \"type\": \"%s\", \"openingBalance\": \"%s\" }".formatted(name, type, opening)))
			.andExpect(status().isCreated()));
	}

	private String category(String token, String kind, String name) throws Exception {
		String json = call(token, get("/api/v1/categories?kind=" + kind)).andReturn().getResponse()
			.getContentAsString();
		List<String> ids = JsonPath.read(json, "$[?(@.name == '" + name + "')].id");
		return ids.get(0);
	}

	private String balance(String token, String accountId) throws Exception {
		String json = call(token, get("/api/v1/accounts/" + accountId)).andReturn().getResponse().getContentAsString();
		return JsonPath.read(json, "$.currentBalance");
	}

	private static String expense(String accountId, String categoryId, String amount, String noteJson) {
		return """
				{ "kind": "EXPENSE", "amount": "%s", "accountId": "%s", "categoryId": "%s", "note": %s }"""
			.formatted(amount, accountId, categoryId, noteJson);
	}

	private static String expenseAt(String accountId, String categoryId, String occurredAt) {
		return """
				{ "kind": "EXPENSE", "amount": "1", "accountId": "%s", "categoryId": "%s", "occurredAt": "%s" }"""
			.formatted(accountId, categoryId, occurredAt);
	}

	private static String transfer(String from, String to, String amount) {
		return """
				{ "kind": "TRANSFER", "amount": "%s", "accountId": "%s", "destinationAccountId": "%s" }"""
			.formatted(amount, from, to);
	}

	private static String key() {
		return UUID.randomUUID().toString();
	}

	private void expect422(String token, String body, String code) throws Exception {
		create(token, key(), body)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value(code));
	}

	private ResultActions create(String token, String idempotencyKey, String body) throws Exception {
		return call(token, post("/api/v1/transactions").header("Idempotency-Key", idempotencyKey)
			.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions patchTx(String token, String id, String body) throws Exception {
		return call(token, patch("/api/v1/transactions/" + id).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions call(String token, MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
	}

	private static String idOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
	}

}
