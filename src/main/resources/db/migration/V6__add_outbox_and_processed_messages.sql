-- Optional: a booking without an email address simply gets no confirmation email.
ALTER TABLE appointments ADD COLUMN patient_email VARCHAR(255);

-- Events waiting to be published to RabbitMQ. A row is written in the same
-- transaction as its booking, so neither can be saved without the other.
CREATE TABLE outbox_messages (
    id UUID PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at TIMESTAMPTZ
);

-- The relay only looks for unsent rows, so sent ones are left out of the index.
CREATE INDEX outbox_messages_unsent_idx ON outbox_messages (created_at) WHERE sent_at IS NULL;

-- IDs the email worker has already handled, so a repeated delivery is skipped.
CREATE TABLE processed_messages (
    message_id UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
