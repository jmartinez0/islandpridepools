CREATE TABLE estimates (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES customers(id),
    customer_name text NOT NULL,
    customer_address text,
    customer_city text,
    customer_state text,
    customer_zip text,
    county text CHECK (county IN ('NASSAU', 'SUFFOLK')),
    estimate_date date NOT NULL,
    expiration_date date NOT NULL,
    subtotal numeric(12, 2) NOT NULL CHECK (subtotal >= 0),
    tax_rate numeric(6, 5) NOT NULL,
    tax_amount numeric(12, 2) NOT NULL CHECK (tax_amount >= 0),
    total numeric(12, 2) GENERATED ALWAYS AS (subtotal + tax_amount) STORED,
    notes text,
    delivery_method text CHECK (delivery_method IN ('EMAIL', 'PAPER')),
    delivered_at timestamptz,
    accepted_at timestamptz,
    rejected_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp,

    CHECK (accepted_at IS NULL OR rejected_at IS NULL),
    CHECK ((delivery_method IS NULL) = (delivered_at IS NULL))
);

CREATE INDEX estimates_customer_date_idx
    ON estimates (customer_id, estimate_date DESC, id DESC);

CREATE TABLE estimate_items (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    estimate_id integer NOT NULL REFERENCES estimates(id),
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

    UNIQUE (estimate_id, position)
);

ALTER TABLE invoices ADD COLUMN estimate_id integer UNIQUE REFERENCES estimates(id);
