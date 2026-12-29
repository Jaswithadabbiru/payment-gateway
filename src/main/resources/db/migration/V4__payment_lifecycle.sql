ALTER TABLE accounts
    ADD COLUMN held numeric(19,4) NOT NULL DEFAULT 0 CHECK (held >= 0 AND held <= balance),
    ADD COLUMN incoming numeric(19,4) NOT NULL DEFAULT 0
        CHECK (incoming >= 0 AND incoming + balance < 1000000000000000);

-- Phase 2 only committed successful claims. Never dispatch historical transfers.
ALTER TABLE transfer_requests
    ADD COLUMN historical boolean NOT NULL DEFAULT true,
    ADD COLUMN payment_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    ADD COLUMN status text NOT NULL DEFAULT 'SUCCEEDED'
        CHECK (status IN ('PENDING','REVIEW','SUCCEEDED','DECLINED')),
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE transfer_requests ALTER COLUMN historical SET DEFAULT false;
ALTER TABLE transfer_requests ALTER COLUMN status SET DEFAULT 'PENDING';

CREATE TABLE payment_outbox (
    payment_id uuid PRIMARY KEY REFERENCES transfer_requests(payment_id),
    attempts integer NOT NULL DEFAULT 0,
    due_at timestamptz NOT NULL DEFAULT now(),
    lease uuid,
    last_error text
);
CREATE INDEX dispatch_due ON payment_outbox(due_at);

-- Separate durable simulator records, committed independently of local settlement.
CREATE TABLE simulated_bank (
    payment_id uuid PRIMARY KEY,
    sender_id bigint NOT NULL,
    receiver_id bigint NOT NULL,
    amount numeric(19,4) NOT NULL,
    currency text NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('ACCEPTED','DECLINED'))
);

-- A trusted importer supplies verified receipts. The customer API cannot issue one.
CREATE TABLE funding_receipts (
    reference uuid PRIMARY KEY,
    account_id bigint NOT NULL REFERENCES accounts(id),
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    currency varchar(3) NOT NULL,
    verified_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE funding_credits (
    reference uuid PRIMARY KEY REFERENCES funding_receipts(reference),
    account_id bigint NOT NULL REFERENCES accounts(id),
    amount numeric(19,4) NOT NULL CHECK (amount > 0),
    currency varchar(3) NOT NULL,
    credited_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE funding_receipts ADD UNIQUE(reference,account_id,amount,currency);
ALTER TABLE funding_credits ADD CONSTRAINT credit_matches_receipt
    FOREIGN KEY (reference,account_id,amount,currency)
    REFERENCES funding_receipts(reference,account_id,amount,currency);
