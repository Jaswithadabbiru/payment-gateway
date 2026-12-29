-- Optimize the sparse outstanding subset without indexing all completed requests.
CREATE INDEX open_transfer_holds ON transfer_requests(sender_id)
    INCLUDE (receiver_id,amount) WHERE status IN ('PENDING','REVIEW');
CREATE INDEX account_ledger_page ON transactions(account_id,id DESC);

-- The existing unique constraint (request_owner_id,idempotency_key,type)
-- and valid_leg CHECK allow at most one debit and one credit per claim.
-- Join each once instead of grouping a second copy of the full request table.
CREATE OR REPLACE VIEW payment_exceptions AS
WITH reserved AS (
    SELECT sender_id AS id,sum(amount) AS amount FROM transfer_requests
    WHERE status IN ('PENDING','REVIEW') GROUP BY sender_id
), receiving AS (
    SELECT receiver_id AS id,sum(amount) AS amount FROM transfer_requests
    WHERE status IN ('PENDING','REVIEW') GROUP BY receiver_id
)
SELECT r.payment_id, r.sender_id AS account_id, issue.reason
FROM transfer_requests r
LEFT JOIN transactions debit ON debit.request_owner_id=r.owner_id
    AND debit.idempotency_key=r.idempotency_key AND debit.type='DEBIT'
LEFT JOIN transactions credit ON credit.request_owner_id=r.owner_id
    AND credit.idempotency_key=r.idempotency_key AND credit.type='CREDIT'
JOIN accounts a ON a.id=r.sender_id
LEFT JOIN payment_outbox o USING(payment_id)
LEFT JOIN simulated_bank b USING(payment_id)
CROSS JOIN LATERAL (VALUES
    ('LEDGER_MISMATCH', CASE WHEN r.status='SUCCEEDED'
        THEN debit.id IS NULL OR credit.id IS NULL
            OR debit.account_id<>r.sender_id OR credit.account_id<>r.receiver_id
            OR debit.amount<>r.amount OR credit.amount<>r.amount
        ELSE debit.id IS NOT NULL OR credit.id IS NOT NULL END),
    ('OUTBOX_MISMATCH', (r.status IN ('PENDING','REVIEW')) <> (o.payment_id IS NOT NULL)),
    ('MISSING_PROVIDER', NOT r.historical AND r.status IN ('SUCCEEDED','DECLINED') AND b.payment_id IS NULL),
    ('PROVIDER_MISMATCH', b.payment_id IS NOT NULL AND (
        (b.sender_id,b.receiver_id,b.amount,b.currency) <> (r.sender_id,r.receiver_id,r.amount,a.currency)
        OR (r.status='SUCCEEDED' AND b.outcome<>'ACCEPTED')
        OR (r.status='DECLINED' AND b.outcome<>'DECLINED'))),
    ('REVIEW_REQUIRED', r.status='REVIEW'),
    ('STALE_PENDING', r.status='PENDING' AND r.updated_at < now()-interval '5 minutes')
) AS issue(reason,detected) WHERE issue.detected
UNION ALL
SELECT NULL::uuid,a.id,'HOLD_MISMATCH' FROM accounts a
LEFT JOIN reserved s ON s.id=a.id LEFT JOIN receiving d ON d.id=a.id
WHERE a.held<>coalesce(s.amount,0) OR a.incoming<>coalesce(d.amount,0)
UNION ALL
SELECT b.payment_id,b.sender_id,'ORPHAN_PROVIDER' FROM simulated_bank b
LEFT JOIN transfer_requests r USING(payment_id) WHERE r.payment_id IS NULL;
