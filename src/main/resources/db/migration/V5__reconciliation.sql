-- Point-in-time exceptions. This report never moves money.
CREATE VIEW payment_exceptions AS
WITH legs AS (
    SELECT r.payment_id, count(t.id) AS total,
        count(*) FILTER (WHERE t.type='DEBIT' AND t.account_id=r.sender_id AND t.amount=r.amount) AS debits,
        count(*) FILTER (WHERE t.type='CREDIT' AND t.account_id=r.receiver_id AND t.amount=r.amount) AS credits
    FROM transfer_requests r LEFT JOIN transactions t
        ON (t.request_owner_id,t.idempotency_key)=(r.owner_id,r.idempotency_key)
    GROUP BY r.payment_id
), reserved AS (
    SELECT sender_id AS id,sum(amount) AS amount FROM transfer_requests
    WHERE status IN ('PENDING','REVIEW') GROUP BY sender_id
), receiving AS (
    SELECT receiver_id AS id,sum(amount) AS amount FROM transfer_requests
    WHERE status IN ('PENDING','REVIEW') GROUP BY receiver_id
)
SELECT r.payment_id, r.sender_id AS account_id, issue.reason
FROM transfer_requests r JOIN legs l USING(payment_id)
JOIN accounts a ON a.id=r.sender_id
LEFT JOIN payment_outbox o USING(payment_id)
LEFT JOIN simulated_bank b USING(payment_id)
CROSS JOIN LATERAL (VALUES
    ('LEDGER_MISMATCH', CASE WHEN r.status='SUCCEEDED'
        THEN (l.total,l.debits,l.credits) <> (2,1,1) ELSE l.total<>0 END),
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
