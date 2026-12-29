-- Trusted back-office psql job only. Supply the same upstream UUID on every retry.
-- Import only after independent confirmation of settlement. No customer access.
\set ON_ERROR_STOP on
BEGIN;
CREATE TEMP TABLE verified_input (
    reference uuid PRIMARY KEY, account_id bigint NOT NULL, amount numeric NOT NULL
        CHECK (amount > 0 AND amount < 1000000000000000 AND scale(amount) <= 4),
    currency text NOT NULL CHECK (currency ~ '^[A-Z]{3}$')
) ON COMMIT DROP;
INSERT INTO verified_input VALUES (:'reference', :'account_id', :'amount', :'currency');

INSERT INTO funding_receipts(reference,account_id,amount,currency)
SELECT i.reference,i.account_id,i.amount,i.currency FROM verified_input i
JOIN accounts a ON a.id=i.account_id AND a.currency=i.currency AND a.owner_id>0
ON CONFLICT (reference) DO NOTHING;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM verified_input i JOIN funding_receipts r
            USING (reference,account_id,amount,currency)) THEN
        RAISE EXCEPTION 'Unknown account, invalid currency or conflicting receipt';
    END IF;
END $$;
COMMIT;
