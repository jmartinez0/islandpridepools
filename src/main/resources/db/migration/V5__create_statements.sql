CREATE TABLE statements (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES customers(id),
    customer_name text NOT NULL,
    customer_company text,
    customer_address text,
    customer_city text,
    customer_state text,
    customer_zip text,

    statement_type text NOT NULL CHECK (statement_type IN ('BALANCE_FORWARD', 'OPEN_ITEM', 'TRANSACTION')),
    statement_date date NOT NULL,
    start_date date,
    end_date date NOT NULL,
    balance_forward numeric(12, 2),

    current_due numeric(12, 2) NOT NULL,
    overdue_1_30 numeric(12, 2) NOT NULL,
    overdue_31_60 numeric(12, 2) NOT NULL,
    overdue_61_90 numeric(12, 2) NOT NULL,
    overdue_91_plus numeric(12, 2) NOT NULL,
    amount_due numeric(12, 2) GENERATED ALWAYS AS (
        current_due + overdue_1_30 + overdue_31_60 + overdue_61_90 + overdue_91_plus
    ) STORED,

    delivery_method text CHECK (delivery_method IN ('EMAIL', 'PAPER')),
    delivered_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp,

    CHECK (start_date IS NULL OR start_date <= end_date),
    CHECK ((statement_type = 'OPEN_ITEM') = (start_date IS NULL)),
    CHECK ((statement_type = 'BALANCE_FORWARD') = (balance_forward IS NOT NULL)),
    CHECK ((delivery_method IS NULL) = (delivered_at IS NULL))
);

CREATE INDEX statements_customer_date_idx ON statements (customer_id, statement_date DESC, id DESC);

CREATE TABLE statement_items (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    statement_id integer NOT NULL REFERENCES statements(id) ON DELETE CASCADE,
    invoice_id integer REFERENCES invoices(id),
    payment_id integer REFERENCES payments(id),
    position integer NOT NULL,
    transaction_date date NOT NULL,
    due_date date,
    amount numeric(12, 2) NOT NULL,
    amount_received numeric(12, 2),

    UNIQUE (statement_id, position),
    CHECK (num_nonnulls(invoice_id, payment_id) = 1)
);
