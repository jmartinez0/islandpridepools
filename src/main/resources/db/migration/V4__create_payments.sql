CREATE TABLE payments (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES customers(id),
    amount numeric(12, 2) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'::numeric),
    method text NOT NULL CHECK (method IN ('CARD', 'CASH', 'CHECK', 'ZELLE', 'OTHER')),
    payment_date date NOT NULL,
    reference text,
    memo text,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp,
    voided_at timestamptz
);

CREATE INDEX payments_customer_date_idx ON payments (customer_id, payment_date DESC, id DESC);
CREATE INDEX payments_active_reference_idx ON payments (customer_id, method, lower(trim(reference)))
    WHERE voided_at IS NULL AND reference IS NOT NULL;

CREATE TABLE payment_allocations (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id integer NOT NULL REFERENCES payments(id),
    invoice_id integer NOT NULL REFERENCES invoices(id),
    amount numeric(12, 2) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'::numeric),
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    reversed_at timestamptz
);

CREATE UNIQUE INDEX payment_allocations_active_pair_idx ON payment_allocations (payment_id, invoice_id)
    WHERE reversed_at IS NULL;
CREATE INDEX payment_allocations_invoice_idx ON payment_allocations (invoice_id, payment_id)
    WHERE reversed_at IS NULL;
CREATE INDEX payment_allocations_history_idx ON payment_allocations (payment_id, id);
