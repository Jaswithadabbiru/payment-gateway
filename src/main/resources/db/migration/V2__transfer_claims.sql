-- A committed row means the entire transfer succeeded. Preserve legacy retries.
CREATE TABLE transfer_requests (
    idempotency_key varchar(255) PRIMARY KEY,
    sender_id bigint NOT NULL,
    receiver_id bigint NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    CHECK (sender_id <> receiver_id)
);

INSERT INTO transfer_requests (idempotency_key, sender_id, receiver_id, amount)
SELECT d.idempotency_key, d.account_id, c.account_id, d.amount
FROM transactions d JOIN transactions c
  ON c.idempotency_key = d.idempotency_key || '-CREDIT'
 AND c.type = 'CREDIT' AND c.amount = d.amount
WHERE d.type = 'DEBIT';

-- Abort on orphaned, ambiguous or invalid history before rewriting credit keys.
DO $$
BEGIN
    IF (SELECT count(*) FROM transactions) <> 2 * (SELECT count(*) FROM transfer_requests)
       OR EXISTS (SELECT 1 FROM transactions WHERE type NOT IN ('DEBIT','CREDIT')) THEN
        RAISE EXCEPTION 'Reconcile legacy ledger entries before migrating';
    END IF;
END $$;

UPDATE transactions SET idempotency_key = left(idempotency_key, -7) WHERE type = 'CREDIT';

ALTER TABLE transactions
    ALTER COLUMN idempotency_key SET NOT NULL,
    ADD CONSTRAINT ledger_request_fk FOREIGN KEY (idempotency_key)
        REFERENCES transfer_requests(idempotency_key),
    ADD CONSTRAINT one_leg_per_type UNIQUE (idempotency_key, type),
    ADD CONSTRAINT valid_leg CHECK (type IN ('DEBIT','CREDIT') AND amount > 0);
ALTER TABLE accounts ADD CONSTRAINT nonnegative_balance CHECK (balance >= 0);
