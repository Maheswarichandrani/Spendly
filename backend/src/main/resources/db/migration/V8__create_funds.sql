-- V8: funds. A pot of money collected from contributors (people, by phone) and spent with
-- a reason. A separate ledger: nothing here moves an account or counts in reports.
--
-- Ids are chosen by the app (it creates rows offline and syncs them), so no DEFAULT on id.
-- Every child table repeats user_id so each query is scoped by the owner directly and has a
-- user_id index (AGENTS.md section 8).
--
-- fund_contributions.contributor_id uses NO ACTION (not RESTRICT) for the same reason as V7:
-- deleting a user cascades to contributors AND contributions in one statement; NO ACTION
-- checks at the end of the statement, when nothing points at the contributors any more.

CREATE TABLE funds (
    id          UUID          PRIMARY KEY,
    user_id     UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name        TEXT          NOT NULL,
    target      NUMERIC(19,4),
    note        TEXT,
    status      TEXT          NOT NULL,
    -- NULL = live. Soft delete: restore brings the fund and all its totals back.
    deleted_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,

    CONSTRAINT funds_name_length     CHECK (length(name) BETWEEN 1 AND 60),
    CONSTRAINT funds_target_positive CHECK (target > 0),
    CONSTRAINT funds_note_length     CHECK (length(note) BETWEEN 1 AND 500),
    CONSTRAINT funds_status_valid    CHECK (status IN ('OPEN', 'CLOSED'))
);

-- Fund list: WHERE user_id = ? AND deleted_at IS NULL ORDER BY created_at DESC, id DESC,
-- plus the cursor condition. Also serves the per-user count for the limit.
CREATE INDEX funds_user_created_idx ON funds (user_id, created_at DESC, id DESC) WHERE deleted_at IS NULL;


CREATE TABLE fund_contributors (
    id          UUID          PRIMARY KEY,
    user_id     UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    fund_id     UUID          NOT NULL REFERENCES funds (id) ON DELETE CASCADE,
    -- Normalized: digits with an optional leading +.
    phone       TEXT          NOT NULL,
    name        TEXT,
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,

    CONSTRAINT fund_contributors_phone_format CHECK (phone ~ '^\+?[0-9]{7,15}$'),
    CONSTRAINT fund_contributors_name_length  CHECK (length(name) BETWEEN 1 AND 60),
    -- One person once per fund. The index behind it also serves "contributors of a fund".
    CONSTRAINT fund_contributors_fund_phone   UNIQUE (fund_id, phone)
);

-- Ownership rule and the user-delete cascade.
CREATE INDEX fund_contributors_user_idx ON fund_contributors (user_id);


CREATE TABLE fund_contributions (
    id              UUID          PRIMARY KEY,
    user_id         UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    fund_id         UUID          NOT NULL REFERENCES funds (id) ON DELETE CASCADE,
    contributor_id  UUID          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL,
    occurred_at     TIMESTAMPTZ   NOT NULL,
    note            TEXT,
    deleted_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,

    CONSTRAINT fund_contributions_contributor_fk FOREIGN KEY (contributor_id) REFERENCES fund_contributors (id),
    CONSTRAINT fund_contributions_amount_positive CHECK (amount > 0),
    CONSTRAINT fund_contributions_note_length     CHECK (length(note) BETWEEN 1 AND 500)
);

-- Contribution list of a fund (newest first + cursor) and the sums per fund.
CREATE INDEX fund_contributions_fund_occurred_idx
    ON fund_contributions (fund_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL;

-- Filter by contributor, totals per contributor, and the FK check when a contributor is removed.
CREATE INDEX fund_contributions_contributor_idx ON fund_contributions (contributor_id);

-- Ownership rule and the user-delete cascade.
CREATE INDEX fund_contributions_user_idx ON fund_contributions (user_id);


CREATE TABLE fund_spends (
    id          UUID          PRIMARY KEY,
    user_id     UUID          NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    fund_id     UUID          NOT NULL REFERENCES funds (id) ON DELETE CASCADE,
    amount      NUMERIC(19,4) NOT NULL,
    reason      TEXT          NOT NULL,
    occurred_at TIMESTAMPTZ   NOT NULL,
    note        TEXT,
    deleted_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,

    CONSTRAINT fund_spends_amount_positive CHECK (amount > 0),
    CONSTRAINT fund_spends_reason_length   CHECK (length(reason) BETWEEN 1 AND 60),
    CONSTRAINT fund_spends_note_length     CHECK (length(note) BETWEEN 1 AND 500)
);

-- Spend list of a fund (newest first + cursor), the sums per fund, and spend by reason.
CREATE INDEX fund_spends_fund_occurred_idx
    ON fund_spends (fund_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL;

-- Ownership rule and the user-delete cascade.
CREATE INDEX fund_spends_user_idx ON fund_spends (user_id);
