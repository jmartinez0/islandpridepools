CREATE TABLE customers (
    id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    first_name text,
    last_name text,
    company text,
    address text,
    city text,
    state text DEFAULT 'NY',
    zip text,
    phone text,
    email text,
    notes text,
    delivery_preference text DEFAULT 'EMAIL',
    taxable boolean NOT NULL DEFAULT true,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT current_timestamp,
    updated_at timestamptz NOT NULL DEFAULT current_timestamp
);
