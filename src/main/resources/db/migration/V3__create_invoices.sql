CREATE TABLE invoices (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES customers(id),
    customer_name text NOT NULL,
    customer_address text,
    customer_city text,
    customer_state text,
    customer_zip text,
    county text CHECK (county IN ('NASSAU', 'SUFFOLK')),
    invoice_date date NOT NULL,
    due_date date NOT NULL,
    subtotal numeric(12, 2) NOT NULL CHECK (subtotal >= 0),
    tax_rate numeric(6, 5) NOT NULL,
    tax_amount numeric(12, 2) NOT NULL CHECK (tax_amount >= 0),
    total numeric(12, 2) GENERATED ALWAYS AS (subtotal + tax_amount) STORED,
    notes text,
    delivery_method text CHECK (delivery_method IN ('EMAIL', 'PAPER')),
    delivered_at timestamptz,
    voided_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp,

    CHECK ((delivery_method IS NULL) = (delivered_at IS NULL))
);

CREATE INDEX invoices_customer_date_idx
    ON invoices (customer_id, invoice_date DESC, id DESC);

CREATE TABLE invoice_items (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    invoice_id integer NOT NULL REFERENCES invoices(id),
    product_id integer REFERENCES products(id),
    position integer NOT NULL,
    name text NOT NULL,
    description text,
    service_date date,
    quantity numeric(12, 2) NOT NULL DEFAULT 1 CHECK (quantity > 0),
    unit_price numeric(12, 2) NOT NULL CHECK (unit_price >= 0),
    line_total numeric(12, 2) GENERATED ALWAYS AS (round(quantity * unit_price, 2)) STORED,
    taxable boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp,

    UNIQUE (invoice_id, position)
);
