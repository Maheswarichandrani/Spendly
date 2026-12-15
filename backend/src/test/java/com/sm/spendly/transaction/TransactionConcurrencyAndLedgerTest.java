package com.sm.spendly.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.sm.spendly.TestcontainersConfiguration;
import com.sm.spendly.common.exception.ApiException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.transaction.dto.CreateTransactionRequest;
import com.sm.spendly.transaction.dto.TransactionResponse;
import com.sm.spendly.transaction.dto.UpdateTransactionRequest;
import com.sm.spendly.transaction.entity.TransactionKind;
import com.sm.spendly.transaction.service.TransactionService;

/**
 * Many requests at the same moment, each on its own thread = its own database connection
 * and transaction, against real Postgres. Plus the ledger check: every cached balance must
 * equal opening balance + the effect of every live transaction (the "rebuild" query).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TransactionConcurrencyAndLedgerTest {

	/** current_balance vs. the balance rebuilt from history, per account of a user. */
	private static final String LEDGER_MISMATCHES = """
			select a.id from accounts a
			where a.user_id = ?
			  and a.current_balance <> a.opening_balance + coalesce((
			      select sum(case
			                   when t.kind = 'INCOME' then t.amount
			                   when t.kind = 'EXPENSE' then -t.amount
			                   when t.account_id = a.id then -t.amount
			                   else t.amount
			                 end)
			      from transactions t
			      where t.deleted_at is null and (t.account_id = a.id or t.destination_account_id = a.id)), 0)""";

	@Autowired
	TransactionService service;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void parallelExpensesOnOneAccount_allCount() throws Exception {
		UUID user = newUser();
		UUID wallet = newAccount(user, "Wallet", "1000");
		UUID food = newCategory(user, "EXPENSE");

		runTogether(20, i -> service.create(user, key(), expense(wallet, food, "10")));

		assertThat(balance(wallet)).isEqualByComparingTo("800");
		assertLedgerConsistent(user);
	}

	@Test
	void parallelTransfersBothWays_noDeadlock_balancesExact() throws Exception {
		UUID user = newUser();
		UUID a = newAccount(user, "A", "1000");
		UUID b = newAccount(user, "B", "1000");

		// Half A->B, half B->A. Without a fixed lock order these could deadlock.
		runTogether(30, i -> i % 2 == 0
				? service.create(user, key(), transfer(a, b, "7"))
				: service.create(user, key(), transfer(b, a, "7")));

		assertThat(balance(a)).isEqualByComparingTo("1000");
		assertThat(balance(b)).isEqualByComparingTo("1000");
		assertLedgerConsistent(user);
	}

	@Test
	void parallelDeletesOfOneTransaction_reverseItOnce() throws Exception {
		UUID user = newUser();
		UUID wallet = newAccount(user, "Wallet", "1000");
		UUID food = newCategory(user, "EXPENSE");
		UUID id = service.create(user, key(), expense(wallet, food, "100")).id();

		runTogether(10, i -> {
			service.delete(user, id);
			return null;
		});

		assertThat(balance(wallet)).isEqualByComparingTo("1000");
		assertLedgerConsistent(user);
	}

	@Test
	void parallelEditsOfOneTransaction_lastOneWins_balanceMatchesIt() throws Exception {
		UUID user = newUser();
		UUID wallet = newAccount(user, "Wallet", "1000");
		UUID food = newCategory(user, "EXPENSE");
		UUID id = service.create(user, key(), expense(wallet, food, "100")).id();

		runTogether(10, i -> service.update(user, id,
				new UpdateTransactionRequest(new BigDecimal(10 + i), null, null, null, null, null)));

		BigDecimal finalAmount = jdbc.queryForObject("select amount from transactions where id = ?", BigDecimal.class,
				id);
		assertThat(balance(wallet)).isEqualByComparingTo(new BigDecimal("1000").subtract(finalAmount));
		assertLedgerConsistent(user);
	}

	@Test
	void parallelRetriesWithOneKey_postOnce() throws Exception {
		UUID user = newUser();
		UUID wallet = newAccount(user, "Wallet", "1000");
		UUID food = newCategory(user, "EXPENSE");
		String key = key();
		CreateTransactionRequest request = expense(wallet, food, "50");

		List<Object> results = runTogetherCollecting(10, i -> {
			try {
				return service.create(user, key, request);
			}
			catch (ApiException ex) {
				return ex.getErrorCode();
			}
		});

		// Each retry either got the stored transaction or "still in progress" (409).
		assertThat(results).allSatisfy(result -> assertThat(result)
			.isInstanceOfAny(TransactionResponse.class, ErrorCode.class));
		assertThat(results).filteredOn(ErrorCode.class::isInstance)
			.allSatisfy(code -> assertThat(code).isEqualTo(ErrorCode.IDEMPOTENCY_REQUEST_IN_PROGRESS));
		assertThat(jdbc.queryForObject("select count(*) from transactions where user_id = ?", Long.class, user))
			.isEqualTo(1);
		assertThat(balance(wallet)).isEqualByComparingTo("950");
	}

	@Test
	void randomMixOfOperations_keepsEveryBalanceEqualToItsHistory() {
		UUID user = newUser();
		List<UUID> accounts = List.of(newAccount(user, "A", "500"), newAccount(user, "B", "0"),
				newAccount(user, "C", "-200"));
		UUID food = newCategory(user, "EXPENSE");
		UUID salary = newCategory(user, "INCOME");
		Random random = new Random(42);
		List<UUID> created = new ArrayList<>();

		for (int step = 0; step < 80; step++) {
			UUID from = accounts.get(random.nextInt(3));
			String amount = (1 + random.nextInt(500)) + "." + random.nextInt(100);
			int action = created.isEmpty() ? 0 : random.nextInt(6);
			switch (action) {
				case 0, 1 -> {
					int kind = random.nextInt(3);
					CreateTransactionRequest request = switch (kind) {
						case 0 -> expense(from, food, amount);
						case 1 -> new CreateTransactionRequest(TransactionKind.INCOME, new BigDecimal(amount), from,
								null, salary, null, null);
						default -> transfer(from, accounts.get((accounts.indexOf(from) + 1) % 3), amount);
					};
					created.add(service.create(user, key(), request).id());
				}
				case 2 -> {
					try {
						service.update(user, pick(created, random),
								new UpdateTransactionRequest(new BigDecimal(amount), null, null, null, null, null));
					}
					catch (ApiException ex) {
						// It was deleted: 404, nothing changed.
					}
				}
				case 3 -> {
					UUID id = pick(created, random);
					try {
						service.update(user, id,
								new UpdateTransactionRequest(null, accounts.get(random.nextInt(3)), null, null, null, null));
					}
					catch (ApiException ex) {
						// Deleted, or a transfer would point at one account twice: fine, nothing changed.
					}
				}
				case 4 -> service.delete(user, pick(created, random));
				default -> service.restore(user, pick(created, random));
			}
			assertLedgerConsistent(user);
		}
	}

	// ----------------------------------------------------------------- helpers

	private interface Job {
		Object run(int index) throws Exception;
	}

	private static void runTogether(int threads, Job job) throws Exception {
		runTogetherCollecting(threads, job);
	}

	/** Starts every job at the same instant (latch) and rethrows the first failure. */
	private static List<Object> runTogetherCollecting(int threads, Job job) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				int index = i;
				Callable<Object> task = () -> {
					start.await();
					return job.run(index);
				};
				futures.add(pool.submit(task));
			}
			start.countDown();
			List<Object> results = new ArrayList<>();
			for (Future<Object> future : futures) {
				results.add(future.get());
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	private static UUID pick(List<UUID> ids, Random random) {
		return ids.get(random.nextInt(ids.size()));
	}

	private void assertLedgerConsistent(UUID user) {
		assertThat(jdbc.queryForList(LEDGER_MISMATCHES, UUID.class, user)).isEmpty();
	}

	private BigDecimal balance(UUID accountId) {
		return jdbc.queryForObject("select current_balance from accounts where id = ?", BigDecimal.class, accountId);
	}

	private UUID newUser() {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into users (id, email, password_hash, name, created_at, updated_at)
				values (?, ?, null, 'Concurrency', now(), now())""", id, "tx-" + id + "@mail.com");
		return id;
	}

	private UUID newAccount(UUID user, String name, String opening) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into accounts (id, user_id, name, type, icon, color, opening_balance, current_balance,
				                      include_in_total, sort_order, created_at, updated_at)
				values (?, ?, ?, 'BANK', 'bank', '#2563EB', ?, ?, true, 0, now(), now())""",
				id, user, name, new BigDecimal(opening), new BigDecimal(opening));
		return id;
	}

	private UUID newCategory(UUID user, String kind) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into categories (id, user_id, name, kind, icon, color, sort_order, created_at, updated_at)
				values (?, ?, ?, ?, 'tag', '#6B7280', 0, now(), now())""", id, user, "C-" + id, kind);
		return id;
	}

	private static CreateTransactionRequest expense(UUID account, UUID category, String amount) {
		return new CreateTransactionRequest(TransactionKind.EXPENSE, new BigDecimal(amount), account, null, category,
				null, null);
	}

	private static CreateTransactionRequest transfer(UUID from, UUID to, String amount) {
		return new CreateTransactionRequest(TransactionKind.TRANSFER, new BigDecimal(amount), from, to, null, null,
				null);
	}

	private static String key() {
		return UUID.randomUUID().toString();
	}

}
