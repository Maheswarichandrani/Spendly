-- V7: transactions. The ledger: every money movement is one row.
--
-- amount is always positive; kind decides the sign:
--   INCOME   +amount on account_id
--   EXPENSE  -amount on account_id
--   TRANSFER -amount on account_id, +amount on destination_account_id
-- accounts.current_balance is a cache of opening_balance + the effect of every row here
-- where deleted_at IS NULL. It is changed in the same DB transaction as the row.
--
-- The foreign keys to accounts and categories use the default ON DELETE NO ACTION, not
-- RESTRICT. Both refuse to delete an account or category that rows still point to, but
-- NO ACTION checks at the END of the statement. Deleting a user cascades to its accounts
-- AND its transactions in one statement: by the end, nothing points to the accounts any
-- more, so it passes. RESTRICT checks immediately and would block deleting a user.

CREATE TABLE transactions (
    id                      UUID          PRIMARY KEY,
    user_id                 UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind                    TEXT          NOT NULL,
    amount                  NUMERIC(19,4) NOT NULL,
    account_id              UUID          NOT NULL,
    destination_account_id  UUID,
    category_id             UUID,
    occurred_at             TIMESTAMPTZ   NOT NULL,
    note                    TEXT,
    -- Sent by the app in the Idempotency-Key header. A retried create with the same key
    -- returns this row instead of posting twice. request_hash = SHA-256 of the request
    -- body, to tell a true retry from a different request reusing the key.
    idempotency_key         TEXT          NOT NULL,
    request_hash            TEXT          NOT NULL,
    -- NULL = live. Set on delete (undo restores it); the balance effect is reversed.
    deleted_at              TIMESTAMPTZ,
    created_at              TIMESTAMPTZ   NOT NULL,
    updated_at              TIMESTAMPTZ   NOT NULL,

    CONSTRAINT transactions_account_fk             FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT transactions_destination_account_fk FOREIGN KEY (destination_account_id) REFERENCES accounts (id),
    CONSTRAINT transactions_category_fk            FOREIGN KEY (category_id) REFERENCES categories (id),

    CONSTRAINT transactions_kind_valid       CHECK (kind IN ('INCOME', 'EXPENSE', 'TRANSFER')),
    CONSTRAINT transactions_amount_positive  CHECK (amount > 0),
    CONSTRAINT transactions_note_length      CHECK (length(note) BETWEEN 1 AND 500),
    CONSTRAINT transactions_idempotency_key  CHECK (idempotency_key ~ '^[A-Za-z0-9_-]{8,64}$'),
    CONSTRAINT transactions_request_hash     CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    -- A transfer has a different destination and no category; income/expense the opposite.
    CONSTRAINT transactions_shape CHECK (
        (kind = 'TRANSFER'
            AND destination_account_id IS NOT NULL
            AND destination_account_id <> account_id
            AND category_id IS NULL)
        OR (kind IN ('INCOME', 'EXPENSE')
            AND destination_account_id IS NULL
            AND category_id IS NOT NULL))
);

-- Idempotency lookup, and the guard when two identical requests race.
CREATE UNIQUE INDEX transactions_user_idempotency_key ON transactions (user_id, idempotency_key);

-- The main list: WHERE user_id = ? AND deleted_at IS NULL ORDER BY occurred_at DESC, id DESC,
-- and its cursor condition (occurred_at, id) < (?, ?). Partial: deleted rows are never listed.
CREATE INDEX transactions_user_occurred_idx
    ON transactions (user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL;

-- Account history (filter by account), and the FK check when an account is deleted.
CREATE INDEX transactions_account_occurred_idx ON transactions (account_id, occurred_at DESC);

-- Transfers into an account, and its FK check.
CREATE INDEX transactions_destination_account_idx
    ON transactions (destination_account_id) WHERE destination_account_id IS NOT NULL;

-- Category filter, the FK check when a category is deleted, and the bulk reassign.
CREATE INDEX transactions_category_idx ON transactions (category_id) WHERE category_id IS NOT NULL;
